#include "belial/spectral_denoiser.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace belial {

namespace {
constexpr float kEps = 1e-10f;

float hzToBark(float hz) {
    return 13.0f * std::atan(0.00076f * hz) + 3.5f * std::atan((hz / 7500.0f) * (hz / 7500.0f));
}
} // namespace

SpectralDenoiser::SpectralDenoiser(int sampleRate)
    : sampleRate_(sampleRate > 0 ? sampleRate : 48000),
      fft_(kFftSize),
      inRing_(kFftSize, 0.0f),
      outAccum_(kFftSize, 0.0f),
      outReady_(kFftSize * 4, 0.0f),
      frameBuf_(kFftSize, 0.0f),
      spec_(kFftSize),
      noisePsd_(kBins, 1e-5f),
      minPsd_(kBins, 1e-5f),
      prevGain_(kBins, 1.0f),
      prevPostSnr_(kBins, 1.0f) {
    initBands();
    reset();
}

void SpectralDenoiser::setSampleRate(int sampleRate) {
    if (sampleRate > 0 && sampleRate != sampleRate_) {
        sampleRate_ = sampleRate;
        initBands();
        reset();
    }
}

void SpectralDenoiser::initBands() {
    float maxBark = hzToBark(static_cast<float>(sampleRate_) * 0.5f);
    bandEdges_[0] = 1;
    for (int b = 1; b <= kBands; ++b) {
        float targetBark = maxBark * static_cast<float>(b) / static_cast<float>(kBands);
        int bin = bandEdges_[b - 1] + 1;
        for (int k = bandEdges_[b - 1] + 1; k < kBins; ++k) {
            float hz = static_cast<float>(k) * static_cast<float>(sampleRate_) / static_cast<float>(kFftSize);
            if (hzToBark(hz) >= targetBark) {
                bin = k;
                break;
            }
            bin = k;
        }
        bandEdges_[b] = std::min(kBins, std::max(bandEdges_[b - 1] + 1, bin));
    }
    bandEdges_[kBands] = kBins;
}

void SpectralDenoiser::reset() {
    std::fill(inRing_.begin(), inRing_.end(), 0.0f);
    std::fill(outAccum_.begin(), outAccum_.end(), 0.0f);
    std::fill(outReady_.begin(), outReady_.end(), 0.0f);
    std::fill(noisePsd_.begin(), noisePsd_.end(), 1e-5f);
    std::fill(minPsd_.begin(), minPsd_.end(), 1e-5f);
    std::fill(prevGain_.begin(), prevGain_.end(), 1.0f);
    std::fill(prevPostSnr_.begin(), prevPostSnr_.end(), 1.0f);
    std::fill(bandGainSmooth_, bandGainSmooth_ + kBands, 1.0f);
    std::fill(spectrumBins_, spectrumBins_ + kSpectrumBins, 0.0f);
    inCount_ = 0;
    outReadPos_ = 0;
    outAvail_ = 0;
    minTrackCounter_ = 0;
    speechProb_ = 0.0f;
    vadGainSmooth_ = 1.0f;
    vadHoldFrames_ = 0;
    vadActive_ = false;
    initializedNoise_ = false;
}

void SpectralDenoiser::process(float* mono, int numSamples,
                               bool denoiseEnabled, float strength,
                               bool vadGateEnabled, float vadThresholdDb) {
    if (!mono || numSamples <= 0) return;

    // Fast path: if both denoise and VAD gate are disabled, still update spectrum lightly on pass-through
    if (!denoiseEnabled && !vadGateEnabled) {
        float sumSq = 0.0f;
        for (int i = 0; i < numSamples; ++i) sumSq += mono[i] * mono[i];
        float rms = std::sqrt(sumSq / static_cast<float>(numSamples) + kEps);
        vadActive_ = (20.0f * std::log10(rms + kEps)) > vadThresholdDb;
        speechProb_ = vadActive_ ? 1.0f : 0.0f;
        return;
    }

    for (int i = 0; i < numSamples; ++i) {
        // Shift into analysis window
        inRing_[kFftSize - kHopSize + inCount_] = mono[i];
        ++inCount_;

        if (inCount_ >= kHopSize) {
            processFrame(denoiseEnabled, strength, vadGateEnabled, vadThresholdDb);
            // Slide analysis buffer left by kHopSize
            std::memmove(inRing_.data(), inRing_.data() + kHopSize,
                         static_cast<size_t>(kFftSize - kHopSize) * sizeof(float));
            inCount_ = 0;
        }

        if (outAvail_ > 0) {
            mono[i] = outReady_[outReadPos_];
            outReadPos_ = (outReadPos_ + 1) % static_cast<int>(outReady_.size());
            --outAvail_;
        } else {
            // Initial latency fill (256 samples ~= 5.3ms @ 48kHz)
            mono[i] = 0.0f;
        }
    }
}

