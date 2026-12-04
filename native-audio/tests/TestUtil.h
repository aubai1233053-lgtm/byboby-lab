// Byboby-lab - signal generators and measurements shared by the native tests.
#pragma once

#include <cmath>
#include <cstdint>
#include <random>
#include <string>
#include <vector>

namespace bybobylab::test {

inline std::vector<float> sine(double hz, float amplitude, double seconds, double sr) {
    std::vector<float> v(size_t(seconds * sr));
    for (size_t i = 0; i < v.size(); ++i) v[i] = amplitude * float(std::sin(2.0 * 3.14159265358979323846 * hz * double(i) / sr));
    return v;
}

inline std::vector<float> noise(double seconds, float amplitude, double sr, unsigned seed = 1) {
    std::mt19937 rng(seed);
    std::uniform_real_distribution<float> u(-amplitude, amplitude);
    std::vector<float> v(size_t(seconds * sr));
    for (float& x : v) x = u(rng);
    return v;
}

/// A plucked-string style test signal: decaying harmonic notes around -14 dBFS peak with a little noise.
inline std::vector<float> guitarLike(double seconds, double sr) {
    std::vector<float> v(size_t(seconds * sr), 0.0f);
    static const double notes[] = {82.41, 110.0, 146.83, 196.0, 246.94, 329.63};
    std::mt19937 rng(11);
    std::uniform_real_distribution<float> u(-1.0f, 1.0f);
    const size_t noteLen = size_t(sr * 0.25);
    for (size_t start = 0, k = 0; start < v.size(); start += noteLen, ++k) {
        const double f = notes[k % 6];
        for (size_t i = 0; i < noteLen && start + i < v.size(); ++i) {
            const double t = double(i) / sr;
            double s = 0.0;
            for (int h = 1; h <= 6; ++h) s += std::sin(2.0 * 3.14159265358979323846 * f * h * t) / double(h) * std::exp(-t * (2.0 + h));
            v[start + i] = float(0.14 * s) + 0.0005f * u(rng);
        }
    }
    return v;
}

inline bool allFinite(const std::vector<float>& v) {
    for (float x : v)
        if (!std::isfinite(x)) return false;
    return true;
}

inline float peak(const std::vector<float>& v, size_t start = 0, size_t count = SIZE_MAX) {
    float p = 0.0f;
    for (size_t i = start; i < v.size() && i - start < count; ++i) p = std::max(p, std::fabs(v[i]));
    return p;
}

inline float rms(const std::vector<float>& v, size_t start = 0, size_t count = SIZE_MAX) {
    double acc = 0.0;
    size_t n = 0;
    for (size_t i = start; i < v.size() && i - start < count; ++i, ++n) acc += double(v[i]) * v[i];
    return n ? float(std::sqrt(acc / double(n))) : 0.0f;
}

/// Amplitude of the component at `hz` (Hann-windowed single-bin DFT; a sine of amplitude A returns ~A).
inline float magnitudeAt(const std::vector<float>& v, double hz, double sr) {
    double re = 0.0, im = 0.0, wsum = 0.0;
    const size_t n = v.size();
    for (size_t i = 0; i < n; ++i) {
        const double w = 0.5 - 0.5 * std::cos(2.0 * 3.14159265358979323846 * double(i) / double(n - 1));
        const double a = 2.0 * 3.14159265358979323846 * hz * double(i) / sr;
        re += w * v[i] * std::cos(a);
        im -= w * v[i] * std::sin(a);
        wsum += w;
    }
    return float(2.0 * std::sqrt(re * re + im * im) / wsum);
}

/// Magnitude of the frequency response of an impulse response at `hz` (no window: an IR is not stationary).
inline float responseAt(const std::vector<float>& ir, double hz, double sr) {
    double re = 0.0, im = 0.0;
    for (size_t i = 0; i < ir.size(); ++i) {
        const double a = 2.0 * 3.14159265358979323846 * hz * double(i) / sr;
        re += ir[i] * std::cos(a);
        im -= ir[i] * std::sin(a);
    }
    return float(std::sqrt(re * re + im * im));
}

/// Energy in a third-octave band around `hz`.
inline float bandEnergy(const std::vector<float>& v, double hz, double sr) {
    float e = 0.0f;
    for (double f = hz * 0.89; f <= hz * 1.12; f *= 1.03) {
        const float m = magnitudeAt(v, f, sr);
        e += m * m;
    }
    return e;
}

/// Frequency of the strongest component between 40 Hz and 5 kHz.
inline double dominantFrequency(const std::vector<float>& v, double sr) {
    double best = 0.0, bestHz = 0.0;
    for (double hz = 40.0; hz < 5000.0; hz *= 1.01) {
        const double m = magnitudeAt(v, hz, sr);
        if (m > best) {
            best = m;
            bestHz = hz;
        }
    }
    // refine
    for (double hz = bestHz * 0.985; hz < bestHz * 1.015; hz *= 1.0005) {
        const double m = magnitudeAt(v, hz, sr);
        if (m > best) {
            best = m;
            bestHz = hz;
        }
    }
    return bestHz;
}

}  // namespace bybobylab::test
