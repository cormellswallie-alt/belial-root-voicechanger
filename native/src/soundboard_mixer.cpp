#include "belial/soundboard_mixer.h"

#include <algorithm>
#include <cmath>

namespace belial {

namespace {
constexpr float kTwoPi = 6.28318530717958647692f;
}

SoundboardMixer::SoundboardMixer(int sampleRate)
    : sampleRate_(sampleRate > 0 ? sampleRate : 48000) {
    synthesizeBuiltins();
}

void SoundboardMixer::setSampleRate(int sampleRate) {
    if (sampleRate > 0 && sampleRate != sampleRate_) {
        std::lock_guard<std::mutex> lock(mutex_);
        int oldSr = sampleRate_;
        sampleRate_ = sampleRate;
        // Resample custom slots & BGM to match new stream sample rate
        for (int s = static_cast<int>(BuiltinSfxId::CUSTOM_SLOT_0);
             s < static_cast<int>(BuiltinSfxId::COUNT); ++s) {
            if (!sfxBank_[s].empty()) {
                sfxBank_[s] = resampleLinear(sfxBank_[s].data(),
                                             static_cast<int>(sfxBank_[s].size()), oldSr, sampleRate_);
            }
        }
        if (!bgmPcm_.empty()) {
            bgmPcm_ = resampleLinear(bgmPcm_.data(), static_cast<int>(bgmPcm_.size()), oldSr, sampleRate_);
            bgmPos_ = 0;
        }
        synthesizeBuiltins();
        for (auto& v : voices_) v.active = false;
    }
}

void SoundboardMixer::reset() {
    std::lock_guard<std::mutex> lock(mutex_);
    for (auto& v : voices_) v.active = false;
    bgmPos_ = 0;
    voiceEnv_ = 0.0f;
    duckGain_ = 1.0f;
}

std::vector<float> SoundboardMixer::resampleLinear(const float* in, int count, int srcSr, int dstSr) {
    if (!in || count <= 0 || srcSr <= 0 || dstSr <= 0) return {};
    if (srcSr == dstSr) return std::vector<float>(in, in + count);
    double ratio = static_cast<double>(dstSr) / static_cast<double>(srcSr);
    int outCount = std::max(1, static_cast<int>(std::llround(count * ratio)));
    std::vector<float> out(outCount);
    for (int i = 0; i < outCount; ++i) {
        double srcIdx = static_cast<double>(i) / ratio;
        int i0 = std::min(count - 1, static_cast<int>(srcIdx));
        int i1 = std::min(count - 1, i0 + 1);
        float frac = static_cast<float>(srcIdx - i0);
        out[i] = in[i0] * (1.0f - frac) + in[i1] * frac;
    }
    return out;
}

void SoundboardMixer::synthesizeBuiltins() {
    const float sr = static_cast<float>(sampleRate_);

    // 0. AIRHORN (classic meme MLG multi-saw brass horn, 0.95s)
    {
        int n = static_cast<int>(sr * 0.95f);
        auto& buf = sfxBank_[static_cast<int>(BuiltinSfxId::AIRHORN)];
        buf.resize(n);
        float ph1 = 0, ph2 = 0, ph3 = 0;
        for (int i = 0; i < n; ++i) {
            float t = i / sr;
            float env = std::min(1.0f, t / 0.015f) * (t > 0.78f ? std::max(0.0f, (0.95f - t) / 0.17f) : 1.0f);
            float bend = (t < 0.08f) ? (0.92f + 0.08f * (t / 0.08f)) : 1.0f;
            float f = 466.16f * bend; // Bb4
            ph1 += kTwoPi * f / sr;
            ph2 += kTwoPi * (f * 1.006f) / sr;
            ph3 += kTwoPi * (f * 1.498f) / sr;
            float s = std::tanh((std::sin(ph1) + 0.7f * std::sin(2 * ph1) + 0.5f * std::sin(3 * ph1) +
                                 0.65f * std::sin(ph2) + 0.45f * std::sin(ph3)) * 1.4f);
            buf[i] = s * env * 0.72f;
        }
    }

    // 1. SIREN (alert sweep 650Hz <-> 1350Hz, 1.2s)
    {
        int n = static_cast<int>(sr * 1.20f);
        auto& buf = sfxBank_[static_cast<int>(BuiltinSfxId::SIREN)];
        buf.resize(n);
        float ph = 0.0f;
        for (int i = 0; i < n; ++i) {
            float t = i / sr;
            float freq = 980.0f + 360.0f * std::sin(kTwoPi * 2.5f * t);
            ph += kTwoPi * freq / sr;
            float env = std::min(1.0f, t / 0.03f) * std::min(1.0f, (1.20f - t) / 0.08f);
            buf[i] = std::tanh(std::sin(ph) * 1.6f) * env * 0.65f;
        }
    }

    // 2. CENSOR_BEEP (classic TV 1000Hz bleep, 0.55s)
    {
        int n = static_cast<int>(sr * 0.55f);
        auto& buf = sfxBank_[static_cast<int>(BuiltinSfxId::CENSOR_BEEP)];
        buf.resize(n);
        for (int i = 0; i < n; ++i) {
            float t = i / sr;
            float env = std::min(1.0f, t / 0.008f) * std::min(1.0f, (0.55f - t) / 0.015f);
            buf[i] = std::sin(kTwoPi * 1000.0f * t) * env * 0.78f;
        }
    }

    // 3. DING_DONG (two-tone bell chime E5 -> C5, 0.9s)
    {
        int n = static_cast<int>(sr * 0.90f);
        auto& buf = sfxBank_[static_cast<int>(BuiltinSfxId::DING_DONG)];
        buf.resize(n);
        for (int i = 0; i < n; ++i) {
            float t = i / sr;
            float s1 = (t < 0.5f) ? std::exp(-t * 6.5f) * (std::sin(kTwoPi * 659.25f * t) + 0.35f * std::sin(kTwoPi * 1318.5f * t)) : 0.0f;
            float t2 = t - 0.28f;
            float s2 = (t2 >= 0.0f) ? std::exp(-t2 * 5.2f) * (std::sin(kTwoPi * 523.25f * t2) + 0.35f * std::sin(kTwoPi * 1046.5f * t2)) : 0.0f;
            buf[i] = (s1 + s2) * 0.58f;
        }
    }

    // 4. FANFARE (victory arpeggio C5-E5-G5-C6, 0.95s)
    {
        int n = static_cast<int>(sr * 0.95f);
        auto& buf = sfxBank_[static_cast<int>(BuiltinSfxId::FANFARE)];
        buf.resize(n);
        static constexpr float notes[4] = {523.25f, 659.25f, 783.99f, 1046.50f};
        static constexpr float starts[4] = {0.0f, 0.14f, 0.28f, 0.42f};
        for (int i = 0; i < n; ++i) {
            float t = i / sr;
            float sum = 0.0f;
            for (int k = 0; k < 4; ++k) {
                float dt = t - starts[k];
                if (dt >= 0.0f) {
                    float dur = (k == 3) ? 0.50f : 0.18f;
                    if (dt < dur) {
                        float env = std::min(1.0f, dt / 0.01f) * std::exp(-dt * (k == 3 ? 3.5f : 8.0f));
                        sum += env * (std::sin(kTwoPi * notes[k] * dt) + 0.4f * std::sin(kTwoPi * 2.0f * notes[k] * dt));
                    }
                }
            }
            buf[i] = std::tanh(sum * 0.8f) * 0.65f;
        }
    }

    // 5. ELECTRIC_ZAP (sci-fi zap / taser crackle, 0.55s)
    {
        int n = static_cast<int>(sr * 0.55f);
        auto& buf = sfxBank_[static_cast<int>(BuiltinSfxId::ELECTRIC_ZAP)];
        buf.resize(n);
        uint32_t rng = 0x13579BDFu;
        float ph = 0.0f;
        for (int i = 0; i < n; ++i) {
            float t = i / sr;
            float f = 1400.0f * std::exp(-t * 5.2f) + 90.0f;
            ph += kTwoPi * f / sr;
            rng ^= rng << 13; rng ^= rng >> 17; rng ^= rng << 5;
            float nz = static_cast<float>(static_cast<int32_t>(rng)) * 4.6566e-10f;
            float env = std::exp(-t * 4.0f);
            buf[i] = std::tanh((std::sin(ph) * 0.9f + nz * 0.65f) * 2.2f) * env * 0.72f;
        }
    }

    // 6. SLIDE_WHISTLE (comedy falling whistle, 0.75s)
    {
        int n = static_cast<int>(sr * 0.75f);
        auto& buf = sfxBank_[static_cast<int>(BuiltinSfxId::SLIDE_WHISTLE)];
        buf.resize(n);
        float ph = 0.0f;
        for (int i = 0; i < n; ++i) {
            float t = i / sr;
            float f = 1550.0f * std::pow(0.22f, t / 0.75f);
            ph += kTwoPi * f / sr;
            float env = std::min(1.0f, t / 0.02f) * std::min(1.0f, (0.75f - t) / 0.05f);
            buf[i] = std::sin(ph) * env * 0.68f;
        }
    }

    // 7. BURST_FIRE (3-round punchy tactical burst, 0.65s)
    {
        int n = static_cast<int>(sr * 0.65f);
        auto& buf = sfxBank_[static_cast<int>(BuiltinSfxId::BURST_FIRE)];
        buf.resize(n);
        uint32_t rng = 0xCAFEBABEu;
        static constexpr float shots[3] = {0.0f, 0.14f, 0.28f};
        for (int i = 0; i < n; ++i) {
            float t = i / sr;
            rng ^= rng << 13; rng ^= rng >> 17; rng ^= rng << 5;
            float nz = static_cast<float>(static_cast<int32_t>(rng)) * 4.6566e-10f;
            float s = 0.0f;
            for (float st : shots) {
                float dt = t - st;
                if (dt >= 0.0f && dt < 0.18f) {
                    float snap = std::exp(-dt * 42.0f) * nz;
                    float thump = std::exp(-dt * 28.0f) * std::sin(kTwoPi * (140.0f * std::exp(-dt * 12.0f)) * dt);
                    s += snap * 1.1f + thump * 0.9f;
                }
            }
            buf[i] = std::tanh(s * 1.8f) * 0.75f;
        }
    }
}

void SoundboardMixer::triggerSfx(int sfxId, float gain) {
    if (sfxId < 0 || sfxId >= static_cast<int>(BuiltinSfxId::COUNT)) return;
    std::lock_guard<std::mutex> lock(mutex_);
    if (sfxBank_[sfxId].empty()) return;

    // Pick free slot or steal oldest voice
    int slot = 0;
    size_t maxPos = 0;
    for (int i = 0; i < kMaxPolyphony; ++i) {
        if (!voices_[i].active) {
            slot = i;
            break;
        }
        if (voices_[i].pos >= maxPos) {
            maxPos = voices_[i].pos;
            slot = i;
        }
    }
    voices_[slot] = ActiveVoice{sfxId, 0, std::max(0.0f, std::min(2.0f, gain)), true};
}

void SoundboardMixer::stopAllSfx() {
    std::lock_guard<std::mutex> lock(mutex_);
    for (auto& v : voices_) v.active = false;
}

bool SoundboardMixer::loadCustomSfx(int slotId, const float* samples, int count, int srcSampleRate) {
    if (slotId < static_cast<int>(BuiltinSfxId::CUSTOM_SLOT_0) ||
        slotId >= static_cast<int>(BuiltinSfxId::COUNT)) {
        return false;
    }
    if (!samples || count <= 0 || srcSampleRate < 8000) return false;
    auto resampled = resampleLinear(samples, count, srcSampleRate, sampleRate_);
    std::lock_guard<std::mutex> lock(mutex_);
    sfxBank_[slotId] = std::move(resampled);
    return true;
}

bool SoundboardMixer::loadBgmTrack(const float* samples, int count, int srcSampleRate) {
    if (!samples || count <= 0 || srcSampleRate < 8000) return false;
    auto resampled = resampleLinear(samples, count, srcSampleRate, sampleRate_);
    std::lock_guard<std::mutex> lock(mutex_);
    bgmPcm_ = std::move(resampled);
    bgmPos_ = 0;
    return true;
}

void SoundboardMixer::setBgmPlaying(bool playing, bool restart) {
    std::lock_guard<std::mutex> lock(mutex_);
    bgmPlayingOverride_ = playing;
    if (restart) bgmPos_ = 0;
}

int SoundboardMixer::activeSfxCount() const {
    std::lock_guard<std::mutex> lock(mutex_);
    int c = 0;
    for (const auto& v : voices_) {
        if (v.active) ++c;
    }
    return c;
}

void SoundboardMixer::mixInto(float* mono, int numSamples, const VoiceConfig& cfg) {
    if (!mono || numSamples <= 0) return;

    std::unique_lock<std::mutex> lock(mutex_, std::try_to_lock);
    if (!lock.owns_lock()) return; // Never block real-time audio thread

    bool hasSfx = false;
    for (const auto& v : voices_) {
        if (v.active) { hasSfx = true; break; }
    }
    bool playBgm = (cfg.bgmPlaying || bgmPlayingOverride_) && !bgmPcm_.empty() && cfg.bgmVolume > 0.001f;
    if (!hasSfx && !playBgm) {
        duckGain_ = 1.0f;
        return;
    }

    const float vAtk = 1.0f - std::exp(-1.0f / (0.012f * sampleRate_));
    const float vRel = 1.0f - std::exp(-1.0f / (0.260f * sampleRate_));
    const float dAtk = 1.0f - std::exp(-1.0f / (0.015f * sampleRate_));
    const float dRel = 1.0f - std::exp(-1.0f / (0.280f * sampleRate_));

    for (int i = 0; i < numSamples; ++i) {
        float voice = mono[i];
        float mix = voice;

        // 1. Voice-controlled Sidechain Ducking for BGM
        if (playBgm) {
            float av = std::fabs(voice);
            voiceEnv_ += (av > voiceEnv_ ? vAtk : vRel) * (av - voiceEnv_);
            float targetDuck = 1.0f;
            if (cfg.bgmDuckingEnabled && voiceEnv_ > 0.025f) {
                float speechStrength = std::min(1.0f, (voiceEnv_ - 0.025f) / 0.12f);
                targetDuck = 1.0f - cfg.bgmDuckingDepth * speechStrength;
            }
            duckGain_ += (targetDuck < duckGain_ ? dAtk : dRel) * (targetDuck - duckGain_);

            float bgmSample = bgmPcm_[bgmPos_++];
            if (bgmPos_ >= bgmPcm_.size()) {
                if (cfg.bgmLoop) {
                    bgmPos_ = 0;
                } else {
                    bgmPos_ = 0;
                    bgmPlayingOverride_ = false;
                    playBgm = false;
                }
            }
            mix += bgmSample * cfg.bgmVolume * duckGain_;
        }

        // 2. Polyphonic Soundboard SFX injection
        if (hasSfx) {
            float sfxSum = 0.0f;
            for (auto& v : voices_) {
                if (!v.active) continue;
                const auto& clip = sfxBank_[v.sfxId];
                if (v.pos < clip.size()) {
                    sfxSum += clip[v.pos++] * v.gain;
                } else {
                    v.active = false;
                }
            }
            mix += sfxSum * cfg.sfxVolume;
        }

        // Soft clip final sum so SFX + Voice + BGM never harshly wraps PCM16
        if (std::fabs(mix) > 0.92f) {
            mix = std::tanh(mix);
        }
        mono[i] = std::max(-0.98f, std::min(0.98f, mix));
    }
}

} // namespace belial
