#include "belial/ai_onnx_engine.h"
#include "belial/formant_vocoder.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <fstream>
#include <sstream>

#if defined(__linux__) || defined(__ANDROID__)
#include <dlfcn.h>
#endif

#if defined(BELIAL_HAVE_ORT_HEADERS) && BELIAL_HAVE_ORT_HEADERS
#include <onnxruntime_c_api.h>
#endif

namespace belial {

struct AiOnnxEngine::OrtImpl {
#if defined(BELIAL_HAVE_ORT_HEADERS) && BELIAL_HAVE_ORT_HEADERS
    void* dlHandle = nullptr;
    const OrtApi* api = nullptr;
    OrtEnv* env = nullptr;
    OrtSessionOptions* opts = nullptr;
    OrtSession* session = nullptr;
    OrtSession* encoderSession = nullptr;
    OrtMemoryInfo* memInfo = nullptr;
    OrtAllocator* allocator = nullptr;

    std::vector<std::string> inputNames;
    std::vector<std::string> outputNames;
    std::vector<std::vector<int64_t>> inputShapes;
    std::vector<ONNXTensorElementDataType> inputTypes;

    std::vector<std::string> encInputNames;
    std::vector<std::string> encOutputNames;

    void releaseSessions() {
        if (api) {
            if (session) { api->ReleaseSession(session); session = nullptr; }
            if (encoderSession) { api->ReleaseSession(encoderSession); encoderSession = nullptr; }
            if (opts) { api->ReleaseSessionOptions(opts); opts = nullptr; }
        }
        inputNames.clear();
        outputNames.clear();
        inputShapes.clear();
        inputTypes.clear();
        encInputNames.clear();
        encOutputNames.clear();
    }

    ~OrtImpl() {
        releaseSessions();
        if (api) {
            if (memInfo) { api->ReleaseMemoryInfo(memInfo); memInfo = nullptr; }
            if (env) { api->ReleaseEnv(env); env = nullptr; }
        }
        if (dlHandle) {
            dlclose(dlHandle);
            dlHandle = nullptr;
        }
    }
#else
    bool dummy = false;
#endif
};

namespace {
bool fileExistsReadable(const std::string& path) {
    if (path.empty()) return false;
    std::ifstream f(path, std::ios::binary);
    return f.good();
}

[[maybe_unused]] std::string toLowerCopy(std::string s) {
    for (char& c : s) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    }
    return s;
}
} // namespace

AiOnnxEngine::AiOnnxEngine(int streamSampleRate)
    : streamSampleRate_(streamSampleRate > 0 ? streamSampleRate : 48000),
      ort_(std::make_unique<OrtImpl>()) {
    reset();
}

AiOnnxEngine::~AiOnnxEngine() {
    unloadModel();
}

void AiOnnxEngine::setSampleRate(int streamSampleRate) {
    if (streamSampleRate > 0 && streamSampleRate != streamSampleRate_) {
        std::lock_guard<std::mutex> lock(mutex_);
        streamSampleRate_ = streamSampleRate;
        inAccum_.clear();
        prevTail_.clear();
        outQueue_.clear();
        outQueueRead_ = 0;
    }
}

void AiOnnxEngine::reset() {
    std::lock_guard<std::mutex> lock(mutex_);
    inAccum_.clear();
    prevTail_.clear();
    outQueue_.clear();
    outQueueRead_ = 0;
}

void AiOnnxEngine::setTestRunner(TestRunnerFn fn, AiModelArch arch, int modelSr) {
    std::lock_guard<std::mutex> lock(mutex_);
    testRunner_ = std::move(fn);
    info_.loaded = static_cast<bool>(testRunner_);
    info_.arch = info_.loaded ? arch : AiModelArch::NONE;
    info_.modelSampleRate = modelSr > 0 ? modelSr : 16000;
    info_.modelPath = info_.loaded ? "<in-memory-test-model>" : "";
    info_.inputSummary = info_.loaded ? "test_runner[1,N]" : "";
    info_.lastError.clear();
    inAccum_.clear();
    prevTail_.clear();
    outQueue_.clear();
    outQueueRead_ = 0;
}

