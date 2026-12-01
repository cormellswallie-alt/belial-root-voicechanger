#pragma once

#include <complex>
#include <cstddef>
#include <vector>

namespace belial {

// Zero-dependency real-time Radix-2 FFT/IFFT with precomputed twiddle factors and bit-reversal.
class RealFft {
public:
    explicit RealFft(int fftSize = 1024);

    int size() const { return n_; }

    // Forward FFT: real time-domain input[n] -> complex spectrum[n]
    void forward(const float* timeIn, std::complex<float>* freqOut) const;

    // Inverse FFT: complex spectrum[n] -> real time-domain output[n] (scaled by 1/n)
    void inverse(const std::complex<float>* freqIn, float* timeOut) const;

    // In-place complex FFT (inverse=false for forward, true for scaled inverse)
    void transform(std::complex<float>* data, bool inverse) const;

    // Precomputed Sqrt-Hann window for constant-overlap-add (COLA) at 50% or 75% overlap
    const std::vector<float>& sqrtHannWindow() const { return sqrtHann_; }
    const std::vector<float>& hannWindow() const { return hann_; }

private:
    int n_;
    int log2n_;
    std::vector<int> bitRev_;
    std::vector<std::complex<float>> twiddleFwd_;
    std::vector<std::complex<float>> twiddleInv_;
    std::vector<float> hann_;
    std::vector<float> sqrtHann_;
};

} // namespace belial
