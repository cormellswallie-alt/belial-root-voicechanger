#pragma once

#include "belial/types.h"

#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace belial {

enum class AiModelArch : int32_t {
    NONE = 0,
    GENERIC_PCM = 1,   // [1, N] or [1, 1, N] float32 PCM -> [1, N] float32 PCM
    DDSP_SVC = 2,      // audio/mel + f0 + volume -> audio
    RVC_V2 = 3         // phone + phone_lengths + pitch + pitchf + ds + rnd -> audio (with optional ContentVec encoder)
};

struct AiModelInfo {
    bool loaded = false;
    AiModelArch arch = AiModelArch::NONE;
    int modelSampleRate = 16000;
    int inputRank = 2;
    std::string modelPath;
    std::string encoderPath;
    std::string inputSummary;
    std::string lastError;
};

// Streaming ONNX Runtime Neural Voice Conversion Engine.
// Dynamically loads libonnxruntime.so via dlopen using official onnxruntime_c_api.h when built with NDK/ORT,
// and handles automatic resampling, overlap-add (OLA) streaming blocks, F0 extraction, RVC/DDSP-SVC/Generic
// tensor marshalling, hot-swapping, and zero-glitch fallback.
class AiOnnxEngine {
public:
    explicit AiOnnxEngine(int streamSampleRate = 48000);
    ~AiOnnxEngine();

    AiOnnxEngine(const AiOnnxEngine&) = delete;
    AiOnnxEngine& operator=(const AiOnnxEngine&) = delete;

    void setSampleRate(int streamSampleRate);
    void reset();

    // Thread-safe model load / hot-swap / unload
    bool loadModel(const std::string& modelPath,
                   const std::string& encoderPath = "",
                   bool useNnapi = false);
    void unloadModel();

    bool isLoaded() const;
    AiModelInfo getInfo() const;

    // Process mono float audio stream through OLA neural streaming pipeline.
    // Returns true if neural audio was produced; false if model unavailable (caller falls back to DSP).
    bool process(float* mono, int numSamples, const VoiceConfig& cfg, float* outPitchHz = nullptr);

    // Injectable inference callback for host C++ unit testing without libonnxruntime.so installed.
    using TestRunnerFn = std::function<bool(const float* inPcm, int count, float pitchShift, float* outPcm)>;
    void setTestRunner(TestRunnerFn fn, AiModelArch arch = AiModelArch::GENERIC_PCM, int modelSr = 16000);

private:
    struct OrtImpl;

    bool runInferenceBlock(const float* inModelRate, int blockSamples,
                           const VoiceConfig& cfg, float* outModelRate, float* outF0Hz);
    static void resampleLinear(const float* in, int inLen, float* out, int outLen);
    static void computeRvcFeatures(const float* audio, int len, int sr,
                                   int numFrames, int featDim, std::vector<float>& outFeat);

    int streamSampleRate_ = 48000;
    mutable std::mutex mutex_;
    std::unique_ptr<OrtImpl> ort_;
    AiModelInfo info_;
    TestRunnerFn testRunner_;

    // Streaming OLA ring buffers at model sample rate
    std::vector<float> inAccum_;
    std::vector<float> prevTail_;
    std::vector<float> outQueue_;
    size_t outQueueRead_ = 0;

    // Scratch buffers (reused across blocks to avoid audio-thread churn)
    std::vector<float> resampIn_;
    std::vector<float> inferOut_;
    std::vector<float> resampOut_;
};

} // namespace belial
