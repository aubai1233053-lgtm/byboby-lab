// Byboby-lab native audio engine - DSP building blocks (header only, allocation-free in process paths).
#pragma once

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

#if defined(__SSE__) || defined(_M_X64) || defined(__x86_64__)
#include <xmmintrin.h>
#define BYBOBYLAB_HAS_SSE 1
#endif

namespace bybobylab {

constexpr double kPi = 3.14159265358979323846;
constexpr float kPiF = 3.14159265358979323846f;
constexpr float kTwoPiF = 6.28318530717958647692f;

inline float dbToLin(float db) { return std::pow(10.0f, db * 0.05f); }
inline float linToDb(float lin) { return 20.0f * std::log10(std::max(lin, 1.0e-9f)); }

template <class T>
inline T clampv(T v, T lo, T hi) { return v < lo ? lo : (v > hi ? hi : v); }

inline bool isFiniteF(float v) { return std::isfinite(v); }

/// Disables denormal arithmetic for the lifetime of the object (audio callbacks, render loops).
struct ScopedNoDenormals {
#ifdef BYBOBYLAB_HAS_SSE
    unsigned int saved;
    ScopedNoDenormals() : saved(_mm_getcsr()) { _mm_setcsr(saved | 0x8040u); }
    ~ScopedNoDenormals() { _mm_setcsr(saved); }
#else
    ScopedNoDenormals() {}
#endif
};

/// Pade approximation of tanh, accurate to ~1e-5 over the audio range and much cheaper than std::tanh.
inline float fastTanh(float x) {
    x = clampv(x, -4.97f, 4.97f);
    const float x2 = x * x;
    const float num = x * (135135.0f + x2 * (17325.0f + x2 * (378.0f + x2)));
    const float den = 135135.0f + x2 * (62370.0f + x2 * (3150.0f + x2 * 28.0f));
    return num / den;
}

/// One-pole smoother used to de-zipper parameter changes.
struct Smoother {
    float value = 0.0f;
    float coef = 0.01f;
    void setTime(float ms, float sampleRate) {
        coef = 1.0f - std::exp(-1.0f / (std::max(ms, 0.01f) * 0.001f * sampleRate));
    }
    void snap(float v) { value = v; }
    inline float next(float target) {
        value += coef * (target - value);
        return value;
    }
};

struct OnePole {
    float a = 1.0f;
    float z = 0.0f;
    void setCutoff(float hz, float sampleRate) {
        a = 1.0f - std::exp(-kTwoPiF * clampv(hz, 1.0f, sampleRate * 0.49f) / sampleRate);
    }
    void reset() { z = 0.0f; }
    inline float lp(float x) {
        z += a * (x - z);
        return z;
    }
    inline float hp(float x) { return x - lp(x); }
};

struct DcBlocker {
    float x1 = 0.0f, y1 = 0.0f, r = 0.995f;
    void setCutoff(float hz, float sampleRate) { r = 1.0f - kTwoPiF * hz / sampleRate; }
    void reset() { x1 = y1 = 0.0f; }
    inline float process(float x) {
        const float y = x - x1 + r * y1;
        x1 = x;
        y1 = y;
        return y;
    }
};

/// RBJ cookbook biquad, transposed direct form II.
struct Biquad {
    float b0 = 1.0f, b1 = 0.0f, b2 = 0.0f, a1 = 0.0f, a2 = 0.0f;
    float z1 = 0.0f, z2 = 0.0f;

    void reset() { z1 = z2 = 0.0f; }

    inline float process(float x) {
        const float y = b0 * x + z1;
        z1 = b1 * x - a1 * y + z2;
        z2 = b2 * x - a2 * y;
        return y;
    }

    void setCoefs(double nb0, double nb1, double nb2, double na0, double na1, double na2) {
        const double inv = 1.0 / na0;
        b0 = float(nb0 * inv);
        b1 = float(nb1 * inv);
        b2 = float(nb2 * inv);
        a1 = float(na1 * inv);
        a2 = float(na2 * inv);
    }

    static double omega(double hz, double sr) { return 2.0 * kPi * clampv(hz, 5.0, sr * 0.49) / sr; }

