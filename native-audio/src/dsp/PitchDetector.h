// Byboby-lab - monophonic pitch detection for the tuner.
//
// YIN (de Cheveigne & Kawahara 2002) on a low-passed, decimated copy of the signal finds the period
// cheaply; the period is then refined on the full-rate signal so that the result is accurate to a
// fraction of a cent even for the high strings. Not real-time code: it runs on the caller's thread
// on a copy of the most recent input.
#pragma once

#include <vector>

namespace bybobylab {

struct PitchResult {
    double hz = 0.0;       // 0 = no pitch found
    double clarity = 0.0;  // 0..1, how periodic the signal is (1 = a pure periodic tone)
    double levelDb = -120.0;
};

class PitchDetector {
public:
    static constexpr double kMinHz = 40.0;   // below drop A (A1 = 55 Hz) with margin
    static constexpr double kMaxHz = 1400.0; // above the 24th fret of the high E string

    /// Number of input samples analyze() wants at the given sample rate (about 130 ms).
    static int windowFor(double sampleRate);

    /// Analyses x[0..n) - the most recent samples, oldest first. n should be windowFor(sampleRate).
    PitchResult analyze(const float* x, int n, double sampleRate);

private:
    std::vector<float> dec_, diff_, cmnd_;
};

}  // namespace bybobylab
