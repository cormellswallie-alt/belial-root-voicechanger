#include "belial/formant_vocoder.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace belial {

namespace {
constexpr float kPi = 3.14159265358979323846f;
constexpr float kTwoPi = 6.28318530717958647692f;
constexpr float kEps = 1e-8f;

// Semitone offsets allowed in each musical scale (mod 12, relative to C)
bool isNoteInScale(int noteMod12, AutoTuneScale scale) {
    static constexpr uint16_t kChromatic = 0x0FFF; // all 12 notes
    static constexpr uint16_t kCMajor    = (1 << 0) | (1 << 2) | (1 << 4) | (1 << 5) | (1 << 7) | (1 << 9) | (1 << 11);
    static constexpr uint16_t kAMinor    = kCMajor; // natural A minor shares pitch classes with C major
    static constexpr uint16_t kPentaMaj  = (1 << 0) | (1 << 2) | (1 << 4) | (1 << 7) | (1 << 9);
    uint16_t mask = kChromatic;
    switch (scale) {
        case AutoTuneScale::C_MAJOR: mask = kCMajor; break;
        case AutoTuneScale::A_MINOR: mask = kAMinor; break;
        case AutoTuneScale::PENTATONIC_MAJOR: mask = kPentaMaj; break;
        case AutoTuneScale::CHROMATIC:
        default: mask = kChromatic; break;
    }
    int m = ((noteMod12 % 12) + 12) % 12;
    return (mask & (1u << m)) != 0;
}
} // namespace

FormantVocoder::FormantVocoder(int sampleRate)
    : sampleRate_(sampleRate > 0 ? sampleRate : 48000),
      fft_(kFftSize),
      inRing_(kFftSize, 0.0f),
      outAccum_(kFftSize, 0.0f),
      outReady_(kFftSize * 4, 0.0f),
      dryDelay_(kFftSize * 4, 0.0f),
      frameBuf_(kFftSize, 0.0f),
      spec_(kFftSize),
      cepSpec_(kFftSize),
      mag_(kBins, 0.0f),
      phase_(kBins, 0.0f),
      lastPhase_(kBins, 0.0f),
      sumPhase_(kBins, 0.0f),
      env_(kBins, 1.0f),
      exc_(kBins, 0.0f),
      synMag_(kBins, 0.0f),
      synFreq_(kBins, 0.0f) {
    reset();
}

void FormantVocoder::setSampleRate(int sampleRate) {
    if (sampleRate > 0 && sampleRate != sampleRate_) {
        sampleRate_ = sampleRate;
        reset();
    }
}

void FormantVocoder::reset() {
    std::fill(inRing_.begin(), inRing_.end(), 0.0f);
    std::fill(outAccum_.begin(), outAccum_.end(), 0.0f);
    std::fill(outReady_.begin(), outReady_.end(), 0.0f);
    std::fill(dryDelay_.begin(), dryDelay_.end(), 0.0f);
    std::fill(lastPhase_.begin(), lastPhase_.end(), 0.0f);
    std::fill(sumPhase_.begin(), sumPhase_.end(), 0.0f);
    inCount_ = 0;
    outReadPos_ = 0;
    outAvail_ = 0;
    detectedF0Hz_ = 0.0f;
    smoothAutoTuneRatio_ = 1.0f;
}

float FormantVocoder::wrapPhase(float ph) {
    ph = std::fmod(ph + kPi, kTwoPi);
    if (ph < 0.0f) ph += kTwoPi;
    return ph - kPi;
}