    void setLowpass(double hz, double q, double sr) {
        const double w = omega(hz, sr), c = std::cos(w), al = std::sin(w) / (2.0 * q);
        setCoefs((1 - c) * 0.5, 1 - c, (1 - c) * 0.5, 1 + al, -2 * c, 1 - al);
    }
    void setHighpass(double hz, double q, double sr) {
        const double w = omega(hz, sr), c = std::cos(w), al = std::sin(w) / (2.0 * q);
        setCoefs((1 + c) * 0.5, -(1 + c), (1 + c) * 0.5, 1 + al, -2 * c, 1 - al);
    }
    void setBandpass(double hz, double q, double sr) {  // constant 0 dB peak gain
        const double w = omega(hz, sr), c = std::cos(w), al = std::sin(w) / (2.0 * q);
        setCoefs(al, 0, -al, 1 + al, -2 * c, 1 - al);
    }
    void setNotch(double hz, double q, double sr) {
        const double w = omega(hz, sr), c = std::cos(w), al = std::sin(w) / (2.0 * q);
        setCoefs(1, -2 * c, 1, 1 + al, -2 * c, 1 - al);
    }
    void setAllpass(double hz, double q, double sr) {
        const double w = omega(hz, sr), c = std::cos(w), al = std::sin(w) / (2.0 * q);
        setCoefs(1 - al, -2 * c, 1 + al, 1 + al, -2 * c, 1 - al);
    }
    void setPeak(double hz, double q, double gainDb, double sr) {
        const double A = std::pow(10.0, gainDb / 40.0);
        const double w = omega(hz, sr), c = std::cos(w), al = std::sin(w) / (2.0 * q);
        setCoefs(1 + al * A, -2 * c, 1 - al * A, 1 + al / A, -2 * c, 1 - al / A);
    }
    void setLowShelf(double hz, double q, double gainDb, double sr) {
        const double A = std::pow(10.0, gainDb / 40.0);
        const double w = omega(hz, sr), c = std::cos(w), al = std::sin(w) / (2.0 * q);
        const double s = 2.0 * std::sqrt(A) * al;
        setCoefs(A * ((A + 1) - (A - 1) * c + s), 2 * A * ((A - 1) - (A + 1) * c), A * ((A + 1) - (A - 1) * c - s),
                 (A + 1) + (A - 1) * c + s, -2 * ((A - 1) + (A + 1) * c), (A + 1) + (A - 1) * c - s);
    }
    void setHighShelf(double hz, double q, double gainDb, double sr) {
        const double A = std::pow(10.0, gainDb / 40.0);
        const double w = omega(hz, sr), c = std::cos(w), al = std::sin(w) / (2.0 * q);
        const double s = 2.0 * std::sqrt(A) * al;
        setCoefs(A * ((A + 1) + (A - 1) * c + s), -2 * A * ((A - 1) + (A + 1) * c), A * ((A + 1) + (A - 1) * c - s),
                 (A + 1) - (A - 1) * c + s, 2 * ((A - 1) - (A + 1) * c), (A + 1) - (A - 1) * c - s);
    }

    /// Magnitude response at a frequency (used by tests and by offline IR design).
    double magnitudeAt(double hz, double sr) const {
        const double w = 2.0 * kPi * hz / sr;
        const double cr = std::cos(w), ci = -std::sin(w), c2r = std::cos(2 * w), c2i = -std::sin(2 * w);
        const double nr = b0 + b1 * cr + b2 * c2r, ni = b1 * ci + b2 * c2i;
        const double dr = 1.0 + a1 * cr + a2 * c2r, di = a1 * ci + a2 * c2i;
        return std::sqrt((nr * nr + ni * ni) / (dr * dr + di * di));
    }
};

/// Topology-preserving state variable filter: stable under fast modulation (wah, phaser-style sweeps).
struct Svf {
    float g = 0.1f, k = 1.0f, a1 = 0, a2 = 0, a3 = 0;
    float ic1 = 0.0f, ic2 = 0.0f;
    float lp = 0, bp = 0, hp = 0;
    void reset() { ic1 = ic2 = 0.0f; }
    void set(float hz, float q, float sampleRate) {
        g = std::tan(kPiF * clampv(hz, 10.0f, sampleRate * 0.45f) / sampleRate);
        k = 1.0f / std::max(q, 0.05f);
        a1 = 1.0f / (1.0f + g * (g + k));
        a2 = g * a1;
        a3 = g * a2;
    }
    inline void process(float x) {
        const float v3 = x - ic2;
        const float v1 = a1 * ic1 + a2 * v3;
        const float v2 = ic2 + a2 * ic1 + a3 * v3;
        ic1 = 2.0f * v1 - ic1;
        ic2 = 2.0f * v2 - ic2;
        lp = v2;
        bp = v1;
        hp = x - k * v1 - v2;
    }
};

/// Power-of-two circular delay line with fractional reads.
struct DelayLine {
    std::vector<float> buf;
    int mask = 0;
    int w = 0;