bool AiOnnxEngine::isLoaded() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return info_.loaded;
}

AiModelInfo AiOnnxEngine::getInfo() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return info_;
}

void AiOnnxEngine::unloadModel() {
    std::lock_guard<std::mutex> lock(mutex_);
#if defined(BELIAL_HAVE_ORT_HEADERS) && BELIAL_HAVE_ORT_HEADERS
    if (ort_) ort_->releaseSessions();
#endif
    testRunner_ = nullptr;
    info_ = AiModelInfo{};
    inAccum_.clear();
    prevTail_.clear();
    outQueue_.clear();
    outQueueRead_ = 0;
}

bool AiOnnxEngine::loadModel(const std::string& modelPath,
                             const std::string& encoderPath,
                             bool useNnapi) {
    std::lock_guard<std::mutex> lock(mutex_);
    testRunner_ = nullptr;
    info_ = AiModelInfo{};
    info_.modelPath = modelPath;
    info_.encoderPath = encoderPath;

    if (!fileExistsReadable(modelPath)) {
        info_.lastError = "Model file not found or unreadable: " + modelPath;
        return false;
    }

#if defined(BELIAL_HAVE_ORT_HEADERS) && BELIAL_HAVE_ORT_HEADERS
    ort_->releaseSessions();

    if (!ort_->dlHandle) {
        const char* candidates[] = {
            "libonnxruntime.so",
            "/data/adb/modules/belial_voicechanger/lib/libonnxruntime.so",
            "/system/lib64/libonnxruntime.so"
        };
        for (const char* lib : candidates) {
            ort_->dlHandle = dlopen(lib, RTLD_NOW | RTLD_LOCAL);
            if (ort_->dlHandle) break;
        }
        if (!ort_->dlHandle) {
            info_.lastError = std::string("dlopen(libonnxruntime.so) failed: ") +
                              (dlerror() ? dlerror() : "unknown");
            return false;
        }
    }

    if (!ort_->api) {
        using GetApiBaseFn = const OrtApiBase* (ORT_API_CALL*)();
        auto getBase = reinterpret_cast<GetApiBaseFn>(dlsym(ort_->dlHandle, "OrtGetApiBase"));
        if (!getBase) {
            info_.lastError = "OrtGetApiBase symbol missing in libonnxruntime.so";
            return false;
        }
        const OrtApiBase* base = getBase();
        // Negotiate compatible ORT API version cleanly
        const uint32_t versions[] = { ORT_API_VERSION, 19, 18, 17, 16, 15 };
        for (uint32_t v : versions) {
            ort_->api = base->GetApi(v);
            if (ort_->api) break;
        }
        if (!ort_->api) {
            info_.lastError = "No compatible OrtApi version found";
            return false;
        }
    }

    const OrtApi* api = ort_->api;
    auto checkStatus = [&](OrtStatus* st, const char* stage) -> bool {
        if (!st) return true;
        const char* msg = api->GetErrorMessage(st);
        info_.lastError = std::string(stage) + ": " + (msg ? msg : "ORT error");
        api->ReleaseStatus(st);
        return false;
    };

    if (!ort_->env) {
        if (!checkStatus(api->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "BelialAI", &ort_->env), "CreateEnv")) {
            return false;
        }
    }
    if (!ort_->memInfo) {
        if (!checkStatus(api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &ort_->memInfo),
                         "CreateCpuMemoryInfo")) {
            return false;
        }
    }
    if (!ort_->allocator) {
        if (!checkStatus(api->GetAllocatorWithDefaultOptions(&ort_->allocator), "GetAllocator")) {
            return false;
        }
    }

    if (!checkStatus(api->CreateSessionOptions(&ort_->opts), "CreateSessionOptions")) return false;
    (void)api->SetIntraOpNumThreads(ort_->opts, 2);
    (void)api->SetInterOpNumThreads(ort_->opts, 1);
    (void)api->SetSessionGraphOptimizationLevel(ort_->opts, ORT_ENABLE_ALL);
    (void)useNnapi; // CPU XNNPACK/NEON is deterministic & lowest-jitter for small real-time voice blocks

    if (!checkStatus(api->CreateSession(ort_->env, modelPath.c_str(), ort_->opts, &ort_->session),
                     "CreateSession")) {
        ort_->releaseSessions();
        return false;
    }

    // Inspect inputs & outputs to auto-classify model architecture (Generic PCM / DDSP-SVC / RVC v2)
    size_t numInputs = 0, numOutputs = 0;
    if (!checkStatus(api->SessionGetInputCount(ort_->session, &numInputs), "GetInputCount") ||
        !checkStatus(api->SessionGetOutputCount(ort_->session, &numOutputs), "GetOutputCount") ||
        numInputs == 0 || numOutputs == 0) {
        ort_->releaseSessions();
        return false;
    }

    std::ostringstream summary;
    bool hasPhone = false, hasPitchF = false, hasF0 = false, hasVol = false;
    int primaryRank = 2;

    for (size_t i = 0; i < numInputs; ++i) {
        char* name = nullptr;
        if (!checkStatus(api->SessionGetInputName(ort_->session, i, ort_->allocator, &name), "GetInputName")) {
            ort_->releaseSessions();
            return false;
        }
        std::string sName = name ? name : "";
        if (name) ort_->allocator->Free(ort_->allocator, name);
        ort_->inputNames.push_back(sName);

        OrtTypeInfo* tinfo = nullptr;
        std::vector<int64_t> dims;
        ONNXTensorElementDataType elemType = ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT;
        if (api->SessionGetInputTypeInfo(ort_->session, i, &tinfo) == nullptr && tinfo) {
            const OrtTensorTypeAndShapeInfo* ts = nullptr;
            if (api->CastTypeInfoToTensorInfo(tinfo, &ts) == nullptr && ts) {
                (void)api->GetTensorElementType(ts, &elemType);
                size_t dimCount = 0;
                if (api->GetDimensionsCount(ts, &dimCount) == nullptr && dimCount > 0) {
                    dims.resize(dimCount, -1);
                    (void)api->GetDimensions(ts, dims.data(), dimCount);
                }
            }
            api->ReleaseTypeInfo(tinfo);
        }
        ort_->inputShapes.push_back(dims);
        ort_->inputTypes.push_back(elemType);

        if (i == 0 && !dims.empty()) primaryRank = static_cast<int>(dims.size());

        std::string low = toLowerCopy(sName);
        if (low.find("phone") != std::string::npos || low.find("hubert") != std::string::npos) hasPhone = true;
        if (low.find("pitchf") != std::string::npos || low.find("nsff0") != std::string::npos) hasPitchF = true;
        if (low == "f0" || low.find("f0") != std::string::npos) hasF0 = true;
        if (low.find("vol") != std::string::npos || low.find("loud") != std::string::npos) hasVol = true;

        if (i > 0) summary << ", ";
        summary << sName << "[";
        for (size_t d = 0; d < dims.size(); ++d) {
            if (d > 0) summary << "x";
            summary << dims[d];
        }
        summary << "]";
    }

    for (size_t i = 0; i < numOutputs; ++i) {
        char* name = nullptr;
        if (api->SessionGetOutputName(ort_->session, i, ort_->allocator, &name) == nullptr && name) {
            ort_->outputNames.push_back(name);
            ort_->allocator->Free(ort_->allocator, name);
        }
    }

    // Optional ContentVec / HuBERT encoder session for full RVC v2 pipeline
    if (!encoderPath.empty() && fileExistsReadable(encoderPath)) {
        OrtStatus* encSt = api->CreateSession(ort_->env, encoderPath.c_str(), ort_->opts, &ort_->encoderSession);
        if (encSt) {
            api->ReleaseStatus(encSt);
            ort_->encoderSession = nullptr;
        } else {
            size_t eIn = 0, eOut = 0;
            if (api->SessionGetInputCount(ort_->encoderSession, &eIn) == nullptr && eIn > 0) {
                char* n = nullptr;
                if (api->SessionGetInputName(ort_->encoderSession, 0, ort_->allocator, &n) == nullptr && n) {
                    ort_->encInputNames.push_back(n);
                    ort_->allocator->Free(ort_->allocator, n);
                }
            }
            if (api->SessionGetOutputCount(ort_->encoderSession, &eOut) == nullptr && eOut > 0) {
                char* n = nullptr;
                if (api->SessionGetOutputName(ort_->encoderSession, 0, ort_->allocator, &n) == nullptr && n) {
                    ort_->encOutputNames.push_back(n);
                    ort_->allocator->Free(ort_->allocator, n);
                }
            }
        }
    }

    // Classify architecture
    if (hasPhone && (hasPitchF || numInputs >= 4)) {
        info_.arch = AiModelArch::RVC_V2;
        info_.modelSampleRate = 40000; // Standard RVC v2 target (auto-detectable via filename hints too)
        std::string lowPath = toLowerCopy(modelPath);
        if (lowPath.find("48k") != std::string::npos) info_.modelSampleRate = 48000;
        else if (lowPath.find("32k") != std::string::npos) info_.modelSampleRate = 32000;
    } else if (hasF0 || hasVol || numInputs >= 2) {
        info_.arch = AiModelArch::DDSP_SVC;
        info_.modelSampleRate = 44100;
        std::string lowPath = toLowerCopy(modelPath);
        if (lowPath.find("16k") != std::string::npos) info_.modelSampleRate = 16000;
        else if (lowPath.find("48k") != std::string::npos) info_.modelSampleRate = 48000;
    } else {
        info_.arch = AiModelArch::GENERIC_PCM;
        info_.modelSampleRate = 16000;
        std::string lowPath = toLowerCopy(modelPath);
        if (lowPath.find("48k") != std::string::npos) info_.modelSampleRate = 48000;
        else if (lowPath.find("44k") != std::string::npos) info_.modelSampleRate = 44100;
    }

    info_.inputRank = primaryRank;
    info_.inputSummary = summary.str();
    info_.loaded = true;
    info_.lastError.clear();
    inAccum_.clear();
    prevTail_.clear();
    outQueue_.clear();
    outQueueRead_ = 0;
    return true;
