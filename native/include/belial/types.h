#pragma once

#include <cstdint>
#include <cstring>

namespace belial {

constexpr uint32_t kProtocolMagic = 0x42454C36u; // "BEL6"
constexpr uint32_t kProtocolVersion = 6;
constexpr int kSpectrumBins = 32;
constexpr int kMaxPathLen = 256;

enum class EngineCore : int32_t {
    DSP_PRO = 0,     // Ultra-low latency C++ Phase Vocoder + Formant + Rack (<20ms)
    AI_ONNX = 1,     // Streaming ONNX Runtime neural voice conversion (RVC / DDSP-SVC / Generic)
    HYBRID = 2       // ONNX neural conversion + post-rack EQ/Reverb/Duixian/Soundboard
};

enum class FunFxType : int32_t {
    NONE = 0,
    DUIXIAN_PRO = 1, // Dynamic shout-triggered electric mic + clarity lock
    WALKIE_TALKIE = 2,
    ROBOT_CYBER = 3,
    MEGAPHONE = 4,
    DEMON_CHORUS = 5,
    ECHO_CHAMBER = 6
};

enum class ReverbPreset : int32_t {
    OFF = 0,
    STUDIO = 1,
    BATHROOM = 2,
    KTV = 3,
    CONCERT = 4
};

enum class AutoTuneScale : int32_t {
    CHROMATIC = 0,
    C_MAJOR = 1,
    A_MINOR = 2,
    PENTATONIC_MAJOR = 3
};

enum class BuiltinSfxId : int32_t {
    AIRHORN = 0,
    SIREN = 1,
    CENSOR_BEEP = 2,
    DING_DONG = 3,
    FANFARE = 4,
    ELECTRIC_ZAP = 5,
    SLIDE_WHISTLE = 6,
    BURST_FIRE = 7,
    CUSTOM_SLOT_0 = 8,
    CUSTOM_SLOT_1 = 9,
    CUSTOM_SLOT_2 = 10,
    CUSTOM_SLOT_3 = 11,
    COUNT = 12
};

// Plain-old-data configuration shared identically across JNI, Daemon IPC, and Zygisk.
struct VoiceConfig {
    uint32_t version = kProtocolVersion;
    uint32_t flags = 0;

    int32_t enabled = 1;
    int32_t micMuted = 0;
    int32_t engineCore = static_cast<int32_t>(EngineCore::DSP_PRO);

    // Pre-conditioning: Spectral Denoiser + VAD gate
    int32_t denoiseEnabled = 1;
    float denoiseStrength = 0.65f;       // 0.0 - 1.0
    int32_t vadGateEnabled = 1;
    float vadThresholdDb = -46.0f;       // -65.0 to -20.0 dBFS

    // Core Pitch & Formant decoupled vocoder
    float pitchSemitones = 0.0f;         // -12.0 to +12.0
    float formantSemitones = 0.0f;       // -8.0 to +8.0 (independent vocal tract length)
    float dryWetMix = 1.0f;              // 0.0 (dry) - 1.0 (wet)

    // AutoTune pitch quantization
    int32_t autoTuneEnabled = 0;
    int32_t autoTuneScale = static_cast<int32_t>(AutoTuneScale::C_MAJOR);
    float autoTuneStrength = 0.85f;      // 0.0 - 1.0 (retune snap)

    // Studio Rack: 3-band EQ & OTT-style dynamics
    int32_t eqEnabled = 1;
    float eqLowGainDb = 0.0f;            // -12 to +12 dB (180 Hz shelf)
    float eqMidGainDb = 1.5f;            // -12 to +12 dB (2.2 kHz presence)
    float eqHighGainDb = 1.0f;           // -12 to +12 dB (6.5 kHz air)
    int32_t ottEnabled = 1;
    float ottAmount = 0.35f;             // 0.0 - 1.0

    // Fun FX & Duixian 2.0 (Shout-Triggered)
    int32_t funFxType = static_cast<int32_t>(FunFxType::NONE);
    float duixianLoudness = 0.85f;       // 0.0 - 1.0
    float duixianGrit = 0.65f;           // 0.0 - 1.0 (hum + crackle + mic breakup)
    float duixianShoutSens = 0.55f;      // 0.0 - 1.0 (dynamic shout trigger sensitivity)
    float funFxIntensity = 0.70f;        // 0.0 - 1.0

    // Spatial FDN Reverb
    int32_t reverbPreset = static_cast<int32_t>(ReverbPreset::OFF);
    float reverbWet = 0.22f;             // 0.0 - 0.85

    // Soundboard & BGM Sidechain Ducking
    float sfxVolume = 0.85f;             // 0.0 - 1.5
    float bgmVolume = 0.35f;             // 0.0 - 1.0
    int32_t bgmPlaying = 0;
    int32_t bgmLoop = 1;
    int32_t bgmDuckingEnabled = 1;
    float bgmDuckingDepth = 0.72f;       // 0.0 - 0.95 (how much BGM ducks when speaking)

    // Output master
    float outputGainDb = 0.0f;           // -12 to +18 dB

    // ONNX AI Neural Voice Conversion parameters
    float aiPitchShift = 0.0f;           // -12 to +12 semitones passed to f0/pitchf
    float aiIndexMix = 0.50f;            // 0.0 - 1.0 blend / feature strength
    int32_t aiBlockMs = 160;             // 80 - 320 ms streaming frame size
    int32_t aiUseNnapi = 0;              // 0=CPU NEON/XNNPACK, 1=NNAPI/GPU if available
    char aiModelPath[kMaxPathLen] = {0};
    char aiEncoderPath[kMaxPathLen] = {0}; // Optional ContentVec/HuBERT ONNX encoder for RVC v2

