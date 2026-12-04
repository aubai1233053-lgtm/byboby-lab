// Byboby-lab - dynamics: Compressor, Sustainer, Noise Gate, Limiter. All stereo-linked.
#include "../../core/Dsp.h"
#include "EffectsInternal.h"

namespace bybobylab::fx {
namespace {

inline float coefFor(float ms, float sr) { return 1.0f - std::exp(-1.0f / (std::max(ms, 0.01f) * 0.001f * sr)); }

// ---------------------------------------------------------------------------------------------
/// Feed-forward log-domain compressor with a soft knee.
class Compressor final : public Effect {
    enum { kThreshold, kRatio, kAttack, kRelease, kKnee, kMakeup };
    float sr_ = 48000.0f, gr_ = 0.0f;
    Smoother makeupS_;

public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        makeupS_.setTime(20.0f, sr_);
        makeupS_.snap(dbToLin(p(kMakeup)));
        gr_ = 0.0f;
    }
    void reset() override { gr_ = 0.0f; }

    void process(float* l, float* r, int n) override {
        const float thr = p(kThreshold), slope = 1.0f / std::max(1.0f, p(kRatio)) - 1.0f;
        const float knee = std::max(0.01f, p(kKnee));
        const float att = coefFor(p(kAttack), sr_), rel = coefFor(p(kRelease), sr_);
        const float makeup = dbToLin(p(kMakeup));
        for (int i = 0; i < n; ++i) {
            const float level = linToDb(std::max(std::fabs(l[i]), std::fabs(r[i])));
            const float over = level - thr;
            float target;
            if (2.0f * over < -knee) target = 0.0f;
            else if (2.0f * std::fabs(over) <= knee) target = slope * (over + knee * 0.5f) * (over + knee * 0.5f) / (2.0f * knee);
            else target = slope * over;
            gr_ += (target < gr_ ? att : rel) * (target - gr_);  // gr_ is negative dB
            const float g = dbToLin(gr_) * makeupS_.next(makeup);
            l[i] *= g;
            r[i] *= g;
        }
    }
};

// ---------------------------------------------------------------------------------------------
/// Sustainer: an automatic gain rider. It follows the envelope of the note and raises the gain as
/// the string decays, holding the level near a fixed target until the note falls below the
/// sensitivity floor (where the boost is released so that noise is not dragged up).
class Sustainer final : public Effect {
    enum { kSustain, kSensitivity, kAttack, kRelease, kOutput };
    float sr_ = 48000.0f, gain_ = 1.0f;
    EnvFollower env_;
    Smoother outS_;

public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        env_.set(1.0f, 60.0f, sr_);
        outS_.setTime(20.0f, sr_);
        outS_.snap(dbToLin(p(kOutput)));
        gain_ = 1.0f;
    }
    void reset() override {
        env_.reset();
        gain_ = 1.0f;
    }

    void process(float* l, float* r, int n) override {
        const float maxGain = dbToLin(p(kSustain) * 3.6f);  // 0..36 dB of available boost
        const float floorLin = dbToLin(-36.0f - p(kSensitivity) * 4.2f);  // sens 0 -> -36 dB, 10 -> -78 dB
        const float att = coefFor(p(kAttack), sr_), rel = coefFor(p(kRelease), sr_);
        const float out = dbToLin(p(kOutput));
        const float target = 0.18f;  // about -15 dBFS peak
        for (int i = 0; i < n; ++i) {
            const float e = env_.process(std::max(std::fabs(l[i]), std::fabs(r[i])));
            float want = clampv(target / std::max(e, 1.0e-6f), 0.25f, maxGain);
            if (e < floorLin) {
                // below the floor: fade the boost out proportionally so hiss is not amplified
                const float t = e / floorLin;
                want = 1.0f + (std::min(want, maxGain) - 1.0f) * t * t;
            }
            gain_ += (want < gain_ ? att : rel) * (want - gain_);
            const float g = gain_ * outS_.next(out);
            // gentle saturation as a safety net for the first transient of a note
            l[i] = fastTanh(l[i] * g * 0.9f) * (1.0f / 0.9f);
            r[i] = fastTanh(r[i] * g * 0.9f) * (1.0f / 0.9f);
        }
    }
};

