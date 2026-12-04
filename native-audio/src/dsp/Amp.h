// Byboby-lab - virtual guitar amplifier.
//
// Signal path (everything between the two resampling steps runs at 4x the device rate):
//   input high-pass -> voicing EQ -> bright switch -> [4x up] -> cascaded triode-style gain stages
//   (asymmetric waveshaper + coupling high-pass + inter-stage low-pass) -> passive tone stack
//   (bilinear model of the classic three-knob bass/mid/treble network) -> presence/depth shelves
//   -> power stage with sag -> output transformer band-limit -> [4x down] -> master.
//
// Eight models differ in stage count, gain range, voicing, tone-stack component values and
// power-stage behaviour. They are original voicings, not emulations of specific products.
#pragma once

#include <atomic>
#include <string>
#include <vector>

#include "../core/Dsp.h"
#include "../core/Oversampler.h"
#include "Effect.h"

namespace bybobylab {

struct AmpModelDesc {
    std::string id;
    std::string name;
    std::string category;
    std::string summary;
};

/// Third-order passive tone stack (treble / mid / bass network between a source and a load),
/// discretised with the bilinear transform. Runs in double precision: at oversampled rates the
/// bass poles sit very close to the unit circle.
class ToneStack {
public:
    struct Components {
        double R1, R2, R3, R4, C1, C2, C3;
    };
    void set(const Components& c, double bass, double mid, double treble, double sampleRate);
    void reset() { z1_ = z2_ = z3_ = 0.0; }
    inline float process(float x) {
        const double y = b0_ * x + z1_;
        z1_ = b1_ * x - a1_ * y + z2_;
        z2_ = b2_ * x - a2_ * y + z3_;
        z3_ = b3_ * x - a3_ * y;
        return float(y);
    }
    double magnitudeAt(double hz, double sampleRate) const;

private:
    double b0_ = 1, b1_ = 0, b2_ = 0, b3_ = 0, a1_ = 0, a2_ = 0, a3_ = 0;
    double z1_ = 0, z2_ = 0, z3_ = 0;
};

class Amp {
public:
    enum Param { kGain, kBass, kMid, kTreble, kPresence, kMaster, kBright, kDepth, kNumParams };
    static constexpr int kNumModels = 8;
    static constexpr int kMaxStages = 4;

    Amp();

    static const std::vector<AmpModelDesc>& models();
    static const std::vector<ParamDesc>& paramDescs();

    void prepare(double sampleRate, int maxBlock);
    void reset();
    /// In-place mono processing on the audio thread.
    void process(float* x, int n);

    std::atomic<float> params[kNumParams];
    std::atomic<int> model{0};

private:
    struct Voicing;
    static const Voicing& voicing(int model);
    void applyModel(int m);
    void updateCoefficients(bool force);

    double sr_ = 48000.0, osr_ = 192000.0;
    int current_ = -1;
    bool fadeIn_ = false;
    Oversampler os_;

    Biquad inHp_, prePeak_, bright_;
    OnePole coupling_[kMaxStages], interLp_[kMaxStages];
    ToneStack stack_;
    Biquad presence_, depth_, postLp_, postHp_;
    EnvFollower sagEnv_;
    Smoother gainS_, masterS_, brightS_;
    float stackMakeup_ = 1.0f;
    float last_[kNumParams];
    std::vector<float> scratch_;
};

}  // namespace bybobylab
