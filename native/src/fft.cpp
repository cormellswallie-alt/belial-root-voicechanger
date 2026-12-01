#include "belial/fft.h"

#include <algorithm>
#include <cmath>

namespace belial {

namespace {
constexpr float kPi = 3.14159265358979323846f;
}

RealFft::RealFft(int fftSize) {
    int p = 1;
    log2n_ = 0;
    while ((p << 1) <= fftSize) {
        p <<= 1;
        ++log2n_;
    }
    n_ = std::max(64, p);
    if (n_ != p) {
        log2n_ = 6;
    }

    bitRev_.resize(n_);
    for (int i = 0; i < n_; ++i) {
        int r = 0;
        int x = i;
        for (int b = 0; b < log2n_; ++b) {
            r = (r << 1) | (x & 1);
            x >>= 1;
        }
        bitRev_[i] = r;
    }

    twiddleFwd_.resize(n_ / 2);
    twiddleInv_.resize(n_ / 2);
    for (int k = 0; k < n_ / 2; ++k) {
        float angle = -2.0f * kPi * static_cast<float>(k) / static_cast<float>(n_);
        twiddleFwd_[k] = std::complex<float>(std::cos(angle), std::sin(angle));
        twiddleInv_[k] = std::complex<float>(std::cos(-angle), std::sin(-angle));
    }

    hann_.resize(n_);
    sqrtHann_.resize(n_);
    for (int i = 0; i < n_; ++i) {
        float h = 0.5f * (1.0f - std::cos(2.0f * kPi * static_cast<float>(i) / static_cast<float>(n_)));
        hann_[i] = h;
        sqrtHann_[i] = std::sqrt(std::max(0.0f, h));
    }
}

void RealFft::transform(std::complex<float>* data, bool inverse) const {
    for (int i = 0; i < n_; ++i) {
        int j = bitRev_[i];
        if (i < j) {
            std::swap(data[i], data[j]);
        }
    }

    const auto& tw = inverse ? twiddleInv_ : twiddleFwd_;
    for (int len = 2; len <= n_; len <<= 1) {
        int half = len >> 1;
        int step = n_ / len;
        for (int i = 0; i < n_; i += len) {
            for (int j = 0; j < half; ++j) {
                std::complex<float> u = data[i + j];
                std::complex<float> v = data[i + j + half] * tw[j * step];
                data[i + j] = u + v;
                data[i + j + half] = u - v;
            }
        }
    }

    if (inverse) {
        float invN = 1.0f / static_cast<float>(n_);
        for (int i = 0; i < n_; ++i) {
            data[i] *= invN;
        }
    }
}

void RealFft::forward(const float* timeIn, std::complex<float>* freqOut) const {
    for (int i = 0; i < n_; ++i) {
        freqOut[i] = std::complex<float>(timeIn[i], 0.0f);
    }
    transform(freqOut, false);
}

void RealFft::inverse(const std::complex<float>* freqIn, float* timeOut) const {
    // Caller should provide scratch if needed; allocate once per thread via thread_local
    // to keep this helper simple while remaining allocation-free after first call.
    thread_local std::vector<std::complex<float>> scratch;
    if (static_cast<int>(scratch.size()) != n_) {
        scratch.resize(n_);
    }
    for (int i = 0; i < n_; ++i) {
        scratch[i] = freqIn[i];
    }
    transform(scratch.data(), true);
    for (int i = 0; i < n_; ++i) {
        timeOut[i] = scratch[i].real();
    }
}

} // namespace belial
