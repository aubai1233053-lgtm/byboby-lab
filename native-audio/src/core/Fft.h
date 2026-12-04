// Byboby-lab - in-place radix-2 complex FFT with precomputed tables. No allocation after construction.
#pragma once

#include <cmath>
#include <vector>

namespace bybobylab {

class Fft {
public:
    explicit Fft(int size) : n_(size) {
        log2n_ = 0;
        while ((1 << log2n_) < n_) ++log2n_;
        rev_.resize(size_t(n_));
        for (int i = 0; i < n_; ++i) {
            int r = 0;
            for (int b = 0; b < log2n_; ++b)
                if (i & (1 << b)) r |= 1 << (log2n_ - 1 - b);
            rev_[size_t(i)] = r;
        }
        cos_.resize(size_t(n_ / 2));
        sin_.resize(size_t(n_ / 2));
        for (int i = 0; i < n_ / 2; ++i) {
            const double a = -2.0 * 3.14159265358979323846 * double(i) / double(n_);
            cos_[size_t(i)] = float(std::cos(a));
            sin_[size_t(i)] = float(std::sin(a));
        }
    }

    int size() const { return n_; }

    void forward(float* re, float* im) const { transform(re, im, false); }

    /// Inverse transform including the 1/N scaling.
    void inverse(float* re, float* im) const {
        transform(re, im, true);
        const float s = 1.0f / float(n_);
        for (int i = 0; i < n_; ++i) {
            re[i] *= s;
            im[i] *= s;
        }
    }

private:
    void transform(float* re, float* im, bool inv) const {
        for (int i = 0; i < n_; ++i) {
            const int j = rev_[size_t(i)];
            if (j > i) {
                std::swap(re[i], re[j]);
                std::swap(im[i], im[j]);
            }
        }
        for (int len = 2; len <= n_; len <<= 1) {
            const int half = len >> 1;
            const int step = n_ / len;
            for (int i = 0; i < n_; i += len) {
                for (int k = 0; k < half; ++k) {
                    const float wr = cos_[size_t(k * step)];
                    const float wi = inv ? -sin_[size_t(k * step)] : sin_[size_t(k * step)];
                    const int a = i + k, b = a + half;
                    const float tr = re[b] * wr - im[b] * wi;
                    const float ti = re[b] * wi + im[b] * wr;
                    re[b] = re[a] - tr;
                    im[b] = im[a] - ti;
                    re[a] += tr;
                    im[a] += ti;
                }
            }
        }
    }

    int n_;
    int log2n_ = 0;
    std::vector<int> rev_;
    std::vector<float> cos_, sin_;
};

}  // namespace bybobylab
