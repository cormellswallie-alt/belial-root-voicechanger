#pragma once

#include "belial/ai_onnx_engine.h"
#include "belial/dsp_effects.h"
#include "belial/formant_vocoder.h"
#include "belial/soundboard_mixer.h"
#include "belial/spectral_denoiser.h"
#include "belial/types.h"

#include <atomic>
#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

namespace belial {

// Master Unified Voice Changer Engine.
// Combines: Spectral Denoiser + VAD -> Dual Core (DSP Formant Vocoder/AutoTune OR Streaming ONNX AI)
// -> Studio Rack (3-Band EQ, OTT Dynamics, Duixian 2.0 Shout-Triggered, Fun FX, FDN Reverb)
// -> Polyphonic Soundboard & Sidechain-Ducked BGM Mixer -> Real-Time Telemetry.
class VoiceEngine {
public:
    explicit VoiceEngine(int sampleRate = 48000, int channels = 1);

    void setFormat(int sampleRate, int channels);
    void setConfig(const VoiceConfig& cfg);
    VoiceConfig getConfig() const;
    void reset();

    // Process PCM16 interleaved buffer in-place.
    void processPcm16(int16_t* samples, int numSamples);

    // Process float32 interleaved buffer in-place.
    void processFloat(float* samples, int numSamples);

    // Soundboard & BGM controls
    void triggerSfx(int sfxId, float gain = 1.0f);
    void stopAllSfx();
    bool loadCustomSfx(int slotId, const float* samples, int count, int srcSampleRate);
    bool loadBgmTrack(const float* samples, int count, int srcSampleRate);
    void setBgmPlaying(bool playing, bool restart = false);

    // AI ONNX model controls
    bool loadAiModel(const std::string& modelPath, const std::string& encoderPath = "", bool useNnapi = false);
    void unloadAiModel();
    AiModelInfo getAiModelInfo() const;
    AiOnnxEngine& aiEngine() { return aiEngine_; }

    // Real-time telemetry snapshot (thread-safe for UI 60fps polling)
    TelemetrySnapshot getTelemetry() const;

private:
    void processMonoBlock(float* mono, int numFrames);
    static float linearToDb(float v);

    int sampleRate_ = 48000;
    int channels_ = 1;

    mutable std::mutex cfgMutex_;
    VoiceConfig config_;

    SpectralDenoiser denoiser_;
    FormantVocoder vocoder_;
    AiOnnxEngine aiEngine_;
    StudioRackEffects rack_;
    SoundboardMixer soundboard_;

    std::vector<float> monoScratch_;

    mutable std::mutex telemetryMutex_;
    TelemetrySnapshot telemetry_;
};

} // namespace belial