void SpectralDenoiser::processFrame(bool denoiseEnabled, float strength,
                                    bool vadGateEnabled, float vadThresholdDb) {
    const auto& win = fft_.sqrtHannWindow();
    float frameEnergy = 0.0f;
    for (int i = 0; i < kFftSize; ++i) {
        frameBuf_[i] = inRing_[i] * win[i];
        frameEnergy += inRing_[i] * inRing_[i];
    }
    float rmsDb = 10.0f * std::log10(frameEnergy / static_cast<float>(kFftSize) + kEps);

    fft_.forward(frameBuf_.data(), spec_.data());

    // 1. Compute power spectrum & spectral flatness / voice-band energy for VAD
    float voiceBandPower = 0.0f;
    float totalPower = 0.0f;
    int lowBin = std::max(1, static_cast<int>(180.0f * kFftSize / sampleRate_));
    int highBin = std::min(kBins - 1, static_cast<int>(4200.0f * kFftSize / sampleRate_));

    float magSq[kBins];
    for (int k = 0; k < kBins; ++k) {
        float re = spec_[k].real();
        float im = spec_[k].imag();
        float p = re * re + im * im;
        magSq[k] = p;
        totalPower += p;
        if (k >= lowBin && k <= highBin) voiceBandPower += p;
    }

    // Bootstrap noise floor using Bark-band average PSD (avoids single-bin exponential variance on noise!)
    if (!initializedNoise_) {
        for (int b = 0; b < kBands; ++b) {
            float bSum = 0.0f;
            int cnt = std::max(1, bandEdges_[b + 1] - bandEdges_[b]);
            for (int k = bandEdges_[b]; k < bandEdges_[b + 1]; ++k) bSum += magSq[k];
            float bAvg = std::min(bSum / static_cast<float>(cnt), 0.02f * static_cast<float>(kFftSize));
            for (int k = bandEdges_[b]; k < bandEdges_[b + 1]; ++k) {
                noisePsd_[k] = std::max(bAvg, 1e-6f);
                minPsd_[k] = noisePsd_[k];
            }
        }
        noisePsd_[0] = std::max(magSq[0], 1e-6f);
        minPsd_[0] = noisePsd_[0];
        initializedNoise_ = true;
    }

    // 2. Band-wise SNR + Spectral Flatness (distinguishes harmonic speech from broadband fan/white noise)
    float meanLogSnr = 0.0f;
    float sumLogPow = 0.0f;
    float sumLinPow = 0.0f;
    int activeVoiceBands = 0;
    for (int b = 0; b < kBands; ++b) {
        float bSig = 0.0f, bNoise = 0.0f;
        int cnt = std::max(1, bandEdges_[b + 1] - bandEdges_[b]);
        for (int k = bandEdges_[b]; k < bandEdges_[b + 1]; ++k) {
            bSig += magSq[k];
            bNoise += noisePsd_[k];
        }
        float bAvgSig = bSig / static_cast<float>(cnt);
        sumLogPow += std::log(bAvgSig + 1e-10f);
        sumLinPow += bAvgSig;
        float bandSnr = bSig / (bNoise + kEps);
        if (b >= 1 && b <= 16) {
            meanLogSnr += std::log(std::max(0.5f, bandSnr));
            if (bandSnr > 3.0f) ++activeVoiceBands;
        }
    }
    meanLogSnr /= 16.0f;
    float geoMean = std::exp(sumLogPow / static_cast<float>(kBands));
    float arithMean = (sumLinPow / static_cast<float>(kBands)) + 1e-10f;
    float spectralFlatness = std::max(0.0f, std::min(1.0f, geoMean / arithMean)); // ~0.7-1.0 for noise, <0.25 for speech

    float voiceRatio = voiceBandPower / (totalPower + kEps);
    float rawSpeechScore = 0.55f * std::tanh((meanLogSnr - 0.85f) * 1.3f) +
                           0.35f * (0.45f - spectralFlatness) * 2.2f +
                           0.25f * ((rmsDb - vadThresholdDb) / 14.0f) +
                           0.20f * (voiceRatio - 0.40f) +
                           (activeVoiceBands >= 3 ? 0.25f : -0.25f);
    float instantProb = 1.0f / (1.0f + std::exp(-3.4f * rawSpeechScore));
    speechProb_ = 0.72f * speechProb_ + 0.28f * instantProb;

    bool aboveThresh = (rmsDb > vadThresholdDb) &&
                       ((speechProb_ > 0.45f && spectralFlatness < 0.62f) || rmsDb > vadThresholdDb + 18.0f);
    if (aboveThresh) {
        vadActive_ = true;
        // Hold open ~140ms so word tails & quiet consonants are never chopped
        vadHoldFrames_ = std::max(6, static_cast<int>(0.14f * sampleRate_ / kHopSize));
    } else if (vadHoldFrames_ > 0) {
        --vadHoldFrames_;
        vadActive_ = true;
    } else {
        vadActive_ = false;
    }

    // 3. Minimum-statistics + speech-probability gated noise PSD tracking
    ++minTrackCounter_;
    bool resetMin = (minTrackCounter_ >= 40);
    if (resetMin) minTrackCounter_ = 0;

    bool likelyNoise = (speechProb_ < 0.42f) || (spectralFlatness > 0.58f);
    for (int b = 0; b < kBands; ++b) {
        float bSum = 0.0f;
        int cnt = std::max(1, bandEdges_[b + 1] - bandEdges_[b]);
        for (int k = bandEdges_[b]; k < bandEdges_[b + 1]; ++k) bSum += magSq[k];
        float bAvg = bSum / static_cast<float>(cnt);
        for (int k = bandEdges_[b]; k < bandEdges_[b + 1]; ++k) {
            float p = 0.55f * magSq[k] + 0.45f * bAvg;
            if (resetMin) minPsd_[k] = p;
            else minPsd_[k] = std::min(minPsd_[k], p);
            float alphaNoise = likelyNoise ? 0.86f : 0.992f;
            float targetNoise = likelyNoise ? p : std::min(noisePsd_[k], minPsd_[k] * 1.5f);
            noisePsd_[k] = std::max(1e-7f, alphaNoise * noisePsd_[k] + (1.0f - alphaNoise) * targetNoise);
        }
    }

    // 4. Decision-directed Ephraim-Malah Wiener/LSA gain + Bark band smoothing
    if (denoiseEnabled && strength > 0.001f) {
        float minGain = std::pow(10.0f, (-4.0f - 24.0f * strength) / 20.0f);
        float overSub = 1.0f + 1.4f * strength;

        for (int b = 0; b < kBands; ++b) {
            float bSig = 0.0f, bNoise = 0.0f;
            for (int k = bandEdges_[b]; k < bandEdges_[b + 1]; ++k) {
                bSig += magSq[k];
                bNoise += noisePsd_[k];
            }
            float post = bSig / (bNoise * overSub + kEps);
            float rawBandGain = std::max(0.0f, post - 1.0f) / (post + kEps);
            // Recurrent smoothing mimics GRU temporal persistence (eliminates musical noise!)
            float smoothCoef = (rawBandGain > bandGainSmooth_[b]) ? 0.35f : 0.72f;
            bandGainSmooth_[b] = smoothCoef * bandGainSmooth_[b] + (1.0f - smoothCoef) * rawBandGain;
        }

        for (int k = 0; k < kBins; ++k) {
            float postSnr = magSq[k] / (noisePsd_[k] * overSub + kEps);
            float priorSnr = 0.94f * (prevGain_[k] * prevGain_[k] * prevPostSnr_[k]) +
                             0.06f * std::max(0.0f, postSnr - 1.0f);
            float wienerGain = priorSnr / (1.0f + priorSnr);

            // Blend per-bin Wiener with Bark band recurrent gain for clean natural timbre
            int band = 0;
            while (band + 1 < kBands && k >= bandEdges_[band + 1]) ++band;
            float g = 0.55f * wienerGain + 0.45f * bandGainSmooth_[band];
            g = std::max(minGain, std::min(1.0f, g));
            g = 1.0f - strength * (1.0f - g);

            prevGain_[k] = g;
            prevPostSnr_[k] = postSnr;

            spec_[k] *= g;
            if (k > 0 && k < kFftSize / 2) {
                spec_[kFftSize - k] = std::conj(spec_[k]);
            }
        }
    }

    // 5. Anti-artifact smooth VAD gate
    float targetVadGain = 1.0f;
    if (vadGateEnabled) {
        targetVadGain = vadActive_ ? 1.0f : 0.035f; // -29 dB clean silence floor (never harsh hard-click)
    }
    float gateAlpha = (targetVadGain > vadGainSmooth_) ? 0.45f : 0.82f;
    vadGainSmooth_ = gateAlpha * vadGainSmooth_ + (1.0f - gateAlpha) * targetVadGain;

    // 6. Export 32-band log spectrum for real-time UI visualizer
    for (int i = 0; i < kSpectrumBins; ++i) {
        float f0 = 60.0f * std::pow(130.0f, static_cast<float>(i) / static_cast<float>(kSpectrumBins));
        float f1 = 60.0f * std::pow(130.0f, static_cast<float>(i + 1) / static_cast<float>(kSpectrumBins));
        int k0 = std::max(1, std::min(kBins - 1, static_cast<int>(f0 * kFftSize / sampleRate_)));
        int k1 = std::max(k0 + 1, std::min(kBins, static_cast<int>(f1 * kFftSize / sampleRate_)));
        float sum = 0.0f;
        for (int k = k0; k < k1; ++k) {
            sum += std::abs(spec_[k]) * vadGainSmooth_;
        }
        float avgMag = sum / static_cast<float>(k1 - k0) / (static_cast<float>(kFftSize) * 0.25f);
        float db = 20.0f * std::log10(avgMag + 1e-5f);
        float norm = std::max(0.0f, std::min(1.0f, (db + 68.0f) / 62.0f));
        spectrumBins_[i] = 0.55f * spectrumBins_[i] + 0.45f * norm;
    }

    // 7. Inverse FFT + Sqrt-Hann COLA overlap-add
    fft_.inverse(spec_.data(), frameBuf_.data());
    for (int i = 0; i < kFftSize; ++i) {
        outAccum_[i] += frameBuf_[i] * win[i] * vadGainSmooth_;
    }

    int readySize = static_cast<int>(outReady_.size());
    for (int i = 0; i < kHopSize; ++i) {
        int writePos = (outReadPos_ + outAvail_) % readySize;
        outReady_[writePos] = outAccum_[i];
        if (outAvail_ < readySize) {
            ++outAvail_;
        } else {
            outReadPos_ = (outReadPos_ + 1) % readySize;
        }
    }

    // Shift overlap accumulator left by kHopSize
    std::memmove(outAccum_.data(), outAccum_.data() + kHopSize,
                 static_cast<size_t>(kFftSize - kHopSize) * sizeof(float));
    std::fill(outAccum_.begin() + (kFftSize - kHopSize), outAccum_.end(), 0.0f);
}

void SpectralDenoiser::copySpectrum(float outBins[kSpectrumBins]) const {
    std::memcpy(outBins, spectrumBins_, sizeof(spectrumBins_));
}

} // namespace belial
