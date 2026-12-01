#include "belial/voice_engine.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>

namespace belial {

VoiceEngine::VoiceEngine(int sampleRate, int channels)
    : sampleRate_(sampleRate > 0 ? sampleRate : 48000),
      channels_(channels >= 2 ? 2 : 1),
      denoiser_(sampleRate_),
      vocoder_(sampleRate_),
      aiEngine_(sampleRate_),
      rack_(sampleRate_),
      soundboard_(sampleRate_) {
    config_.sanitize();
    telemetry_.sampleRate = sampleRate_;
}

void VoiceEngine::setFormat(int sampleRate, int channels) {
    int sr = (sampleRate > 0) ? sampleRate : 48000;
    int ch = (channels >= 2) ? 2 : 1;
    if (sr != sampleRate_) {
        sampleRate_ = sr;
        denoiser_.setSampleRate(sr);
        vocoder_.setSampleRate(sr);
        aiEngine_.setSampleRate(sr);
        rack_.setSampleRate(sr);
        soundboard_.setSampleRate(sr);
    }
    channels_ = ch;
}

void VoiceEngine::setConfig(const VoiceConfig& cfg) {
    VoiceConfig clean = cfg;
    clean.sanitize();

    std::string newModel(clean.aiModelPath);
    std::string newEnc(clean.aiEncoderPath);
    bool shouldLoadAi = false;
    bool shouldUnloadAi = false;
    {
        std::lock_guard<std::mutex> lock(cfgMutex_);
        if (newModel != std::string(config_.aiModelPath) ||
            newEnc != std::string(config_.aiEncoderPath)) {
            if (!newModel.empty()) shouldLoadAi = true;
            else shouldUnloadAi = true;
        }
        config_ = clean;
    }

    if (shouldLoadAi) {
        aiEngine_.loadModel(newModel, newEnc, clean.aiUseNnapi != 0);
    } else if (shouldUnloadAi) {
        aiEngine_.unloadModel();
    }
}

VoiceConfig VoiceEngine::getConfig() const {
    std::lock_guard<std::mutex> lock(cfgMutex_);
    return config_;
}

void VoiceEngine::reset() {
    denoiser_.reset();
    vocoder_.reset();
    aiEngine_.reset();
    rack_.reset();
    soundboard_.reset();
}

void VoiceEngine::triggerSfx(int sfxId, float gain) {
    soundboard_.triggerSfx(sfxId, gain);
}

void VoiceEngine::stopAllSfx() {
    soundboard_.stopAllSfx();
}

bool VoiceEngine::loadCustomSfx(int slotId, const float* samples, int count, int srcSampleRate) {
    return soundboard_.loadCustomSfx(slotId, samples, count, srcSampleRate);
}

bool VoiceEngine::loadBgmTrack(const float* samples, int count, int srcSampleRate) {
    return soundboard_.loadBgmTrack(samples, count, srcSampleRate);
}

void VoiceEngine::setBgmPlaying(bool playing, bool restart) {
    soundboard_.setBgmPlaying(playing, restart);
}

bool VoiceEngine::loadAiModel(const std::string& modelPath, const std::string& encoderPath, bool useNnapi) {
    bool ok = aiEngine_.loadModel(modelPath, encoderPath, useNnapi);
    if (ok) {
        std::lock_guard<std::mutex> lock(cfgMutex_);
        std::strncpy(config_.aiModelPath, modelPath.c_str(), kMaxPathLen - 1);
        config_.aiModelPath[kMaxPathLen - 1] = '\0';
        std::strncpy(config_.aiEncoderPath, encoderPath.c_str(), kMaxPathLen - 1);
        config_.aiEncoderPath[kMaxPathLen - 1] = '\0';
    }
    return ok;
}

void VoiceEngine::unloadAiModel() {
    aiEngine_.unloadModel();
    std::lock_guard<std::mutex> lock(cfgMutex_);
    config_.aiModelPath[0] = '\0';
    config_.aiEncoderPath[0] = '\0';
}

AiModelInfo VoiceEngine::getAiModelInfo() const {
    return aiEngine_.getInfo();
}

TelemetrySnapshot VoiceEngine::getTelemetry() const {
    std::lock_guard<std::mutex> lock(telemetryMutex_);
    return telemetry_;
}

float VoiceEngine::linearToDb(float v) {
    return std::max(-90.0f, 20.0f * std::log10(std::max(1e-5f, v)));
}

void VoiceEngine::processPcm16(int16_t* samples, int numSamples) {
    if (!samples || numSamples <= 0) return;

    int frames = (channels_ == 2) ? (numSamples / 2) : numSamples;
    if (frames <= 0) return;

    if (static_cast<int>(monoScratch_.size()) < frames) {
        monoScratch_.resize(frames);
    }

    constexpr float kInv32768 = 1.0f / 32768.0f;
    if (channels_ == 2) {
        for (int i = 0; i < frames; ++i) {
            monoScratch_[i] = 0.5f * (samples[2 * i] + samples[2 * i + 1]) * kInv32768;
        }
    } else {
        for (int i = 0; i < frames; ++i) {
            monoScratch_[i] = samples[i] * kInv32768;
        }
    }

    processMonoBlock(monoScratch_.data(), frames);

    if (channels_ == 2) {
        for (int i = 0; i < frames; ++i) {
            float v = monoScratch_[i];
            if (!(v == v)) v = 0.0f;
            int s = static_cast<int>(std::lrintf(v * 32767.0f));
            s = std::max(-32768, std::min(32767, s));
            int16_t out = static_cast<int16_t>(s);
            samples[2 * i] = out;
            samples[2 * i + 1] = out;
        }
    } else {
        for (int i = 0; i < frames; ++i) {
            float v = monoScratch_[i];
            if (!(v == v)) v = 0.0f;
            int s = static_cast<int>(std::lrintf(v * 32767.0f));
            samples[i] = static_cast<int16_t>(std::max(-32768, std::min(32767, s)));
        }
    }
}

void VoiceEngine::processFloat(float* samples, int numSamples) {
    if (!samples || numSamples <= 0) return;

    int frames = (channels_ == 2) ? (numSamples / 2) : numSamples;
    if (frames <= 0) return;

    if (static_cast<int>(monoScratch_.size()) < frames) {
        monoScratch_.resize(frames);
    }

    if (channels_ == 2) {
        for (int i = 0; i < frames; ++i) {
            monoScratch_[i] = 0.5f * (samples[2 * i] + samples[2 * i + 1]);
        }
    } else {
        std::memcpy(monoScratch_.data(), samples, static_cast<size_t>(frames) * sizeof(float));
    }

    processMonoBlock(monoScratch_.data(), frames);

    if (channels_ == 2) {
        for (int i = 0; i < frames; ++i) {
            float v = std::max(-1.0f, std::min(1.0f, monoScratch_[i]));
            samples[2 * i] = v;
            samples[2 * i + 1] = v;
        }
    } else {
        for (int i = 0; i < frames; ++i) {
            samples[i] = std::max(-1.0f, std::min(1.0f, monoScratch_[i]));
        }
    }
}

void VoiceEngine::processMonoBlock(float* mono, int numFrames) {
    auto t0 = std::chrono::steady_clock::now();

    VoiceConfig cfg;
    {
        std::lock_guard<std::mutex> lock(cfgMutex_);
        cfg = config_;
    }

    // Input metering
    float inSumSq = 0.0f, inPeak = 0.0f;
    for (int i = 0; i < numFrames; ++i) {
        float a = std::fabs(mono[i]);
        inSumSq += mono[i] * mono[i];
        if (a > inPeak) inPeak = a;
    }
    float inRms = std::sqrt(inSumSq / static_cast<float>(numFrames));

    // Quick mute (still allows Soundboard SFX injection if user triggers meme sound while mic-muted!)
    if (cfg.micMuted) {
        std::fill(mono, mono + numFrames, 0.0f);
        soundboard_.mixInto(mono, numFrames, cfg);
    } else if (cfg.enabled) {
        // Stage 1: RNNoise-inspired Spectral Denoiser + Anti-Artifact VAD Gate
        denoiser_.process(mono, numFrames,
                          cfg.denoiseEnabled != 0, cfg.denoiseStrength,
                          cfg.vadGateEnabled != 0, cfg.vadThresholdDb);

        // Stage 2: Core Voice Transformation (DSP Formant Vocoder vs ONNX Streaming AI)
        EngineCore requested = static_cast<EngineCore>(cfg.engineCore);
        int32_t actualCore = static_cast<int32_t>(EngineCore::DSP_PRO);
        float aiPitch = 0.0f;
        bool ranAi = false;

        if ((requested == EngineCore::AI_ONNX || requested == EngineCore::HYBRID) && aiEngine_.isLoaded()) {
            ranAi = aiEngine_.process(mono, numFrames, cfg, &aiPitch);
            if (ranAi) {
                actualCore = static_cast<int32_t>(requested);
            }
        }

        if (!ranAi) {
            // Ultra-low latency C++ Formant-Decoupled Phase Vocoder + AutoTune
            vocoder_.process(mono, numFrames,
                             cfg.pitchSemitones,
                             cfg.formantSemitones,
                             cfg.autoTuneEnabled != 0,
                             static_cast<AutoTuneScale>(cfg.autoTuneScale),
                             cfg.autoTuneStrength,
                             cfg.dryWetMix);
        } else if (requested == EngineCore::HYBRID &&
                   (cfg.autoTuneEnabled || std::fabs(cfg.formantSemitones) > 0.1f)) {
            // Hybrid mode allows layering subtle formant sculpt or AutoTune over neural output
            vocoder_.process(mono, numFrames,
                             0.0f,
                             cfg.formantSemitones,
                             cfg.autoTuneEnabled != 0,
                             static_cast<AutoTuneScale>(cfg.autoTuneScale),
                             cfg.autoTuneStrength,
                             1.0f);
        }

        // Stage 3: Studio Rack (3-Band EQ + OTT Dynamics + Duixian 2.0 / Fun FX + FDN Reverb + Limiter)
        if (requested != EngineCore::AI_ONNX || !ranAi ||
            cfg.funFxType != static_cast<int32_t>(FunFxType::NONE) ||
            cfg.reverbPreset != static_cast<int32_t>(ReverbPreset::OFF) ||
            cfg.eqEnabled || cfg.ottEnabled) {
            rack_.process(mono, numFrames, cfg);
        }

        // Stage 4: Soundboard SFX Injection + BGM Sidechain Ducking
        soundboard_.mixInto(mono, numFrames, cfg);

        // Update telemetry
        float outSumSq = 0.0f, outPeak = 0.0f;
        for (int i = 0; i < numFrames; ++i) {
            float a = std::fabs(mono[i]);
            outSumSq += mono[i] * mono[i];
            if (a > outPeak) outPeak = a;
        }
        float outRms = std::sqrt(outSumSq / static_cast<float>(numFrames));
        auto t1 = std::chrono::steady_clock::now();
        float ms = std::chrono::duration<float, std::milli>(t1 - t0).count();

        AiModelInfo aiInfo = aiEngine_.getInfo();
        std::lock_guard<std::mutex> tlock(telemetryMutex_);
        telemetry_.inputRmsDb = linearToDb(inRms);
        telemetry_.inputPeakDb = linearToDb(inPeak);
        telemetry_.outputRmsDb = linearToDb(outRms);
        telemetry_.outputPeakDb = linearToDb(outPeak);
        telemetry_.detectedPitchHz = ranAi ? aiPitch : vocoder_.detectedPitchHz();
        telemetry_.processLatencyMs = 0.8f * telemetry_.processLatencyMs + 0.2f * ms;
        telemetry_.shoutLevel = rack_.lastShoutLevel();
        telemetry_.bgmDuckGain = soundboard_.currentDuckGain();
        telemetry_.vadActive = denoiser_.isSpeechActive() ? 1 : 0;
        telemetry_.activeEngineCore = actualCore;
        telemetry_.aiModelLoaded = aiInfo.loaded ? 1 : 0;
        telemetry_.aiArchType = static_cast<int32_t>(aiInfo.arch);
        telemetry_.activeSfxCount = soundboard_.activeSfxCount();
        telemetry_.sampleRate = sampleRate_;
        telemetry_.framesProcessed += static_cast<uint64_t>(numFrames);
        denoiser_.copySpectrum(telemetry_.spectrumBins);
        return;
    }

    // Disabled or muted telemetry update
    float outSumSq = 0.0f, outPeak = 0.0f;
    for (int i = 0; i < numFrames; ++i) {
        float a = std::fabs(mono[i]);
        outSumSq += mono[i] * mono[i];
        if (a > outPeak) outPeak = a;
    }
    float outRms = std::sqrt(outSumSq / static_cast<float>(numFrames));
    std::lock_guard<std::mutex> tlock(telemetryMutex_);
    telemetry_.inputRmsDb = linearToDb(inRms);
    telemetry_.inputPeakDb = linearToDb(inPeak);
    telemetry_.outputRmsDb = linearToDb(outRms);
    telemetry_.outputPeakDb = linearToDb(outPeak);
    telemetry_.vadActive = 0;
    telemetry_.activeSfxCount = soundboard_.activeSfxCount();
    telemetry_.sampleRate = sampleRate_;
    telemetry_.framesProcessed += static_cast<uint64_t>(numFrames);
}

} // namespace belial
