#include "PitchDetector.h"

#include <algorithm>
#include <cmath>

#include "../core/Dsp.h"

namespace bybobylab {

int PitchDetector::windowFor(double sampleRate) { return std::max(1024, int(sampleRate * 0.128)); }

PitchResult PitchDetector::analyze(const float* x, int n, double sampleRate) {
    PitchResult r;
    if (!x || n < 256 || !(sampleRate >= 8000.0)) return r;

    // ---- level of the most recent 40 ms ----
    const int levelN = std::min(n, std::max(64, int(sampleRate * 0.04)));
    double sq = 0.0, mean = 0.0;
    for (int i = n - levelN; i < n; ++i) sq += double(x[i]) * x[i];
    r.levelDb = 10.0 * std::log10(sq / levelN + 1.0e-12);
    if (r.levelDb < -65.0) return r;
    for (int i = 0; i < n; ++i) mean += x[i];
    mean /= n;

    // ---- low-pass (two cascaded biquads) and decimate to about 11-12 kHz ----
    const int D = std::max(1, int(sampleRate / 11025.0));
    const double srD = sampleRate / D;
    Biquad lp1, lp2;
    lp1.setLowpass(srD * 0.25, 0.54, sampleRate);
    lp2.setLowpass(srD * 0.25, 1.31, sampleRate);
    std::vector<float>& full = diff_;  // reused as the full-rate filtered signal
    full.resize(size_t(n));
    for (int i = 0; i < n; ++i) full[size_t(i)] = lp2.process(lp1.process(float(x[i] - mean)));
    // the first few milliseconds carry the filters' start-up transient
    const int skip = std::min(n / 8, int(sampleRate * 0.004));
    const int nf = n - skip;
    const float* f = full.data() + skip;
    const int nd = nf / D;
    dec_.resize(size_t(nd));
    for (int k = 0; k < nd; ++k) dec_[size_t(k)] = f[k * D];

    // ---- YIN on the decimated signal ----
    const int tauMin = std::max(2, int(srD / kMaxHz));
    const int tauMax = std::min(int(srD / kMinHz) + 2, nd / 2);
    const int W = nd - tauMax;
    if (tauMax <= tauMin + 2 || W < 32) return r;
    cmnd_.assign(size_t(tauMax + 2), 1.0f);
    std::vector<double> d(size_t(tauMax + 2), 0.0);
    for (int tau = 1; tau <= tauMax; ++tau) {
        double acc = 0.0;
        const float* a = dec_.data();
        const float* b = dec_.data() + tau;
        for (int j = 0; j < W; ++j) {
            const double e = double(a[j]) - b[j];
            acc += e * e;
        }
        d[size_t(tau)] = acc;
    }
    double running = 0.0;
    for (int tau = 1; tau <= tauMax; ++tau) {
        running += d[size_t(tau)];
        cmnd_[size_t(tau)] = running > 0.0 ? float(d[size_t(tau)] * tau / running) : 1.0f;
    }
    int tau = -1;
    for (int t = tauMin; t < tauMax; ++t) {
        if (cmnd_[size_t(t)] < 0.12f) {
            while (t + 1 < tauMax && cmnd_[size_t(t + 1)] < cmnd_[size_t(t)]) ++t;
            tau = t;
            break;
        }
    }
    if (tau < 0) {
        tau = tauMin;
        for (int t = tauMin; t < tauMax; ++t)
            if (cmnd_[size_t(t)] < cmnd_[size_t(tau)]) tau = t;
    }
    r.clarity = clampv(1.0 - double(cmnd_[size_t(tau)]), 0.0, 1.0);
    if (r.clarity < 0.6) return r;

    // ---- refine the period on the full-rate filtered signal ----
    const int t0 = tau * D;
    const int lo = std::max(2, t0 - D - 1), hi = t0 + D + 1;
    const int Wf = nf - (hi + 1);
    if (Wf < 64) return r;
    auto fullDiff = [&](int t) {
        double acc = 0.0;
        for (int j = 0; j < Wf; ++j) {
            const double e = double(f[j]) - f[j + t];
            acc += e * e;
        }
        return acc;
    };
    std::vector<double> fd(size_t(hi - lo + 3), 0.0);
    for (int t = lo - 1; t <= hi + 1; ++t) fd[size_t(t - lo + 1)] = fullDiff(t);
    int best = lo;
    for (int t = lo; t <= hi; ++t)
        if (fd[size_t(t - lo + 1)] < fd[size_t(best - lo + 1)]) best = t;
    const double ym = fd[size_t(best - lo)], y0 = fd[size_t(best - lo + 1)], yp = fd[size_t(best - lo + 2)];
    const double denom = ym - 2.0 * y0 + yp;
    double offset = denom > 0.0 ? 0.5 * (ym - yp) / denom : 0.0;
    offset = clampv(offset, -0.5, 0.5);
    const double period = double(best) + offset;
    if (period <= 1.0) return r;
    const double hz = sampleRate / period;
    if (hz < kMinHz || hz > kMaxHz) return r;
    r.hz = hz;
    return r;
}

}  // namespace bybobylab
