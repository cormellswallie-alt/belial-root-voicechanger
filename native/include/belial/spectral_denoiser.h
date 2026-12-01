#pragma once

#include "belial/fft.h"
#include "belial/types.h"

#include <complex>
#include <vector>

namespace belial {

// RNNoise-inspired Bark/ERB-band spectral neural-gated denoiser + anti-artifact VAD gate.
// Uses minimum-statistics noise tracking, decision-directed a-priori SNR (Ephraim-Malah),
// and a lightweight recurrent band-gain smoother to suppress fan/keyboard/hiss without killing consonants.
class SpectralDenoiser {
public:
    explicit SpectralDenoiser(int sampleRate = 48000);

    void setSampleRate(int sampleRate);
    void reset();

    // Process mono float block in-place.
    void process(float* mono, int numSamples,
                 bool denoiseEnabled, float strength,
                 bool vadGateEnabled, float vadThresholdDb);

    bool isSpeechActive() const { return vadActive_; }
    float speechProbability() const { return speechProb_; }

    // 32-band normalized log spectrum (0..1) captured from the latest STFT frame for UI display.
    void copySpectrum(float outBins[kSpectrumBins]) const;

private:
    static constexpr int kFftSize = 512;
    static constexpr int kHopSize = 256;
    static constexpr int kBins = kFftSize / 2 + 1;
    static constexpr int kBands = 24;

    void initBands();
    void processFrame(bool denoiseEnabled, float strength, bool vadGateEnabled, float vadThresholdDb);

    int sampleRate_ = 48000;
    RealFft fft_;

    std::vector<float> inRing_;
    std::vector<float> outAccum_;
    std::vector<float> outReady_;
    int inCount_ = 0;
    int outReadPos_ = 0;
    int outAvail_ = 0;

    std::vector<float> frameBuf_;
    std::vector<std::complex<float>> spec_;
    std::vector<float> noisePsd_;
    std::vector<float> minPsd_;
    std::vector<float> prevGain_;
    std::vector<float> prevPostSnr_;
    int minTrackCounter_ = 0;

    int bandEdges_[kBands + 1] = {0};
    float bandGainSmooth_[kBands] = {0};
    float spectrumBins_[kSpectrumBins] = {0};

    float speechProb_ = 0.0f;
    float vadGainSmooth_ = 1.0f;
    int vadHoldFrames_ = 0;
    bool vadActive_ = false;
    bool initializedNoise_ = false;
};

} // namespace belial