    void resize(int minSamples) {
        int n = 16;
        while (n < minSamples + 8) n <<= 1;
        buf.assign(size_t(n), 0.0f);
        mask = n - 1;
        w = 0;
    }
    void clear() { std::fill(buf.begin(), buf.end(), 0.0f); }
    int capacity() const { return mask + 1; }

    inline void write(float x) {
        buf[size_t(w)] = x;
        w = (w + 1) & mask;
    }
    /// Sample written `d` samples ago (d >= 1 reads the newest sample after write()).
    inline float read(int d) const { return buf[size_t((w - d) & mask)]; }
    inline float readLinear(float d) const {
        const int di = int(d);
        const float f = d - float(di);
        const float a = buf[size_t((w - di) & mask)];
        const float b = buf[size_t((w - di - 1) & mask)];
        return a + f * (b - a);
    }
    inline float readCubic(float d) const {
        const int di = int(d);
        const float f = d - float(di);
        const float ym1 = buf[size_t((w - di + 1) & mask)];
        const float y0 = buf[size_t((w - di) & mask)];
        const float y1 = buf[size_t((w - di - 1) & mask)];
        const float y2 = buf[size_t((w - di - 2) & mask)];
        const float c0 = y0;
        const float c1 = 0.5f * (y1 - ym1);
        const float c2 = ym1 - 2.5f * y0 + 2.0f * y1 - 0.5f * y2;
        const float c3 = 0.5f * (y2 - ym1) + 1.5f * (y0 - y1);
        return ((c3 * f + c2) * f + c1) * f + c0;
    }
};

struct Lfo {
    float phase = 0.0f;  // 0..1
    float inc = 0.0f;
    void setRate(float hz, float sampleRate) { inc = hz / sampleRate; }
    inline void advance() {
        phase += inc;
        if (phase >= 1.0f) phase -= 1.0f;
    }
    static inline float wrap(float p) { return p - std::floor(p); }
    static inline float sine(float p) { return std::sin(kTwoPiF * p); }
    static inline float triangle(float p) {
        p = wrap(p);
        return p < 0.5f ? (4.0f * p - 1.0f) : (3.0f - 4.0f * p);
    }
};

/// Peak envelope follower with independent attack and release.
struct EnvFollower {
    float env = 0.0f, att = 0.1f, rel = 0.001f;
    void set(float attackMs, float releaseMs, float sampleRate) {
        att = 1.0f - std::exp(-1.0f / (std::max(attackMs, 0.01f) * 0.001f * sampleRate));
        rel = 1.0f - std::exp(-1.0f / (std::max(releaseMs, 0.01f) * 0.001f * sampleRate));
    }
    void reset() { env = 0.0f; }
    inline float process(float x) {
        const float a = std::fabs(x);
        env += (a > env ? att : rel) * (a - env);
        return env;
    }
};

inline float peakOf(const float* x, int n) {
    float p = 0.0f;
    for (int i = 0; i < n; ++i) p = std::max(p, std::fabs(x[i]));
    return p;
}

/// Replaces NaN/Inf with silence and reports whether anything was replaced.
inline bool sanitize(float* x, int n) {
    bool bad = false;
    for (int i = 0; i < n; ++i) {
        if (!std::isfinite(x[i])) {
            x[i] = 0.0f;
            bad = true;
        }
    }
    return bad;
}

}  // namespace bybobylab