// ---------------------------------------------------------------------------------------------
class NoiseGate final : public Effect {
    enum { kThreshold, kAttack, kRelease, kHold, kRange };
    float sr_ = 48000.0f, gain_ = 1.0f;
    int holdLeft_ = 0;
    bool open_ = false;
    EnvFollower env_;

public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        env_.set(0.3f, 25.0f, sr_);
        reset();
    }
    void reset() override {
        env_.reset();
        gain_ = 1.0f;
        holdLeft_ = 0;
        open_ = false;
    }

    void process(float* l, float* r, int n) override {
        const float openAt = dbToLin(p(kThreshold));
        const float closeAt = openAt * 0.71f;  // 3 dB of hysteresis prevents chatter
        const float att = coefFor(p(kAttack), sr_), rel = coefFor(p(kRelease), sr_);
        const int hold = int(p(kHold) * 0.001f * sr_);
        const float floorGain = dbToLin(p(kRange));
        for (int i = 0; i < n; ++i) {
            const float e = env_.process(std::max(std::fabs(l[i]), std::fabs(r[i])));
            if (e >= openAt) {
                open_ = true;
                holdLeft_ = hold;
            } else if (e < closeAt && open_) {
                if (holdLeft_ > 0) --holdLeft_;
                else open_ = false;
            }
            const float target = open_ ? 1.0f : floorGain;
            gain_ += (target > gain_ ? att : rel) * (target - gain_);
            l[i] *= gain_;
            r[i] *= gain_;
        }
    }
};

// ---------------------------------------------------------------------------------------------
/// Zero-latency peak limiter: instant attack on the gain computer plus a hard ceiling clamp.
class Limiter final : public Effect {
    enum { kThreshold, kCeiling, kRelease };
    float sr_ = 48000.0f, env_ = 0.0f;
    Smoother makeS_;

public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        makeS_.setTime(20.0f, sr_);
        makeS_.snap(1.0f);
        env_ = 0.0f;
    }
    void reset() override { env_ = 0.0f; }

    void process(float* l, float* r, int n) override {
        const float thr = dbToLin(p(kThreshold)), ceil = dbToLin(p(kCeiling));
        const float rel = coefFor(p(kRelease), sr_);
        const float make = ceil / thr;  // signal at threshold lands exactly on the ceiling
        for (int i = 0; i < n; ++i) {
            const float pk = std::max(std::fabs(l[i]), std::fabs(r[i]));
            if (pk > env_) env_ = pk;
            else env_ += rel * (pk - env_);
            const float g = (env_ > thr ? thr / env_ : 1.0f) * makeS_.next(make);
            l[i] = clampv(l[i] * g, -ceil, ceil);
            r[i] = clampv(r[i] * g, -ceil, ceil);
        }
    }
};

template <class T>
std::unique_ptr<Effect> make() { return std::unique_ptr<Effect>(new T()); }

}  // namespace

Entry compressorEntry() {
    EffectDesc d{"compressor", "Compressor", "Dynamics", "#2E7FD9", "Soft-knee feed-forward compressor", {}};
    d.params = {knob("threshold", "Threshold", -60, 0, -22, "dB"), knob("ratio", "Ratio", 1, 20, 4, ":1", 0.5f),
                knob("attack", "Attack", 0.1f, 100, 8, "ms", 0.4f), knob("release", "Release", 10, 1000, 160, "ms", 0.4f),
                knob("knee", "Knee", 0, 24, 6, "dB"),              knob("makeup", "Makeup", 0, 24, 5, "dB")};
    return {d, &make<Compressor>};
}
Entry sustainerEntry() {
    EffectDesc d{"sustainer", "Sustainer", "Dynamics", "#D9A72E", "Gain-riding sustain for long, even notes", {}};
    d.params = {knob("sustain", "Sustain", 0, 10, 6), knob("sensitivity", "Sensitivity", 0, 10, 5),
                knob("attack", "Attack", 0.5f, 50, 4, "ms", 0.5f), knob("release", "Release", 20, 1000, 250, "ms", 0.4f),
                knob("output", "Output", -24, 12, -3, "dB")};
    return {d, &make<Sustainer>};
}
Entry noiseGateEntry() {
    EffectDesc d{"noisegate", "Noise Gate", "Dynamics", "#7C8794", "Gate with hold and hysteresis", {}};
    d.params = {knob("threshold", "Threshold", -80, 0, -52, "dB"), knob("attack", "Attack", 0.1f, 50, 1, "ms", 0.5f),
                knob("release", "Release", 5, 1000, 120, "ms", 0.4f), knob("hold", "Hold", 0, 500, 40, "ms", 0.5f),
                knob("range", "Range", -80, 0, -70, "dB")};
    return {d, &make<NoiseGate>};
}
Entry limiterEntry() {
    EffectDesc d{"limiter", "Limiter", "Dynamics", "#C0392B", "Zero-latency peak limiter", {}};
    d.params = {knob("threshold", "Threshold", -30, 0, -6, "dB"), knob("ceiling", "Ceiling", -12, 0, -1, "dB"),
                knob("release", "Release", 5, 1000, 80, "ms", 0.4f)};
    return {d, &make<Limiter>};
}

}  // namespace bybobylab::fx