#else
    (void)useNnapi;
    info_.lastError = "Built without ONNX Runtime C headers (host test mode)";
    return false;
#endif
}

void AiOnnxEngine::resampleLinear(const float* in, int inLen, float* out, int outLen) {
    if (inLen <= 0 || outLen <= 0) return;
    if (inLen == outLen) {
        std::memcpy(out, in, static_cast<size_t>(inLen) * sizeof(float));
        return;
    }
    double scale = static_cast<double>(inLen - 1) / std::max(1, outLen - 1);
    for (int i = 0; i < outLen; ++i) {
        double src = i * scale;
        int i0 = static_cast<int>(src);
        int i1 = std::min(inLen - 1, i0 + 1);
        float f = static_cast<float>(src - i0);
        out[i] = in[i0] * (1.0f - f) + in[i1] * f;
    }
}

void AiOnnxEngine::computeRvcFeatures(const float* audio, int len, int sr,
                                      int numFrames, int featDim, std::vector<float>& outFeat) {
    outFeat.assign(static_cast<size_t>(numFrames) * static_cast<size_t>(featDim), 0.0f);
    if (numFrames <= 0 || featDim <= 0 || len <= 0) return;
    int hop = std::max(1, len / numFrames);
    for (int t = 0; t < numFrames; ++t) {
        int start = std::min(len - 1, t * hop);
        int end = std::min(len, start + std::max(hop, sr / 50));
        float rms = 0.0f, zcr = 0.0f;
        for (int i = start; i < end; ++i) {
            rms += audio[i] * audio[i];
            if (i > start && ((audio[i] >= 0.0f) != (audio[i - 1] >= 0.0f))) zcr += 1.0f;
        }
        int span = std::max(1, end - start);
        rms = std::sqrt(rms / span);
        zcr /= span;
        float* row = outFeat.data() + static_cast<size_t>(t) * static_cast<size_t>(featDim);
        for (int d = 0; d < featDim; ++d) {
            float phase = static_cast<float>(d + 1) * (0.25f + zcr * 3.14f);
            row[d] = std::tanh(rms * 4.0f * std::cos(phase));
        }
    }
}

