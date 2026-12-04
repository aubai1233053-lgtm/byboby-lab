// Byboby-lab - gain pedals: Distortion (hard clip), Overdrive (soft asymmetric clip with mid focus), Fuzz.
// All three sum the input to mono (guitar pedals are mono devices), clip inside a 4x oversampled
// section and write the result to both channels.
#include "../../core/Dsp.h"
#include "../../core/Oversampler.h"
#include "EffectsInternal.h"

namespace bybobylab::fx {
namespace {

/// Shared plumbing: mono sum, oversampling buffers, smoothed output/blend.
class DriveBase : public Effect {
public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        os_.prepare(2, ctx.maxBlock);
        dry_.assign(size_t(ctx.maxBlock), 0.0f);
        wet_.assign(size_t(ctx.maxBlock), 0.0f);
        gainS_.setTime(15.0f, sr_ * 4.0f);
        levelS_.setTime(15.0f, sr_);
        blendS_.setTime(15.0f, sr_);
        prepared_ = false;
        setup();
    }
    void reset() override {
        os_.reset();
        setup();
    }

protected:
    virtual void setup() = 0;

    void mixOut(float* l, float* r, int n, float level, float blend) {
        if (!prepared_) {
            levelS_.snap(level);
            blendS_.snap(blend);
            prepared_ = true;
        }
        for (int i = 0; i < n; ++i) {
            const float lv = levelS_.next(level), bl = blendS_.next(blend);
            const float y = dry_[size_t(i)] * (1.0f - bl) + wet_[size_t(i)] * bl * lv;
            l[i] = r[i] = y;
        }
    }

    float sr_ = 48000.0f;
    Oversampler os_;
    std::vector<float> dry_, wet_;
    Smoother gainS_, levelS_, blendS_;
    bool prepared_ = false;
};

// ---------------------------------------------------------------------------------------------
class Distortion final : public DriveBase {
    enum { kDrive, kTone, kLevel, kBlend };
    Biquad hp_, pre_, tone_, post_;

    void setup() override {
        hp_.reset();
        pre_.reset();
        tone_.reset();
        post_.reset();
        hp_.setHighpass(70.0, 0.707, sr_);
        pre_.setHighShelf(1200.0, 0.707, 6.0, sr_);  // pre-emphasis keeps the low end tight
        post_.setHighShelf(1200.0, 0.707, -5.0, sr_);
    }

public:
    void process(float* l, float* r, int n) override {
        const float drive = p(kDrive), tone = p(kTone);
        const float gain = dbToLin(6.0f + drive * 4.4f);
        const float level = (p(kLevel) * 0.1f) * (p(kLevel) * 0.1f);
        tone_.setLowpass(900.0 * std::pow(10.0, tone * 0.1), 0.707, sr_);  // 0.9 kHz .. 9 kHz
        for (int i = 0; i < n; ++i) {
            const float m = 0.5f * (l[i] + r[i]);
            dry_[size_t(i)] = m;
            wet_[size_t(i)] = pre_.process(hp_.process(m));
        }
        float* u = os_.up(wet_.data(), n);
        const int nu = n * os_.factor();
        for (int i = 0; i < nu; ++i) {
            const float v = u[i] * gainS_.next(gain);
            const float v2 = v * v;
            u[i] = v / std::sqrt(std::sqrt(1.0f + v2 * v2));  // hard knee, bounded to +/-1
        }
        os_.down(wet_.data(), n);
        for (int i = 0; i < n; ++i) wet_[size_t(i)] = tone_.process(post_.process(wet_[size_t(i)]));
        mixOut(l, r, n, level, p(kBlend) * 0.01f);
    }
};

// ---------------------------------------------------------------------------------------------
class Overdrive final : public DriveBase {
    enum { kDrive, kTone, kLevel, kBlend };
    Biquad hp_, focus_, tone_;
    OnePole lowKeep_;

    void setup() override {
        hp_.reset();
        focus_.reset();
        tone_.reset();
        lowKeep_.reset();
        hp_.setHighpass(40.0, 0.707, sr_);
        focus_.setHighpass(560.0, 0.5, sr_);  // only the mids and highs are driven hard
        lowKeep_.setCutoff(560.0f, sr_);
    }

public:
    void process(float* l, float* r, int n) override {
        const float drive = p(kDrive), tone = p(kTone);
        const float gain = dbToLin(8.0f + drive * 4.0f);
        const float level = (p(kLevel) * 0.1f) * (p(kLevel) * 0.1f) * 1.2f;
        tone_.setLowpass(700.0 * std::pow(8.5, tone * 0.1), 0.707, sr_);  // 0.7 kHz .. 6 kHz
        for (int i = 0; i < n; ++i) {
            const float m = hp_.process(0.5f * (l[i] + r[i]));
            dry_[size_t(i)] = m;
            wet_[size_t(i)] = focus_.process(m);
        }
        float* u = os_.up(wet_.data(), n);
        const int nu = n * os_.factor();
        for (int i = 0; i < nu; ++i) {
            const float v = u[i] * gainS_.next(gain);
            // asymmetric soft clip: the negative half saturates a little earlier (even harmonics)
            u[i] = v >= 0.0f ? fastTanh(v) : fastTanh(v * 1.35f) * (1.0f / 1.35f);
        }
        os_.down(wet_.data(), n);
        for (int i = 0; i < n; ++i) {
            // the un-driven lows are added back, as in a non-inverting op-amp clipper
            const float low = lowKeep_.lp(dry_[size_t(i)]);
            wet_[size_t(i)] = tone_.process(wet_[size_t(i)] + low * 0.9f);
        }
        mixOut(l, r, n, level, p(kBlend) * 0.01f);
    }
};

// ---------------------------------------------------------------------------------------------
class Fuzz final : public DriveBase {
    enum { kFuzz, kTone, kOutput, kBlend };
    Biquad hp_, toneLp_, toneHp_, smooth_;
    DcBlocker dc_;
    EnvFollower env_;
    std::vector<float> bias_;

