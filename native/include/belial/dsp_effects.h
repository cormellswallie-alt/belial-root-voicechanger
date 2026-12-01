#pragma once

#include "belial/types.h"

#include <cstdint>
#include <vector>

namespace belial {

// Numerically safe 2nd-order Biquad filter with automatic Nyquist clamping.
class Biquad {
public:
    void reset();
    void setHighPass(int sr, float freqHz, float q = 0.707f);
    void setLowPass(int sr, float freqHz, float q = 0.707f);
    void setBandPass(int sr, float freqHz, float q = 1.0f);
    void setPeaking(int sr, float freqHz, float q, float gainDb);
    void setLowShelf(int sr, float freqHz, float gainDb);
    void setHighShelf(int sr, float freqHz, float gainDb);

    inline float process(float x) {
        float y = b0_ * x + z1_;
        z1_ = b1_ * x - a1_ * y + z2_;
        z2_ = b2_ * x - a2_ * y;
        return y;
    }

private:
    float b0_ = 1.0f, b1_ = 0.0f, b2_ = 0.0f;
    float a1_ = 0.0f, a2_ = 0.0f;
    float z1_ = 0.0f, z2_ = 0.0f;
};

// Studio Mastering Rack: 3-Band EQ + OTT Dynamics + Duixian 2.0 (Shout-Triggered) + Fun FX + FDN Reverb + Brickwall Limiter.
class StudioRackEffects {
public:
    explicit StudioRackEffects(int sampleRate = 48000);

    void setSampleRate(int sampleRate);
    void reset();

    void process(float* mono, int numSamples, const VoiceConfig& cfg);

    float lastShoutLevel() const { return shoutLevel_; }

private:
    void updateFilters(const VoiceConfig& cfg);
    float processDuixianPro(float x, const VoiceConfig& cfg);
    float processFunFx(float x, const VoiceConfig& cfg);
    float processReverb(float x, const VoiceConfig& cfg);
    float nextNoise();

    int sampleRate_ = 48000;

    // Studio EQ + HPF
    Biquad hpfSub_;
    Biquad eqLow_;
    Biquad eqMid_;
    Biquad eqHigh_;
    float lastEqLow_ = -999.0f;
    float lastEqMid_ = -999.0f;
    float lastEqHigh_ = -999.0f;

    // OTT-style upward+downward dual compressor state
    float ottFastEnv_ = 0.01f;
    float ottSlowEnv_ = 0.01f;

    // Duixian 2.0 (Dynamic shout-triggered electric mic + clarity lock)
    Biquad dxPreHp_;
    Biquad dxClarity1_;
    Biquad dxClarity2_;
    Biquad dxNoiseBp_;
    Biquad dxPostLp_;
    Biquad dxPostHp_;
    float dxAgcEnv_ = 0.04f;
    float dxShoutEnv_ = 0.0f;
    float shoutLevel_ = 0.0f;
    float dxHumPhase_ = 0.0f;
    int dxCrackleCountdown_ = 240;
    float dxCrackleAmp_ = 0.0f;
    uint32_t rngState_ = 0x5EEDBEEFu;

    // Fun FX (Walkie-Talkie / Cyber Robot / Megaphone / Demon Chorus / Echo Chamber)
    Biquad fxBp1_;
    Biquad fxBp2_;
    float robotPhase_ = 0.0f;
    float chorusPhase_ = 0.0f;
    std::vector<float> echoBuf_;
    int echoWrite_ = 0;

    // 4-channel FDN Reverb (Hadamard feedback matrix + per-line damping)
    static constexpr int kFdnLines = 4;
    std::vector<float> fdnBuf_[kFdnLines];
    int fdnIdx_[kFdnLines] = {0};
    float fdnLp_[kFdnLines] = {0};

    // Brickwall master limiter
    float limEnv_ = 0.0f;
};

} // namespace belial