bool AiOnnxEngine::runInferenceBlock(const float* inModelRate, int blockSamples,
                                     const VoiceConfig& cfg, float* outModelRate, float* outF0Hz) {
    // 1. Always estimate real-time F0 on the block for telemetry and pitch-conditioned models
    float f0 = FormantVocoder::estimatePitchYin(inModelRate, std::min(blockSamples, 2048), info_.modelSampleRate);
    if (outF0Hz) *outF0Hz = f0;

    if (testRunner_) {
        return testRunner_(inModelRate, blockSamples, cfg.aiPitchShift, outModelRate);
    }

#if defined(BELIAL_HAVE_ORT_HEADERS) && BELIAL_HAVE_ORT_HEADERS
    if (!ort_ || !ort_->api || !ort_->session) return false;
    const OrtApi* api = ort_->api;

    std::vector<const char*> inNamePtrs;
    std::vector<OrtValue*> inTensors;
    std::vector<std::vector<float>> floatHolders;
    std::vector<std::vector<int64_t>> intHolders;

    auto cleanup = [&]() {
        for (OrtValue* v : inTensors) {
            if (v) api->ReleaseValue(v);
        }
    };

    float pitchFactor = std::pow(2.0f, cfg.aiPitchShift / 12.0f);
    float shiftedF0 = (f0 > 0.0f) ? (f0 * pitchFactor) : 0.0f;

    // Optional ContentVec/HuBERT encoder pass for RVC v2
    std::vector<float> encFeatures;
    int encFrames = 0;
    int encDim = 768;
    if (info_.arch == AiModelArch::RVC_V2 && ort_->encoderSession &&
        !ort_->encInputNames.empty() && !ort_->encOutputNames.empty()) {
        int encLen = std::max(320, static_cast<int>(static_cast<int64_t>(blockSamples) * 16000 / info_.modelSampleRate));
        std::vector<float> audio16k(encLen);
        resampleLinear(inModelRate, blockSamples, audio16k.data(), encLen);
        int64_t eShape[2] = { 1, encLen };
        OrtValue* eIn = nullptr;
        OrtValue* eOut = nullptr;
        if (api->CreateTensorWithDataAsOrtValue(ort_->memInfo, audio16k.data(),
                audio16k.size() * sizeof(float), eShape, 2,
                ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &eIn) == nullptr && eIn) {
            const char* ein = ort_->encInputNames[0].c_str();
            const char* eout = ort_->encOutputNames[0].c_str();
            OrtStatus* st = api->Run(ort_->encoderSession, nullptr, &ein, &eIn, 1, &eout, 1, &eOut);
            if (!st && eOut) {
                OrtTensorTypeAndShapeInfo* ts = nullptr;
                if (api->GetTensorTypeAndShape(eOut, &ts) == nullptr && ts) {
                    size_t dc = 0;
                    api->GetDimensionsCount(ts, &dc);
                    std::vector<int64_t> ed(dc);
                    api->GetDimensions(ts, ed.data(), dc);
                    if (dc == 3 && ed[1] > 0 && ed[2] > 0) {
                        encFrames = static_cast<int>(ed[1]);
                        encDim = static_cast<int>(ed[2]);
                        float* ptr = nullptr;
                        if (api->GetTensorMutableData(eOut, reinterpret_cast<void**>(&ptr)) == nullptr && ptr) {
                            encFeatures.assign(ptr, ptr + static_cast<size_t>(encFrames) * encDim);
                        }
                    }
                    api->ReleaseTensorTypeAndShapeInfo(ts);
                }
                api->ReleaseValue(eOut);
            } else if (st) {
                api->ReleaseStatus(st);
            }
            api->ReleaseValue(eIn);
        }
    }

    int numFrames = encFrames > 0 ? encFrames : std::max(1, blockSamples / std::max(1, info_.modelSampleRate / 100));

    // Build tensors dynamically according to the loaded model's actual input metadata
    for (size_t i = 0; i < ort_->inputNames.size(); ++i) {
        const std::string& name = ort_->inputNames[i];
        std::string low = toLowerCopy(name);
        const auto& rawDims = ort_->inputShapes[i];
        ONNXTensorElementDataType dtype = ort_->inputTypes[i];

        inNamePtrs.push_back(name.c_str());

        if (info_.arch == AiModelArch::GENERIC_PCM && i == 0) {
            floatHolders.emplace_back(inModelRate, inModelRate + blockSamples);
            std::vector<int64_t> shape;
            if (rawDims.size() == 3) shape = { 1, 1, blockSamples };
            else if (rawDims.size() == 1) shape = { blockSamples };
            else shape = { 1, blockSamples };
            OrtValue* t = nullptr;
            if (api->CreateTensorWithDataAsOrtValue(ort_->memInfo, floatHolders.back().data(),
                    floatHolders.back().size() * sizeof(float), shape.data(), shape.size(),
                    ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &t) != nullptr) {
                cleanup();
                return false;
            }
            inTensors.push_back(t);
        } else if (low.find("phone_len") != std::string::npos || low.find("lengths") != std::string::npos) {
            intHolders.push_back({ static_cast<int64_t>(numFrames) });
            int64_t shape[1] = { 1 };
            OrtValue* t = nullptr;
            api->CreateTensorWithDataAsOrtValue(ort_->memInfo, intHolders.back().data(),
                sizeof(int64_t), shape, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &t);
            inTensors.push_back(t);
        } else if (low.find("phone") != std::string::npos || low.find("hubert") != std::string::npos) {
            int featDim = (rawDims.size() >= 3 && rawDims[2] > 0) ? static_cast<int>(rawDims[2]) : encDim;
            if (!encFeatures.empty() && featDim == encDim) {
                floatHolders.push_back(encFeatures);
            } else {
                floatHolders.emplace_back();
                computeRvcFeatures(inModelRate, blockSamples, info_.modelSampleRate,
                                   numFrames, featDim, floatHolders.back());
            }
            int64_t shape[3] = { 1, numFrames, featDim };
            OrtValue* t = nullptr;
            api->CreateTensorWithDataAsOrtValue(ort_->memInfo, floatHolders.back().data(),
                floatHolders.back().size() * sizeof(float), shape, 3,
                ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &t);
            inTensors.push_back(t);
        } else if (low == "pitch" && dtype == ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64) {
            // Coarse mel-pitch index (1..255) for RVC v2
            int64_t coarse = 0;
            if (shiftedF0 > 50.0f) {
                float mel = 1127.0f * std::log(1.0f + shiftedF0 / 700.0f);
                float melMin = 1127.0f * std::log(1.0f + 50.0f / 700.0f);
                float melMax = 1127.0f * std::log(1.0f + 1100.0f / 700.0f);
                coarse = std::max<int64_t>(1, std::min<int64_t>(255,
                    static_cast<int64_t>(std::llround((mel - melMin) * 254.0f / (melMax - melMin) + 1.0f))));
            }
            intHolders.emplace_back(numFrames, coarse);
            int64_t shape[2] = { 1, numFrames };
            OrtValue* t = nullptr;
            api->CreateTensorWithDataAsOrtValue(ort_->memInfo, intHolders.back().data(),
                intHolders.back().size() * sizeof(int64_t), shape, 2,
                ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &t);
            inTensors.push_back(t);
        } else if (low.find("pitchf") != std::string::npos || low.find("f0") != std::string::npos) {
            floatHolders.emplace_back(numFrames, shiftedF0);
            std::vector<int64_t> shape = (rawDims.size() == 3)
                ? std::vector<int64_t>{ 1, numFrames, 1 }
                : std::vector<int64_t>{ 1, numFrames };
            OrtValue* t = nullptr;
            api->CreateTensorWithDataAsOrtValue(ort_->memInfo, floatHolders.back().data(),
                floatHolders.back().size() * sizeof(float), shape.data(), shape.size(),
                ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &t);
            inTensors.push_back(t);
        } else if (low == "ds" || low.find("sid") != std::string::npos || low.find("spk") != std::string::npos) {
            intHolders.push_back({ 0 });
            int64_t shape[1] = { 1 };
            OrtValue* t = nullptr;
            api->CreateTensorWithDataAsOrtValue(ort_->memInfo, intHolders.back().data(),
                sizeof(int64_t), shape, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &t);
            inTensors.push_back(t);
        } else if (low.find("rnd") != std::string::npos) {
            int ch = (rawDims.size() >= 2 && rawDims[1] > 0) ? static_cast<int>(rawDims[1]) : 192;
            floatHolders.emplace_back(static_cast<size_t>(ch) * numFrames, 0.0f);
            int64_t shape[3] = { 1, ch, numFrames };
            OrtValue* t = nullptr;
            api->CreateTensorWithDataAsOrtValue(ort_->memInfo, floatHolders.back().data(),
                floatHolders.back().size() * sizeof(float), shape, 3,
                ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &t);
            inTensors.push_back(t);
        } else if (low.find("vol") != std::string::npos || low.find("loud") != std::string::npos) {
            floatHolders.emplace_back(numFrames, 0.0f);
            int hop = std::max(1, blockSamples / numFrames);
            for (int f = 0; f < numFrames; ++f) {
                float e = 0.0f;
                int s = std::min(blockSamples - 1, f * hop);
                int eIdx = std::min(blockSamples, s + hop);
                for (int k = s; k < eIdx; ++k) e += inModelRate[k] * inModelRate[k];
                floatHolders.back()[f] = std::sqrt(e / std::max(1, eIdx - s));
            }
            std::vector<int64_t> shape = (rawDims.size() == 3)
                ? std::vector<int64_t>{ 1, numFrames, 1 }
                : std::vector<int64_t>{ 1, numFrames };
            OrtValue* t = nullptr;
            api->CreateTensorWithDataAsOrtValue(ort_->memInfo, floatHolders.back().data(),
                floatHolders.back().size() * sizeof(float), shape.data(), shape.size(),
                ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &t);
            inTensors.push_back(t);
        } else {
            // Fallback float audio or scalar tensor
            floatHolders.emplace_back(inModelRate, inModelRate + blockSamples);
            std::vector<int64_t> shape = (rawDims.size() == 3)
                ? std::vector<int64_t>{ 1, 1, blockSamples }
                : std::vector<int64_t>{ 1, blockSamples };
            OrtValue* t = nullptr;
            api->CreateTensorWithDataAsOrtValue(ort_->memInfo, floatHolders.back().data(),
                floatHolders.back().size() * sizeof(float), shape.data(), shape.size(),
                ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &t);
            inTensors.push_back(t);
        }
    }

    if (ort_->outputNames.empty()) {
        cleanup();
        return false;
    }

    const char* outName = ort_->outputNames[0].c_str();
    OrtValue* outTensor = nullptr;
    OrtStatus* st = api->Run(ort_->session, nullptr, inNamePtrs.data(), inTensors.data(),
                             inTensors.size(), &outName, 1, &outTensor);
    if (st || !outTensor) {
        if (st) {
            const char* msg = api->GetErrorMessage(st);
            info_.lastError = msg ? msg : "ORT Run failed";
            api->ReleaseStatus(st);
        }
        cleanup();
        return false;
    }

    bool ok = false;
    OrtTensorTypeAndShapeInfo* ts = nullptr;
    if (api->GetTensorTypeAndShape(outTensor, &ts) == nullptr && ts) {
        size_t totalElems = 0;
        api->GetTensorShapeElementCount(ts, &totalElems);
        float* outData = nullptr;
        if (totalElems > 0 &&
            api->GetTensorMutableData(outTensor, reinterpret_cast<void**>(&outData)) == nullptr &&
            outData) {
            if (static_cast<int>(totalElems) == blockSamples) {
                std::memcpy(outModelRate, outData, static_cast<size_t>(blockSamples) * sizeof(float));
            } else {
                resampleLinear(outData, static_cast<int>(totalElems), outModelRate, blockSamples);
            }
            ok = true;
        }
        api->ReleaseTensorTypeAndShapeInfo(ts);
    }

    api->ReleaseValue(outTensor);
    cleanup();
    return ok;
#else
    (void)inModelRate; (void)blockSamples; (void)cfg; (void)outModelRate;
    return false;
#endif
}