    void sanitize() {
        auto clampf = [](float v, float lo, float hi) {
            if (!(v >= lo)) return lo;
            if (v > hi) return hi;
            return v;
        };
        enabled = enabled ? 1 : 0;
        micMuted = micMuted ? 1 : 0;
        if (engineCore < 0 || engineCore > 2) engineCore = 0;
        denoiseEnabled = denoiseEnabled ? 1 : 0;
        denoiseStrength = clampf(denoiseStrength, 0.0f, 1.0f);
        vadGateEnabled = vadGateEnabled ? 1 : 0;
        vadThresholdDb = clampf(vadThresholdDb, -70.0f, -15.0f);
        pitchSemitones = clampf(pitchSemitones, -12.0f, 12.0f);
        formantSemitones = clampf(formantSemitones, -8.0f, 8.0f);
        dryWetMix = clampf(dryWetMix, 0.0f, 1.0f);
        autoTuneEnabled = autoTuneEnabled ? 1 : 0;
        if (autoTuneScale < 0 || autoTuneScale > 3) autoTuneScale = 1;
        autoTuneStrength = clampf(autoTuneStrength, 0.0f, 1.0f);
        eqEnabled = eqEnabled ? 1 : 0;
        eqLowGainDb = clampf(eqLowGainDb, -12.0f, 12.0f);
        eqMidGainDb = clampf(eqMidGainDb, -12.0f, 12.0f);
        eqHighGainDb = clampf(eqHighGainDb, -12.0f, 12.0f);
        ottEnabled = ottEnabled ? 1 : 0;
        ottAmount = clampf(ottAmount, 0.0f, 1.0f);
        if (funFxType < 0 || funFxType > 6) funFxType = 0;
        duixianLoudness = clampf(duixianLoudness, 0.0f, 1.0f);
        duixianGrit = clampf(duixianGrit, 0.0f, 1.0f);
        duixianShoutSens = clampf(duixianShoutSens, 0.0f, 1.0f);
        funFxIntensity = clampf(funFxIntensity, 0.0f, 1.0f);
        if (reverbPreset < 0 || reverbPreset > 4) reverbPreset = 0;
        reverbWet = clampf(reverbWet, 0.0f, 0.85f);
        sfxVolume = clampf(sfxVolume, 0.0f, 1.5f);
        bgmVolume = clampf(bgmVolume, 0.0f, 1.0f);
        bgmPlaying = bgmPlaying ? 1 : 0;
        bgmLoop = bgmLoop ? 1 : 0;
        bgmDuckingEnabled = bgmDuckingEnabled ? 1 : 0;
        bgmDuckingDepth = clampf(bgmDuckingDepth, 0.0f, 0.95f);
        outputGainDb = clampf(outputGainDb, -12.0f, 18.0f);
        aiPitchShift = clampf(aiPitchShift, -12.0f, 12.0f);
        aiIndexMix = clampf(aiIndexMix, 0.0f, 1.0f);
        if (aiBlockMs < 60) aiBlockMs = 60;
        if (aiBlockMs > 400) aiBlockMs = 400;
        aiModelPath[kMaxPathLen - 1] = '\0';
        aiEncoderPath[kMaxPathLen - 1] = '\0';
    }
};

struct TelemetrySnapshot {
    float inputRmsDb = -90.0f;
    float inputPeakDb = -90.0f;
    float outputRmsDb = -90.0f;
    float outputPeakDb = -90.0f;
    float detectedPitchHz = 0.0f;
    float processLatencyMs = 0.0f;
    float shoutLevel = 0.0f;             // 0.0 - 1.0 real-time Duixian shout trigger meter
    float bgmDuckGain = 1.0f;            // 0.0 - 1.0 current BGM ducking multiplier
    int32_t vadActive = 0;
    int32_t activeEngineCore = 0;        // actual engine currently executing (falls back if AI unavailable)
    int32_t aiModelLoaded = 0;
    int32_t aiArchType = 0;              // 0=none, 1=GenericPCM, 2=DDSP-SVC, 3=RVC-v2
    int32_t activeSfxCount = 0;
    int32_t sampleRate = 48000;
    uint64_t framesProcessed = 0;
    float spectrumBins[kSpectrumBins] = {0};
};

// IPC message commands for belial_audiod
enum class IpcOpcode : uint32_t {
    PING = 1,
    SET_CONFIG = 2,
    GET_CONFIG = 3,
    GET_TELEMETRY = 4,
    PROCESS_PCM16 = 5,
    PROCESS_FLOAT = 6,
    TRIGGER_SFX = 7,
    STOP_ALL_SFX = 8,
    LOAD_CUSTOM_SFX = 9,
    LOAD_BGM_PCM16 = 10,
    BGM_CONTROL = 11,
    LOAD_AI_MODEL = 12,
    UNLOAD_AI_MODEL = 13,
    RESET_STATE = 14
};

struct IpcHeader {
    uint32_t magic = kProtocolMagic;
    uint32_t opcode = 0;
    uint32_t payloadBytes = 0;
    int32_t param1 = 0;   // e.g. sampleRate or sfxId
    int32_t param2 = 0;   // e.g. channels or flag
    int32_t status = 0;   // response status (0 = OK)
};

} // namespace belial