    void setup() override {
        hp_.reset();
        toneLp_.reset();
        toneHp_.reset();
        smooth_.reset();
        dc_.reset();
        env_.reset();
        hp_.setHighpass(30.0, 0.707, sr_);
        toneLp_.setLowpass(450.0, 0.707, sr_);
        toneHp_.setHighpass(1400.0, 0.707, sr_);
        smooth_.setLowpass(7500.0, 0.707, sr_);
        dc_.setCutoff(20.0f, sr_);
        env_.set(2.0f, 120.0f, sr_);
        bias_.assign(dry_.size(), 0.0f);
    }

public:
    void process(float* l, float* r, int n) override {
        const float fuzz = p(kFuzz), tone = p(kTone) * 0.1f;
        const float gain = dbToLin(18.0f + fuzz * 4.6f);
        const float level = (p(kOutput) * 0.1f) * (p(kOutput) * 0.1f) * 0.9f;
        for (int i = 0; i < n; ++i) {
            const float m = hp_.process(0.5f * (l[i] + r[i]));
            dry_[size_t(i)] = m;
            wet_[size_t(i)] = m;
            // a starved transistor: the operating point shifts with playing level
            bias_[size_t(i)] = 0.08f + 0.35f * std::min(1.0f, env_.process(m) * 4.0f);
        }
        float* u = os_.up(wet_.data(), n);
        const int f = os_.factor(), nu = n * f;
        for (int i = 0; i < nu; ++i) {
            const float b = bias_[size_t(i / f)];
            float v = u[i] * gainS_.next(gain) + b;
            v = v >= 0.0f ? fastTanh(v) : fastTanh(v * 2.5f) * 0.4f;  // strongly asymmetric
            v = fastTanh(v * 2.2f);                                   // second stage squares it up
            u[i] = v;
        }
        os_.down(wet_.data(), n);
        for (int i = 0; i < n; ++i) {
            const float x = dc_.process(wet_[size_t(i)]);
            // passive scoop-style tone control: crossfade between a low-pass and a high-pass branch
            const float lo = toneLp_.process(x), hi = toneHp_.process(x);
            wet_[size_t(i)] = smooth_.process(lo * (1.0f - tone) * 1.6f + hi * tone * 1.6f);
        }
        mixOut(l, r, n, level, p(kBlend) * 0.01f);
    }
};

template <class T>
std::unique_ptr<Effect> make() { return std::unique_ptr<Effect>(new T()); }

}  // namespace

Entry distortionEntry() {
    EffectDesc d{"distortion", "Distortion", "Drive", "#E0572B", "Hard-clipping distortion with tight low end", {}};
    d.params = {knob("drive", "Drive", 0, 10, 5.5f), knob("tone", "Tone", 0, 10, 5.5f), knob("level", "Level", 0, 10, 5.0f),
                knob("blend", "Blend", 0, 100, 100, "%")};
    return {d, &make<Distortion>};
}
Entry overdriveEntry() {
    EffectDesc d{"overdrive", "Overdrive", "Drive", "#3FA34D", "Smooth mid-focused soft clipping", {}};
    d.params = {knob("drive", "Drive", 0, 10, 4.5f), knob("tone", "Tone", 0, 10, 5.5f), knob("level", "Level", 0, 10, 6.0f),
                knob("blend", "Blend", 0, 100, 100, "%")};
    return {d, &make<Overdrive>};
}
Entry fuzzEntry() {
    EffectDesc d{"fuzz", "Fuzz", "Drive", "#B5479B", "Saturated, asymmetric two-stage fuzz", {}};
    d.params = {knob("fuzz", "Fuzz", 0, 10, 6.5f), knob("tone", "Tone", 0, 10, 5.0f), knob("output", "Output", 0, 10, 5.0f),
                knob("blend", "Blend", 0, 100, 100, "%")};
    return {d, &make<Fuzz>};
}

}  // namespace bybobylab::fx
