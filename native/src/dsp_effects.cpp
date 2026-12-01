#include "belial/dsp_effects.h"

#include <algorithm>
#include <cmath>

namespace belial {

namespace {
constexpr float kPi = 3.14159265358979323846f;
constexpr float kTwoPi = 6.28318530717958647692f;

float clampFreq(int sr, float freqHz) {
    float nyq = static_cast<float>(sr) * 0.45f;
    return std::max(20.0f, std::min(nyq, freqHz));
}
} // namespace

void Biquad::reset() {
    z1_ = 0.0f;
    z2_ = 0.0f;
}

void Biquad::setHighPass(int sr, float freqHz, float q) {
    float f = clampFreq(sr, freqHz);
    float w0 = kTwoPi * f / static_cast<float>(sr);
    float cs = std::cos(w0), sn = std::sin(w0);
    float alpha = sn / (2.0f * std::max(0.1f, q));
    float a0 = 1.0f + alpha;
    b0_ = ((1.0f + cs) * 0.5f) / a0;
    b1_ = (-(1.0f + cs)) / a0;
    b2_ = ((1.0f + cs) * 0.5f) / a0;
    a1_ = (-2.0f * cs) / a0;
    a2_ = (1.0f - alpha) / a0;
}

void Biquad::setLowPass(int sr, float freqHz, float q) {
    float f = clampFreq(sr, freqHz);
    float w0 = kTwoPi * f / static_cast<float>(sr);
    float cs = std::cos(w0), sn = std::sin(w0);
    float alpha = sn / (2.0f * std::max(0.1f, q));
    float a0 = 1.0f + alpha;
    b0_ = ((1.0f - cs) * 0.5f) / a0;
    b1_ = (1.0f - cs) / a0;
    b2_ = ((1.0f - cs) * 0.5f) / a0;
    a1_ = (-2.0f * cs) / a0;
    a2_ = (1.0f - alpha) / a0;
}

void Biquad::setBandPass(int sr, float freqHz, float q) {
    float f = clampFreq(sr, freqHz);
    float w0 = kTwoPi * f / static_cast<float>(sr);
    float cs = std::cos(w0), sn = std::sin(w0);
    float alpha = sn / (2.0f * std::max(0.1f, q));
    float a0 = 1.0f + alpha;
    b0_ = alpha / a0;
    b1_ = 0.0f;
    b2_ = -alpha / a0;
    a1_ = (-2.0f * cs) / a0;
    a2_ = (1.0f - alpha) / a0;
}

void Biquad::setPeaking(int sr, float freqHz, float q, float gainDb) {
    float f = clampFreq(sr, freqHz);
    float A = std::pow(10.0f, gainDb / 40.0f);
    float w0 = kTwoPi * f / static_cast<float>(sr);
    float cs = std::cos(w0), sn = std::sin(w0);
    float alpha = sn / (2.0f * std::max(0.1f, q));
    float a0 = 1.0f + alpha / A;
    b0_ = (1.0f + alpha * A) / a0;
    b1_ = (-2.0f * cs) / a0;
    b2_ = (1.0f - alpha * A) / a0;
    a1_ = (-2.0f * cs) / a0;
    a2_ = (1.0f - alpha / A) / a0;
}

void Biquad::setLowShelf(int sr, float freqHz, float gainDb) {
    float f = clampFreq(sr, freqHz);
    float A = std::pow(10.0f, gainDb / 40.0f);
    float w0 = kTwoPi * f / static_cast<float>(sr);
    float cs = std::cos(w0), sn = std::sin(w0);
    float alpha = sn * 0.5f * std::sqrt(2.0f);
    float twoSqrtA = 2.0f * std::sqrt(A) * alpha;
    float a0 = (A + 1.0f) + (A - 1.0f) * cs + twoSqrtA;
    b0_ = (A * ((A + 1.0f) - (A - 1.0f) * cs + twoSqrtA)) / a0;
    b1_ = (2.0f * A * ((A - 1.0f) - (A + 1.0f) * cs)) / a0;
    b2_ = (A * ((A + 1.0f) - (A - 1.0f) * cs - twoSqrtA)) / a0;
    a1_ = (-2.0f * ((A - 1.0f) + (A + 1.0f) * cs)) / a0;
    a2_ = ((A + 1.0f) + (A - 1.0f) * cs - twoSqrtA) / a0;
}

void Biquad::setHighShelf(int sr, float freqHz, float gainDb) {
    float f = clampFreq(sr, freqHz);
    float A = std::pow(10.0f, gainDb / 40.0f);
    float w0 = kTwoPi * f / static_cast<float>(sr);
    float cs = std::cos(w0), sn = std::sin(w0);
    float alpha = sn * 0.5f * std::sqrt(2.0f);
    float twoSqrtA = 2.0f * std::sqrt(A) * alpha;
    float a0 = (A + 1.0f) - (A - 1.0f) * cs + twoSqrtA;
    b0_ = (A * ((A + 1.0f) + (A - 1.0f) * cs + twoSqrtA)) / a0;
    b1_ = (-2.0f * A * ((A - 1.0f) + (A + 1.0f) * cs)) / a0;
    b2_ = (A * ((A + 1.0f) + (A - 1.0f) * cs - twoSqrtA)) / a0;
    a1_ = (2.0f * ((A - 1.0f) - (A + 1.0f) * cs)) / a0;
    a2_ = ((A + 1.0f) - (A - 1.0f) * cs - twoSqrtA) / a0;
}

StudioRackEffects::StudioRackEffects(int sampleRate) : sampleRate_(sampleRate > 0 ? sampleRate : 48000) {
    setSampleRate(sampleRate_);
}

void StudioRackEffects::setSampleRate(int sampleRate) {
    sampleRate_ = (sampleRate > 0) ? sampleRate : 48000;

    hpfSub_.setHighPass(sampleRate_, 75.0f, 0.707f);
    dxPreHp_.setHighPass(sampleRate_, 220.0f, 0.75f);
    dxClarity1_.setPeaking(sampleRate_, 1200.0f, 1.15f, 3.0f);
    dxClarity2_.setPeaking(sampleRate_, 2550.0f, 1.10f, 6.0f);
    dxNoiseBp_.setBandPass(sampleRate_, 1900.0f, 0.75f);
    dxPostLp_.setLowPass(sampleRate_, 4900.0f, 0.75f);
    dxPostHp_.setHighPass(sampleRate_, 155.0f, 0.707f);

    fxBp1_.setBandPass(sampleRate_, 1450.0f, 1.35f);
    fxBp2_.setPeaking(sampleRate_, 2200.0f, 1.6f, 7.5f);

    // Echo delay buffer: 600ms
    echoBuf_.assign(std::max(1024, static_cast<int>(sampleRate_ * 0.60f)), 0.0f);

    // Mutually prime FDN delay line lengths (~29ms, 37ms, 43ms, 53ms)
    static constexpr float kFdnMs[kFdnLines] = {0.0293f, 0.0371f, 0.0437f, 0.0533f};
    for (int i = 0; i < kFdnLines; ++i) {
        int len = std::max(64, static_cast<int>(sampleRate_ * kFdnMs[i]));
        fdnBuf_[i].assign(len, 0.0f);
        fdnIdx_[i] = 0;
        fdnLp_[i] = 0.0f;
    }

    lastEqLow_ = -999.0f;
    lastEqMid_ = -999.0f;
    lastEqHigh_ = -999.0f;
    reset();
}

void StudioRackEffects::reset() {
    hpfSub_.reset();
    eqLow_.reset();
    eqMid_.reset();
    eqHigh_.reset();
    dxPreHp_.reset();
    dxClarity1_.reset();
    dxClarity2_.reset();
    dxNoiseBp_.reset();
    dxPostLp_.reset();
    dxPostHp_.reset();
    fxBp1_.reset();
    fxBp2_.reset();
    std::fill(echoBuf_.begin(), echoBuf_.end(), 0.0f);
    echoWrite_ = 0;
    for (int i = 0; i < kFdnLines; ++i) {
        std::fill(fdnBuf_[i].begin(), fdnBuf_[i].end(), 0.0f);
        fdnIdx_[i] = 0;
        fdnLp_[i] = 0.0f;
    }
    ottFastEnv_ = 0.01f;
    ottSlowEnv_ = 0.01f;
    dxAgcEnv_ = 0.04f;
    dxShoutEnv_ = 0.0f;
    shoutLevel_ = 0.0f;
    dxHumPhase_ = 0.0f;
    dxCrackleCountdown_ = 240;
    dxCrackleAmp_ = 0.0f;
    robotPhase_ = 0.0f;
    chorusPhase_ = 0.0f;
    limEnv_ = 0.0f;
}

void StudioRackEffects::updateFilters(const VoiceConfig& cfg) {
    if (std::fabs(cfg.eqLowGainDb - lastEqLow_) > 0.05f) {
        eqLow_.setLowShelf(sampleRate_, 180.0f, cfg.eqLowGainDb);
        lastEqLow_ = cfg.eqLowGainDb;
    }
    if (std::fabs(cfg.eqMidGainDb - lastEqMid_) > 0.05f) {
        eqMid_.setPeaking(sampleRate_, 2200.0f, 1.1f, cfg.eqMidGainDb);
        lastEqMid_ = cfg.eqMidGainDb;
    }
    if (std::fabs(cfg.eqHighGainDb - lastEqHigh_) > 0.05f) {
        eqHigh_.setHighShelf(sampleRate_, 6500.0f, cfg.eqHighGainDb);
        lastEqHigh_ = cfg.eqHighGainDb;
    }
}

float StudioRackEffects::nextNoise() {
    uint32_t x = rngState_;
    x ^= x << 13;
    x ^= x >> 17;
    x ^= x << 5;
    rngState_ = x;
    return static_cast<float>(static_cast<int32_t>(x)) * 4.656612875e-10f; // [-1, 1]
}

float StudioRackEffects::processDuixianPro(float x, const VoiceConfig& cfg) {
    // 1. Speech clarity lock: cut mud below 220Hz and boost 1.2kHz + 2.55kHz consonants
    float v = dxPreHp_.process(x);
    v = dxClarity1_.process(v);
    v = dxClarity2_.process(v);

    // 2. Dynamic Shout Detector: tracks loud peaks to ramp electric-mic breakup when shouting!
    float absV = std::fabs(v);
    float shoutAtk = 1.0f - std::exp(-1.0f / (0.008f * sampleRate_));
    float shoutRel = 1.0f - std::exp(-1.0f / (0.220f * sampleRate_));
    dxShoutEnv_ += (absV > dxShoutEnv_ ? shoutAtk : shoutRel) * (absV - dxShoutEnv_);

    float shoutThreshold = 0.28f - 0.18f * cfg.duixianShoutSens; // 0.10 to 0.28
    float instantShout = std::max(0.0f, std::min(1.0f, (dxShoutEnv_ - shoutThreshold) / 0.24f));
    shoutLevel_ = 0.995f * shoutLevel_ + 0.005f * instantShout;

    // 3. Aggressive fast speech AGC leveling (pushes even normal speech into massive loudness)
    float agcAtk = 1.0f - std::exp(-1.0f / (0.004f * sampleRate_));
    float agcRel = 1.0f - std::exp(-1.0f / (0.085f * sampleRate_));
    dxAgcEnv_ += (absV > dxAgcEnv_ ? agcAtk : agcRel) * (absV - dxAgcEnv_);

    float targetLevel = 0.42f + 0.34f * cfg.duixianLoudness;
    float maxAgcGain = 3.5f + 5.0f * cfg.duixianLoudness;
    float speechActivity = std::min(1.0f, dxAgcEnv_ * 14.0f);
    float agcGain = std::min(maxAgcGain, targetLevel / (dxAgcEnv_ + 0.025f));
    float leveled = v * (1.0f + (agcGain - 1.0f) * (0.25f + 0.75f * speechActivity));

    // 4. Authentic cheap-mic noise + shout-coupled breakup & micro-crackle
    dxHumPhase_ += kTwoPi * 50.0f / static_cast<float>(sampleRate_);
    if (dxHumPhase_ >= kTwoPi) dxHumPhase_ -= kTwoPi;
    float hum = (0.65f * std::sin(dxHumPhase_) + 0.35f * std::sin(3.0f * dxHumPhase_));

    float shapedHiss = dxNoiseBp_.process(nextNoise());

    // Micro-crackle bursts trigger much harder when shouting
    if (--dxCrackleCountdown_ <= 0) {
        float prob = (0.06f + 0.22f * shoutLevel_) * cfg.duixianGrit;
        float rnd = 0.5f * (nextNoise() + 1.0f);
        if (rnd < prob && speechActivity > 0.15f) {
            dxCrackleAmp_ = (0.14f + 0.28f * shoutLevel_) * (nextNoise() > 0.0f ? 1.0f : -1.0f);
        } else {
            dxCrackleAmp_ = 0.0f;
        }
        dxCrackleCountdown_ = std::max(18, static_cast<int>((0.003f + 0.007f * rnd) * sampleRate_));
    }
    dxCrackleAmp_ *= 0.78f;

    float grit = cfg.duixianGrit;
    float idleFloor = grit * (0.014f * hum + 0.024f * shapedHiss);
    float dynamicGrit = grit * speechActivity * (0.06f + 0.16f * shoutLevel_) * shapedHiss + dxCrackleAmp_;

    float dirty = leveled + idleFloor + dynamicGrit;

    // 5. Asymmetric tube/cheap-preamp overdrive + subtle lo-fi bit-crunch (ramps with shout!)
    float drive = 1.65f + 1.85f * cfg.duixianLoudness + 1.75f * shoutLevel_ * grit;
    float driven = std::tanh(dirty * drive + 0.08f * grit) * 1.08f;

    // Blend a touch of 6-bit crunch only during loud shout transients to preserve intelligibility
    float crunchMix = 0.08f * grit + 0.14f * shoutLevel_ * grit;
    float quantized = std::round(driven * 18.0f) / 18.0f;
    float out = driven * (1.0f - crunchMix) + quantized * crunchMix;

    // 6. Post band shaping to lock telephone/mic punch & keep words crisp
    out = dxPostLp_.process(out);
    out = dxPostHp_.process(out);
    return out;
}

float StudioRackEffects::processFunFx(float x, const VoiceConfig& cfg) {
    FunFxType fx = static_cast<FunFxType>(cfg.funFxType);
    if (fx == FunFxType::NONE) {
        shoutLevel_ *= 0.99f;
        return x;
    }
    if (fx == FunFxType::DUIXIAN_PRO) {
        return processDuixianPro(x, cfg);
    }

    shoutLevel_ *= 0.99f;
    float amt = cfg.funFxIntensity;
    int bufLen = static_cast<int>(echoBuf_.size());

    switch (fx) {
        case FunFxType::WALKIE_TALKIE: {
            float radio = fxBp1_.process(x) * 2.2f;
            radio = std::tanh(radio * (1.8f + 2.0f * amt));
            float staticNoise = dxNoiseBp_.process(nextNoise()) * (0.035f * amt);
            float out = radio * 0.92f + staticNoise;
            return x * (1.0f - amt) + out * amt;
        }
        case FunFxType::ROBOT_CYBER: {
            // Ring modulator (65Hz carrier) + short metallic comb resonator (6.5ms)
            robotPhase_ += kTwoPi * 65.0f / static_cast<float>(sampleRate_);
            if (robotPhase_ >= kTwoPi) robotPhase_ -= kTwoPi;
            float ring = x * (0.45f + 0.55f * std::sin(robotPhase_));

            int combDelay = std::max(8, std::min(bufLen - 1, static_cast<int>(0.0065f * sampleRate_)));
            int readPos = (echoWrite_ - combDelay + bufLen) % bufLen;
            float comb = ring + 0.68f * echoBuf_[readPos];
            echoBuf_[echoWrite_] = std::tanh(comb * 0.95f);
            echoWrite_ = (echoWrite_ + 1) % bufLen;
            return x * (1.0f - amt) + comb * amt;
        }
        case FunFxType::MEGAPHONE: {
            // Horn resonance peak at 2.2kHz + hard bullhorn compression + outdoor slapback (115ms)
            float horn = dxPreHp_.process(x);
            horn = fxBp2_.process(horn);
            horn = std::tanh(horn * (2.6f + 2.4f * amt)) * 1.15f;
            int slapDelay = std::max(16, std::min(bufLen - 1, static_cast<int>(0.115f * sampleRate_)));
            int readPos = (echoWrite_ - slapDelay + bufLen) % bufLen;
            float slap = echoBuf_[readPos];
            echoBuf_[echoWrite_] = horn + 0.25f * slap;
            echoWrite_ = (echoWrite_ + 1) % bufLen;
            return x * (1.0f - amt) + (horn + 0.32f * slap) * amt;
        }
        case FunFxType::DEMON_CHORUS: {
            // Dual-LFO detuned chorus + sub-octave growl saturation
            chorusPhase_ += kTwoPi * 1.8f / static_cast<float>(sampleRate_);
            if (chorusPhase_ >= kTwoPi) chorusPhase_ -= kTwoPi;
            float modMs = 0.014f + 0.006f * std::sin(chorusPhase_);
            int d1 = std::max(8, std::min(bufLen - 1, static_cast<int>(modMs * sampleRate_)));
            int d2 = std::max(8, std::min(bufLen - 1, static_cast<int>((0.028f - 0.005f * std::cos(chorusPhase_)) * sampleRate_)));
            float tap1 = echoBuf_[(echoWrite_ - d1 + bufLen) % bufLen];
            float tap2 = echoBuf_[(echoWrite_ - d2 + bufLen) % bufLen];
            echoBuf_[echoWrite_] = x;
            echoWrite_ = (echoWrite_ + 1) % bufLen;
            float thick = std::tanh((x + 0.6f * tap1 + 0.5f * tap2) * 1.35f);
            return x * (1.0f - amt) + thick * amt;
        }
        case FunFxType::ECHO_CHAMBER: {
            int delaySamp = std::max(32, std::min(bufLen - 1, static_cast<int>(0.24f * sampleRate_)));
            int readPos = (echoWrite_ - delaySamp + bufLen) % bufLen;
            float delayed = echoBuf_[readPos];
            echoBuf_[echoWrite_] = x + delayed * (0.35f + 0.35f * amt);
            echoWrite_ = (echoWrite_ + 1) % bufLen;
            return x + delayed * (0.55f * amt);
        }
        default:
            return x;
    }
}

float StudioRackEffects::processReverb(float x, const VoiceConfig& cfg) {
    ReverbPreset preset = static_cast<ReverbPreset>(cfg.reverbPreset);
    if (preset == ReverbPreset::OFF || cfg.reverbWet <= 0.001f) return x;

    float feedback = 0.45f;
    float damp = 0.45f;
    switch (preset) {
        case ReverbPreset::STUDIO:   feedback = 0.42f; damp = 0.55f; break;
        case ReverbPreset::BATHROOM: feedback = 0.64f; damp = 0.25f; break;
        case ReverbPreset::KTV:      feedback = 0.72f; damp = 0.42f; break;
        case ReverbPreset::CONCERT:  feedback = 0.82f; damp = 0.35f; break;
        default: break;
    }

    // Read 4 delay lines
    float d[kFdnLines];
    for (int i = 0; i < kFdnLines; ++i) {
        float raw = fdnBuf_[i][fdnIdx_[i]];
        fdnLp_[i] = damp * fdnLp_[i] + (1.0f - damp) * raw;
        d[i] = fdnLp_[i];
    }

    // Orthogonal 4x4 Hadamard feedback matrix (energy-preserving, lush metallic-free tail)
    float h0 = 0.5f * (d[0] + d[1] + d[2] + d[3]);
    float h1 = 0.5f * (d[0] - d[1] + d[2] - d[3]);
    float h2 = 0.5f * (d[0] + d[1] - d[2] - d[3]);
    float h3 = 0.5f * (d[0] - d[1] - d[2] + d[3]);
    float h[kFdnLines] = {h0, h1, h2, h3};

    for (int i = 0; i < kFdnLines; ++i) {
        fdnBuf_[i][fdnIdx_[i]] = x * 0.35f + h[i] * feedback;
        fdnIdx_[i] = (fdnIdx_[i] + 1) % static_cast<int>(fdnBuf_[i].size());
    }

    float wet = 0.25f * (d[0] - d[1] + d[2] - d[3]);
    return x * (1.0f - cfg.reverbWet * 0.45f) + wet * cfg.reverbWet;
}

void StudioRackEffects::process(float* mono, int numSamples, const VoiceConfig& cfg) {
    if (!mono || numSamples <= 0) return;

    updateFilters(cfg);

    const float fastAtk = 1.0f - std::exp(-1.0f / (0.005f * sampleRate_));
    const float fastRel = 1.0f - std::exp(-1.0f / (0.090f * sampleRate_));
    const float limAtk  = 1.0f - std::exp(-1.0f / (0.001f * sampleRate_));
    const float limRel  = 1.0f - std::exp(-1.0f / (0.065f * sampleRate_));
    const float masterGain = std::pow(10.0f, cfg.outputGainDb / 20.0f);

    for (int i = 0; i < numSamples; ++i) {
        float x = hpfSub_.process(mono[i]);

        // 1. 3-Band Studio Parametric EQ
        if (cfg.eqEnabled) {
            x = eqLow_.process(x);
            x = eqMid_.process(x);
            x = eqHigh_.process(x);
        }

        // 2. OTT-style Upward + Downward Dynamics (broadcast polish & loudness punch)
        if (cfg.ottEnabled && cfg.ottAmount > 0.005f) {
            float a = std::fabs(x);
            ottFastEnv_ += (a > ottFastEnv_ ? fastAtk : fastRel) * (a - ottFastEnv_);
            float gain = 1.0f;
            if (ottFastEnv_ > 0.26f) {
                // Downward compression above -11.7 dBFS
                gain = (0.26f + (ottFastEnv_ - 0.26f) * 0.32f) / (ottFastEnv_ + 1e-6f);
            } else if (ottFastEnv_ > 0.012f && ottFastEnv_ < 0.14f) {
                // Upward expansion/boost for quiet speech detail
                float ratio = 0.14f / (ottFastEnv_ + 0.01f);
                gain = 1.0f + std::min(1.4f, (ratio - 1.0f) * 0.32f);
            }
            float ottSample = x * gain * 1.12f;
            x = x * (1.0f - cfg.ottAmount) + ottSample * cfg.ottAmount;
        }

        // 3. Duixian 2.0 or Fun FX
        x = processFunFx(x, cfg);

        // 4. Spatial FDN Reverb
        x = processReverb(x, cfg);

        // 5. Master output gain + Brickwall peak maximizer (-0.3 dBFS ceiling = 0.965)
        x *= masterGain;
        float ax = std::fabs(x);
        limEnv_ += (ax > limEnv_ ? limAtk : limRel) * (ax - limEnv_);
        constexpr float kCeiling = 0.965f;
        if (limEnv_ > kCeiling) {
            x *= kCeiling / limEnv_;
        }
        if (x > kCeiling) x = kCeiling;
        else if (x < -kCeiling) x = -kCeiling;
        if (!(x == x)) x = 0.0f; // NaN guard

        mono[i] = x;
    }
}

} // namespace belial
