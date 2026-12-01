#pragma once

#include "belial/fft.h"
#include "belial/types.h"

#include <complex>
#include <vector>

namespace belial {

// Professional STFT Phase Vocoder with Cepstral Formant Envelope Decoupling & Real-Time YIN AutoTune.
// Decouples fundamental pitch (F0) from vocal-tract formant envelope so male<->female voice conversion
// sounds natural rather than "chipmunk" or "slow-motion monster".
class FormantVocoder {
public:
    explicit FormantVocoder(int sampleRate = 48000);

    void setSampleRate(int sampleRate);
    void reset();

    // Process mono float block in-place.
    void process(float* mono, int numSamples,
                 float pitchSemitones,
                 float formantSemitones,
                 bool autoTuneEnabled,
                 AutoTuneScale scale,
                 float autoTuneStrength,
                 float dryWetMix);

    float detectedPitchHz() const { return detectedF0Hz_; }

    // Standalone lightweight YIN F0 estimator reusable by AI ONNX engines (DDSP-SVC / RVC).
    static float estimatePitchYin(const float* frame, int length, int sampleRate,
                                  float minHz = 65.0f, float maxHz = 650.0f);

private:
    static constexpr int kFftSize = 1024;
    static constexpr int kHopSize = 256; // 75% overlap -> 5.3ms hop @ 48kHz
    static constexpr int kBins = kFftSize / 2 + 1;

    void processFrame(float pitchRatio, float formantRatio,
                      bool autoTuneEnabled, AutoTuneScale scale, float autoTuneStrength);
    static float quantizePitchRatio(float f0Hz, AutoTuneScale scale, float strength);
    static float wrapPhase(float ph);

    int sampleRate_ = 48000;
    RealFft fft_;

    std::vector<float> inRing_;
    std::vector<float> outAccum_;
    std::vector<float> outReady_;
    std::vector<float> dryDelay_;
    int inCount_ = 0;
    int outReadPos_ = 0;
    int outAvail_ = 0;

    std::vector<float> frameBuf_;
    std::vector<std::complex<float>> spec_;
    std::vector<std::complex<float>> cepSpec_;
    std::vector<float> mag_;
    std::vector<float> phase_;
    std::vector<float> lastPhase_;
    std::vector<float> sumPhase_;
    std::vector<float> env_;
    std::vector<float> exc_;
    std::vector<float> synMag_;
    std::vector<float> synFreq_;

    float detectedF0Hz_ = 0.0f;
    float smoothAutoTuneRatio_ = 1.0f;
};

} // namespace belial
