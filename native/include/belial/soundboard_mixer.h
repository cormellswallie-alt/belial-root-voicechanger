#pragma once

#include "belial/types.h"

#include <mutex>
#include <vector>

namespace belial {

// Real-time Microphone Soundboard Injector + BGM Backing Track Player with Voice Sidechain Ducking.
// Includes 8 built-in synthesized meme/entertainment SFX (zero external assets required) + 4 custom slots.
class SoundboardMixer {
public:
    explicit SoundboardMixer(int sampleRate = 48000);

    void setSampleRate(int sampleRate);
    void reset();

    // Trigger a built-in or custom SFX (polyphonic up to 4 concurrent voices)
    void triggerSfx(int sfxId, float gain = 1.0f);
    void stopAllSfx();

    // Load custom mono float PCM into slot 8..11 (resamples automatically to current sample rate)
    bool loadCustomSfx(int slotId, const float* samples, int count, int srcSampleRate);

    // Load BGM backing track mono float PCM (resamples automatically)
    bool loadBgmTrack(const float* samples, int count, int srcSampleRate);
    void setBgmPlaying(bool playing, bool restart = false);

    // Mix active SFX + ducked BGM directly into processed voice buffer in-place.
    void mixInto(float* mono, int numSamples, const VoiceConfig& cfg);

    int activeSfxCount() const;
    float currentDuckGain() const { return duckGain_; }

private:
    struct ActiveVoice {
        int sfxId = -1;
        size_t pos = 0;
        float gain = 1.0f;
        bool active = false;
    };

    void synthesizeBuiltins();
    static std::vector<float> resampleLinear(const float* in, int count, int srcSr, int dstSr);

    int sampleRate_ = 48000;
    mutable std::mutex mutex_;

    std::vector<float> sfxBank_[static_cast<int>(BuiltinSfxId::COUNT)];
    static constexpr int kMaxPolyphony = 4;
    ActiveVoice voices_[kMaxPolyphony];

    std::vector<float> bgmPcm_;
    size_t bgmPos_ = 0;
    bool bgmPlayingOverride_ = false;

    float voiceEnv_ = 0.0f;
    float duckGain_ = 1.0f;
};

} // namespace belial
