// Byboby-lab - cascaded half-band FIR oversampler (2x / 4x / 8x) used around every nonlinear stage
// to keep aliasing out of the audible band. Linear phase; latency is reported in base-rate samples.
#pragma once

#include <cmath>
#include <vector>

namespace bybobylab {

class HalfbandStage {
public:
    void design(int taps, double beta) {
        if ((taps & 1) == 0) ++taps;
        taps_ = taps;
        h_.assign(size_t(taps), 0.0f);
        const int c = (taps - 1) / 2;
        double sum = 0.0;
        std::vector<double> hd(static_cast<size_t>(taps), 0.0);
        for (int n = 0; n < taps; ++n) {
            const int m = n - c;
            const double sinc = (m == 0) ? 0.5 : std::sin(3.14159265358979323846 * m * 0.5) / (3.14159265358979323846 * m);
            const double r = double(n) / double(taps - 1) * 2.0 - 1.0;
            const double win = bessel0(beta * std::sqrt(std::max(0.0, 1.0 - r * r))) / bessel0(beta);
            hd[size_t(n)] = sinc * win;
            sum += hd[size_t(n)];
        }
        for (int n = 0; n < taps; ++n) h_[size_t(n)] = float(hd[size_t(n)] / sum);
        // polyphase split for the interpolator
        const int half = (taps + 1) / 2;
        even_.assign(size_t(half), 0.0f);
        odd_.assign(size_t(half), 0.0f);
        for (int k = 0; k < half; ++k) {
            if (2 * k < taps) even_[size_t(k)] = 2.0f * h_[size_t(2 * k)];
            if (2 * k + 1 < taps) odd_[size_t(k)] = 2.0f * h_[size_t(2 * k + 1)];
        }
        upLen_ = half;
        upHist_.assign(size_t(upLen_ * 2), 0.0f);
        dnHist_.assign(size_t(taps_ * 2), 0.0f);
        upPos_ = dnPos_ = 0;
    }

    void reset() {
        std::fill(upHist_.begin(), upHist_.end(), 0.0f);
        std::fill(dnHist_.begin(), dnHist_.end(), 0.0f);
        upPos_ = dnPos_ = 0;
    }

    /// n input samples -> 2n output samples.
    void up(const float* in, float* out, int n) {
        for (int i = 0; i < n; ++i) {
            upPos_ = (upPos_ == 0) ? upLen_ - 1 : upPos_ - 1;
            upHist_[size_t(upPos_)] = upHist_[size_t(upPos_ + upLen_)] = in[i];
            const float* h = &upHist_[size_t(upPos_)];
            float e = 0.0f, o = 0.0f;
            for (int k = 0; k < upLen_; ++k) {
                e += even_[size_t(k)] * h[k];
                o += odd_[size_t(k)] * h[k];
            }
            out[2 * i] = e;
            out[2 * i + 1] = o;
        }
    }

    /// 2n input samples -> n output samples.
    void down(const float* in, float* out, int n) {
        for (int i = 0; i < n; ++i) {
            push(in[2 * i]);
            push(in[2 * i + 1]);
            const float* h = &dnHist_[size_t(dnPos_)];
            float acc = 0.0f;
            for (int k = 0; k < taps_; ++k) acc += h_[size_t(k)] * h[k];
            out[i] = acc;
        }
    }

    int taps() const { return taps_; }

private:
    inline void push(float x) {
        dnPos_ = (dnPos_ == 0) ? taps_ - 1 : dnPos_ - 1;
        dnHist_[size_t(dnPos_)] = dnHist_[size_t(dnPos_ + taps_)] = x;
    }
    static double bessel0(double x) {
        double sum = 1.0, term = 1.0;
        for (int k = 1; k < 40; ++k) {
            term *= (x / (2.0 * k)) * (x / (2.0 * k));
            sum += term;
            if (term < 1e-12 * sum) break;
        }
        return sum;
    }

    int taps_ = 0, upLen_ = 0, upPos_ = 0, dnPos_ = 0;
    std::vector<float> h_, even_, odd_, upHist_, dnHist_;
};

class Oversampler {
public:
    /// stages: 1 = 2x, 2 = 4x, 3 = 8x.
    void prepare(int stages, int maxBlock) {
        stages_ = stages < 1 ? 1 : (stages > 3 ? 3 : stages);
        factor_ = 1 << stages_;
        static const int taps[3] = {47, 23, 15};
        static const double beta[3] = {8.0, 7.0, 6.0};
        for (int s = 0; s < stages_; ++s) stage_[s].design(taps[s], beta[s]);
        for (int s = 0; s < stages_; ++s) work_[s].assign(size_t(maxBlock) << (s + 1), 0.0f);
        maxBlock_ = maxBlock;
    }

    void reset() {
        for (int s = 0; s < stages_; ++s) stage_[s].reset();
    }

    int factor() const { return factor_; }

    /// Upsamples n samples; returns a pointer to n * factor() samples that may be modified in place.
    float* up(const float* in, int n) {
        const float* src = in;
        for (int s = 0; s < stages_; ++s) {
            stage_[s].up(src, work_[s].data(), n << s);
            src = work_[s].data();
        }
        return work_[stages_ - 1].data();
    }

    /// Downsamples the buffer returned by up() (after in-place processing) into out[n].
    void down(float* out, int n) {
        for (int s = stages_ - 1; s >= 1; --s) stage_[s].down(work_[s].data(), work_[s - 1].data(), n << s);
        stage_[0].down(work_[0].data(), out, n);
    }

    /// Total group delay in base-rate samples (up + down).
    float latencySamples() const {
        float lat = 0.0f;
        for (int s = 0; s < stages_; ++s) lat += float(stage_[s].taps() - 1) / float(1 << (s + 1));
        return lat;
    }

private:
    int stages_ = 1, factor_ = 2, maxBlock_ = 0;
    HalfbandStage stage_[3];
    std::vector<float> work_[3];
};

}  // namespace bybobylab