bool AiOnnxEngine::process(float* mono, int numSamples, const VoiceConfig& cfg, float* outPitchHz) {
    if (!mono || numSamples <= 0) return false;
    std::unique_lock<std::mutex> lock(mutex_, std::try_to_lock);
    if (!lock.owns_lock() || !info_.loaded) return false;

    const int modelSr = info_.modelSampleRate;
    const int blockMs = std::max(60, std::min(320, cfg.aiBlockMs));
    const int hopModel = std::max(256, (modelSr * blockMs) / 1000);
    const int crossfade = std::max(64, hopModel / 4); // 25% smooth Hann crossfade prevents block clicks
    const int inferLen = hopModel + crossfade;

    // Resample incoming chunk from stream sample rate to model sample rate
    int inModelLen = std::max(1, static_cast<int>(
        std::llround(static_cast<double>(numSamples) * modelSr / streamSampleRate_)));
    resampIn_.resize(inModelLen);
    resampleLinear(mono, numSamples, resampIn_.data(), inModelLen);
    inAccum_.insert(inAccum_.end(), resampIn_.begin(), resampIn_.end());

    // Process every full streaming block with smooth overlap crossfading
    while (static_cast<int>(inAccum_.size()) >= inferLen) {
        inferOut_.resize(inferLen, 0.0f);
        if (!runInferenceBlock(inAccum_.data(), inferLen, cfg, inferOut_.data(), outPitchHz)) {
            return false;
        }

        // Crossfade first `crossfade` samples with tail from previous block
        if (static_cast<int>(prevTail_.size()) == crossfade) {
            for (int i = 0; i < crossfade; ++i) {
                float w = static_cast<float>(i) / static_cast<float>(crossfade);
                inferOut_[i] = prevTail_[i] * (1.0f - w) + inferOut_[i] * w;
            }
        }
        prevTail_.assign(inferOut_.begin() + hopModel, inferOut_.begin() + inferLen);

        // Resample the committed `hopModel` samples back to stream sample rate
        int hopStream = std::max(1, static_cast<int>(
            std::llround(static_cast<double>(hopModel) * streamSampleRate_ / modelSr)));
        resampOut_.resize(hopStream);
        resampleLinear(inferOut_.data(), hopModel, resampOut_.data(), hopStream);
        outQueue_.insert(outQueue_.end(), resampOut_.begin(), resampOut_.end());

        // Advance input buffer by hopModel
        inAccum_.erase(inAccum_.begin(), inAccum_.begin() + hopModel);
    }

    // Drain processed samples back to caller (during initial block warmup, blend dry lightly)
    size_t avail = outQueue_.size() - outQueueRead_;
    if (avail >= static_cast<size_t>(numSamples)) {
        for (int i = 0; i < numSamples; ++i) {
            float aiS = outQueue_[outQueueRead_++];
            if (!(aiS == aiS)) aiS = 0.0f;
            mono[i] = mono[i] * (1.0f - cfg.dryWetMix) + aiS * cfg.dryWetMix;
        }
        if (outQueueRead_ > 4096) {
            outQueue_.erase(outQueue_.begin(), outQueue_.begin() + static_cast<ptrdiff_t>(outQueueRead_));
            outQueueRead_ = 0;
        }
    } else {
        // Initial fill latency: pass quiet attenuated dry signal so audio never completely clicks
        for (int i = 0; i < numSamples; ++i) {
            mono[i] *= (1.0f - cfg.dryWetMix * 0.7f);
        }
    }
    return true;
}

} // namespace belial