float FormantVocoder::estimatePitchYin(const float* frame, int length, int sampleRate,
                                       float minHz, float maxHz) {
    if (!frame || length < 128 || sampleRate < 8000) return 0.0f;

    // Check RMS first to avoid estimating pitch on silence
    float energy = 0.0f;
    for (int i = 0; i < length; ++i) energy += frame[i] * frame[i];
    if (energy / static_cast<float>(length) < 1e-5f) return 0.0f;

    int minLag = std::max(2, static_cast<int>(sampleRate / maxHz));
    int maxLag = std::min(length / 2 - 2, static_cast<int>(sampleRate / minHz));
    if (maxLag <= minLag) return 0.0f;

    // Downsample step for very high sample rates to keep YIN super fast
    int step = (sampleRate >= 44100) ? 2 : 1;
    int halfLen = length / 2;

    float runningSum = 0.0f;
    int bestLag = -1;
    float bestCmnd = 1.0f;

    thread_local std::vector<float> cmnd;
    if (static_cast<int>(cmnd.size()) < maxLag + 2) {
        cmnd.resize(maxLag + 2, 1.0f);
    }
    cmnd[0] = 1.0f;

    for (int tau = 1; tau <= maxLag; ++tau) {
        float diff = 0.0f;
        for (int i = 0; i < halfLen; i += step) {
            float d = frame[i] - frame[i + tau];
            diff += d * d;
        }
        runningSum += diff;
        float val = (runningSum > 1e-9f) ? (diff * static_cast<float>(tau) / runningSum) : 1.0f;
        cmnd[tau] = val;

        if (tau >= minLag) {
            if (val < 0.16f) {
                // Local minimum search after dipping below threshold
                while (tau + 1 <= maxLag) {
                    int nextTau = tau + 1;
                    float ndiff = 0.0f;
                    for (int i = 0; i < halfLen; i += step) {
                        float d = frame[i] - frame[i + nextTau];
                        ndiff += d * d;
                    }
                    runningSum += ndiff;
                    float nval = (runningSum > 1e-9f) ? (ndiff * static_cast<float>(nextTau) / runningSum) : 1.0f;
                    cmnd[nextTau] = nval;
                    if (nval >= cmnd[tau]) break;
                    tau = nextTau;
                }
                bestLag = tau;
                bestCmnd = cmnd[tau];
                break;
            }
            if (val < bestCmnd) {
                bestCmnd = val;
                bestLag = tau;
            }
        }
    }

    if (bestLag < minLag || bestCmnd > 0.34f) return 0.0f;

    // Parabolic interpolation around bestLag
    float refinedLag = static_cast<float>(bestLag);
    if (bestLag > minLag && bestLag < maxLag) {
        float s0 = cmnd[bestLag - 1];
        float s1 = cmnd[bestLag];
        float s2 = cmnd[bestLag + 1];
        float denom = 2.0f * (2.0f * s1 - s2 - s0);
        if (std::fabs(denom) > 1e-6f) {
            refinedLag += (s2 - s0) / denom;
        }
    }

    float hz = static_cast<float>(sampleRate) / std::max(1.0f, refinedLag);
    return (hz >= minHz && hz <= maxHz) ? hz : 0.0f;
}

float FormantVocoder::quantizePitchRatio(float f0Hz, AutoTuneScale scale, float strength) {
    if (f0Hz < 65.0f || f0Hz > 650.0f || strength <= 0.001f) return 1.0f;
    float midi = 69.0f + 12.0f * std::log2(f0Hz / 440.0f);
    int nearest = static_cast<int>(std::round(midi));
    int bestNote = nearest;
    float bestDist = 100.0f;
    for (int d = -3; d <= 3; ++d) {
        int cand = nearest + d;
        if (isNoteInScale(cand, scale)) {
            float dist = std::fabs(static_cast<float>(cand) - midi);
            if (dist < bestDist) {
                bestDist = dist;
                bestNote = cand;
            }
        }
    }
    float targetMidi = midi + (static_cast<float>(bestNote) - midi) * strength;
    return std::pow(2.0f, (targetMidi - midi) / 12.0f);
}

void FormantVocoder::process(float* mono, int numSamples,
                             float pitchSemitones,
                             float formantSemitones,
                             bool autoTuneEnabled,
                             AutoTuneScale scale,
                             float autoTuneStrength,
                             float dryWetMix) {
    if (!mono || numSamples <= 0) return;

    bool bypass = (!autoTuneEnabled) &&
                  (std::fabs(pitchSemitones) < 0.05f) &&
                  (std::fabs(formantSemitones) < 0.05f);

    if (bypass) {
        // Still keep lightweight F0 detection updated if chunk is big enough
        if (numSamples >= 256) {
            float f0 = estimatePitchYin(mono, std::min(numSamples, kFftSize), sampleRate_);
            if (f0 > 0.0f) detectedF0Hz_ = 0.7f * detectedF0Hz_ + 0.3f * f0;
            else detectedF0Hz_ *= 0.85f;
        }
        return;
    }

    float pitchRatio = std::pow(2.0f, pitchSemitones / 12.0f);
    float formantRatio = std::pow(2.0f, formantSemitones / 12.0f);
    int readySize = static_cast<int>(outReady_.size());

    for (int i = 0; i < numSamples; ++i) {
        inRing_[kFftSize - kHopSize + inCount_] = mono[i];
        ++inCount_;

        if (inCount_ >= kHopSize) {
            processFrame(pitchRatio, formantRatio, autoTuneEnabled, scale, autoTuneStrength);
            std::memmove(inRing_.data(), inRing_.data() + kHopSize,
                         static_cast<size_t>(kFftSize - kHopSize) * sizeof(float));
            inCount_ = 0;
        }

        if (outAvail_ > 0) {
            float wet = outReady_[outReadPos_];
            float dry = dryDelay_[outReadPos_];
            outReadPos_ = (outReadPos_ + 1) % readySize;
            --outAvail_;
            mono[i] = dry * (1.0f - dryWetMix) + wet * dryWetMix;
        } else {
            mono[i] *= (1.0f - dryWetMix);
        }
    }
}

void FormantVocoder::processFrame(float pitchRatio, float formantRatio,
                                  bool autoTuneEnabled, AutoTuneScale scale, float autoTuneStrength) {
    // 1. Pitch tracking for telemetry & AutoTune
    float f0 = estimatePitchYin(inRing_.data(), kFftSize, sampleRate_);
    if (f0 > 0.0f) {
        detectedF0Hz_ = (detectedF0Hz_ > 0.0f) ? (0.65f * detectedF0Hz_ + 0.35f * f0) : f0;
    } else {
        detectedF0Hz_ *= 0.82f;
        if (detectedF0Hz_ < 40.0f) detectedF0Hz_ = 0.0f;
    }

    float targetAtRatio = 1.0f;
    if (autoTuneEnabled && f0 > 0.0f) {
        targetAtRatio = quantizePitchRatio(f0, scale, autoTuneStrength);
    }
    float atAlpha = autoTuneEnabled ? (0.25f + 0.55f * (1.0f - autoTuneStrength)) : 0.5f;
    smoothAutoTuneRatio_ = atAlpha * smoothAutoTuneRatio_ + (1.0f - atAlpha) * targetAtRatio;

    float totalPitchRatio = std::max(0.45f, std::min(2.35f, pitchRatio * smoothAutoTuneRatio_));

    // 2. Windowed forward FFT
    const auto& win = fft_.sqrtHannWindow();
    for (int i = 0; i < kFftSize; ++i) {
        frameBuf_[i] = inRing_[i] * win[i];
    }
    fft_.forward(frameBuf_.data(), spec_.data());

    // 3. Extract magnitude, phase & real cepstrum for smooth vocal-tract formant envelope
    for (int k = 0; k < kBins; ++k) {
        float re = spec_[k].real();
        float im = spec_[k].imag();
        float m = std::sqrt(re * re + im * im);
        mag_[k] = m;
        phase_[k] = std::atan2(im, re);
        float logM = std::log(m + 1e-4f);
        cepSpec_[k] = std::complex<float>(logM, 0.0f);
        if (k > 0 && k < kFftSize / 2) {
            cepSpec_[kFftSize - k] = std::complex<float>(logM, 0.0f);
        }
    }

    // Real Cepstrum via IFFT -> low-quefrency lifter -> FFT back to smooth log-spectral envelope
    fft_.transform(cepSpec_.data(), true);
    // Lifter cutoff ~1.4ms (scales with sample rate so formant bandwidth stays consistent across 16k/48k)
    int lifterOrder = std::max(10, std::min(60, static_cast<int>(0.00145f * sampleRate_)));
    int taper = std::max(4, lifterOrder / 3);
    for (int q = 0; q < kFftSize; ++q) {
        int dist = std::min(q, kFftSize - q);
        float w = 0.0f;
        if (dist <= lifterOrder) {
            w = 1.0f;
        } else if (dist < lifterOrder + taper) {
            float t = static_cast<float>(dist - lifterOrder) / static_cast<float>(taper);
            w = 0.5f * (1.0f + std::cos(kPi * t));
        }
        cepSpec_[q] *= w;
    }
    fft_.transform(cepSpec_.data(), false);

    // Separate vocal-tract formant envelope and fine harmonic excitation
    for (int k = 0; k < kBins; ++k) {
        float e = std::exp(std::max(-12.0f, std::min(12.0f, cepSpec_[k].real())));
        env_[k] = std::max(1e-4f, e);
        exc_[k] = mag_[k] / env_[k];
    }

    // 4. Phase Vocoder frequency analysis + decoupled pitch shifting of harmonic excitation
    const float expct = kTwoPi * static_cast<float>(kHopSize) / static_cast<float>(kFftSize);
    const float freqPerBin = static_cast<float>(sampleRate_) / static_cast<float>(kFftSize);

    std::fill(synMag_.begin(), synMag_.end(), 0.0f);
    std::fill(synFreq_.begin(), synFreq_.end(), 0.0f);

    // True frequency estimation per analysis bin
    float anaFreq[kBins];
    for (int k = 0; k < kBins; ++k) {
        float dPhi = phase_[k] - lastPhase_[k];
        lastPhase_[k] = phase_[k];
        dPhi -= static_cast<float>(k) * expct;
        dPhi = wrapPhase(dPhi);
        float binDev = dPhi / expct;
        anaFreq[k] = (static_cast<float>(k) + binDev) * freqPerBin;
    }

    // Shift excitation spectrum by totalPitchRatio
    for (int k = 1; k < kBins - 1; ++k) {
        int dst = static_cast<int>(std::round(static_cast<float>(k) * totalPitchRatio));
        if (dst >= 1 && dst < kBins - 1) {
            float e = exc_[k];
            // Keep strongest harmonic peak frequency when bins collide (identity-like dominance)
            if (e > synMag_[dst]) {
                synFreq_[dst] = anaFreq[k] * totalPitchRatio;
            }
            synMag_[dst] += e;
        }
    }

    // 5. Re-apply independently shifted Formant Envelope & synthesize phase-coherent spectrum
    spec_[0] = std::complex<float>(0.0f, 0.0f);
    spec_[kFftSize / 2] = std::complex<float>(0.0f, 0.0f);

    for (int k = 1; k < kBins - 1; ++k) {
        // Resample original formant envelope at k / formantRatio
        float srcEnvBin = static_cast<float>(k) / formantRatio;
        float shiftedEnv = 0.0f;
        if (srcEnvBin >= 0.0f && srcEnvBin < static_cast<float>(kBins - 1)) {
            int i0 = static_cast<int>(srcEnvBin);
            float frac = srcEnvBin - static_cast<float>(i0);
            shiftedEnv = env_[i0] * (1.0f - frac) + env_[i0 + 1] * frac;
        } else {
            // Smooth high-frequency rolloff past Nyquist edge
            shiftedEnv = env_[kBins - 1] * 0.25f;
        }

        float finalMag = synMag_[k] * shiftedEnv;
        float f = (synFreq_[k] > 0.0f) ? synFreq_[k] : (static_cast<float>(k) * freqPerBin);
        float binStep = f / freqPerBin;
        sumPhase_[k] = wrapPhase(sumPhase_[k] + binStep * expct);

        spec_[k] = std::complex<float>(finalMag * std::cos(sumPhase_[k]),
                                       finalMag * std::sin(sumPhase_[k]));
        spec_[kFftSize - k] = std::conj(spec_[k]);
    }

    // 6. Inverse FFT + 75% overlap Sqrt-Hann COLA synthesis (scale = 0.5 for exact unity gain)
    fft_.inverse(spec_.data(), frameBuf_.data());
    constexpr float kColaNorm = 0.5f;
    for (int i = 0; i < kFftSize; ++i) {
        outAccum_[i] += frameBuf_[i] * win[i] * kColaNorm;
    }

    int readySize = static_cast<int>(outReady_.size());
    for (int i = 0; i < kHopSize; ++i) {
        int writePos = (outReadPos_ + outAvail_) % readySize;
        outReady_[writePos] = outAccum_[i];
        dryDelay_[writePos] = inRing_[i];
        if (outAvail_ < readySize) {
            ++outAvail_;
        } else {
            outReadPos_ = (outReadPos_ + 1) % readySize;
        }
    }

    std::memmove(outAccum_.data(), outAccum_.data() + kHopSize,
                 static_cast<size_t>(kFftSize - kHopSize) * sizeof(float));
    std::fill(outAccum_.begin() + (kFftSize - kHopSize), outAccum_.end(), 0.0f);
}

} // namespace belial
