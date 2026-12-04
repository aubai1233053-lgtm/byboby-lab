// Byboby-lab - filter effects: 4-band Parametric EQ and Wah (manual + envelope controlled).
#include "../../core/Dsp.h"
#include "EffectsInternal.h"

namespace bybobylab::fx {
namespace {

// ---------------------------------------------------------------------------------------------
class ParametricEq final : public Effect {
    static constexpr int kBands = 4;
    float sr_ = 48000.0f;
    Biquad f_[kBands][2];
    float lastF_[kBands], lastG_[kBands], lastQ_[kBands];
    float mix_[kBands];  // per-band enable crossfade

public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        for (int b = 0; b < kBands; ++b) {
            f_[b][0].reset();
            f_[b][1].reset();
            lastF_[b] = lastG_[b] = lastQ_[b] = -1.0f;
            mix_[b] = p(b * 4) > 0.5f ? 1.0f : 0.0f;
        }
    }
    void reset() override {
        for (auto& b : f_) {
            b[0].reset();
            b[1].reset();
        }
    }

    void process(float* l, float* r, int n) override {
        const float fade = 1.0f / (0.01f * sr_);
        for (int b = 0; b < kBands; ++b) {
            const bool on = p(b * 4) > 0.5f;
            const float hz = p(b * 4 + 1), g = p(b * 4 + 2), q = p(b * 4 + 3);
            if (!on && mix_[b] <= 0.0f) continue;
            if (hz != lastF_[b] || g != lastG_[b] || q != lastQ_[b]) {
                f_[b][0].setPeak(hz, q, g, sr_);
                f_[b][1].b0 = f_[b][0].b0;
                f_[b][1].b1 = f_[b][0].b1;
                f_[b][1].b2 = f_[b][0].b2;
                f_[b][1].a1 = f_[b][0].a1;
                f_[b][1].a2 = f_[b][0].a2;
                lastF_[b] = hz;
                lastG_[b] = g;
                lastQ_[b] = q;
            }
            const float target = on ? 1.0f : 0.0f;
            for (int i = 0; i < n; ++i) {
                if (mix_[b] < target) mix_[b] = std::min(target, mix_[b] + fade);
                else if (mix_[b] > target) mix_[b] = std::max(target, mix_[b] - fade);
                const float yl = f_[b][0].process(l[i]), yr = f_[b][1].process(r[i]);
                l[i] += mix_[b] * (yl - l[i]);
                r[i] += mix_[b] * (yr - r[i]);
            }
        }
    }
};

// ---------------------------------------------------------------------------------------------
/// Wah: a resonant band-pass swept by the manual position and, optionally, by the picking envelope.
class Wah final : public Effect {
    enum { kFrequency, kQ, kSensitivity, kPosition, kMix };
    float sr_ = 48000.0f;
    Svf svf_;
    EnvFollower env_;
    Smoother posS_;

public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        env_.set(4.0f, 180.0f, sr_);
        posS_.setTime(12.0f, sr_);
        posS_.snap(p(kPosition) * 0.01f);
        svf_.reset();
    }
    void reset() override {
        svf_.reset();
        env_.reset();
    }

    void process(float* l, float* r, int n) override {
        const float base = p(kFrequency), q = p(kQ), sens = p(kSensitivity) * 0.01f, mix = p(kMix) * 0.01f;
        const float pos = p(kPosition) * 0.01f;
        for (int i = 0; i < n; ++i) {
            const float m = 0.5f * (l[i] + r[i]);
            const float e = std::min(1.0f, env_.process(m) * 6.0f);
            const float sweep = clampv(posS_.next(pos) + e * sens, 0.0f, 1.0f);
            // 2.6 octaves of travel above the base frequency, like a pedal's potentiometer range
            const float hz = std::min(base * std::pow(2.0f, sweep * 2.6f), 6000.0f);
            if ((i & 7) == 0) svf_.set(hz, q, sr_);
            svf_.process(m);
            // band-pass with a little low-pass keeps body, as in an inductor wah
            const float wet = (svf_.bp * 1.8f + svf_.lp * 0.25f);
            const float y = m + mix * (wet - m);
            l[i] = r[i] = y;
        }
    }
};

template <class T>
std::unique_ptr<Effect> make() { return std::unique_ptr<Effect>(new T()); }

}  // namespace

Entry parametricEqEntry() {
    EffectDesc d{"parametriceq", "Parametric EQ", "Filter", "#5DA9A0", "Four fully parametric bands", {}};
    const float freqs[4] = {100.0f, 400.0f, 1600.0f, 6400.0f};
    for (int b = 0; b < 4; ++b) {
        const std::string n = std::to_string(b + 1);
        ParamDesc on = toggle(("band" + n + "_on").c_str(), ("Band " + n).c_str(), true);
        ParamDesc f = knob(("band" + n + "_freq").c_str(), ("Freq " + n).c_str(), 20, 20000, freqs[b], "Hz", 0.25f);
        ParamDesc g = knob(("band" + n + "_gain").c_str(), ("Gain " + n).c_str(), -18, 18, 0, "dB");
        ParamDesc q = knob(("band" + n + "_q").c_str(), ("Q " + n).c_str(), 0.2f, 10, 1.0f, "", 0.4f);
        d.params.push_back(on);
        d.params.push_back(f);
        d.params.push_back(g);
        d.params.push_back(q);
    }
    return {d, &make<ParametricEq>};
}
Entry wahEntry() {
    EffectDesc d{"wah", "Wah", "Filter", "#8E6BBF", "Resonant sweep: pedal position plus touch sensitivity", {}};
    d.params = {knob("frequency", "Frequency", 250, 900, 400, "Hz", 0.5f), knob("q", "Q", 1, 12, 5, "", 0.6f),
                knob("sensitivity", "Sensitivity", 0, 100, 0, "%"), knob("position", "Position", 0, 100, 35, "%"),
                knob("mix", "Mix", 0, 100, 100, "%")};
    return {d, &make<Wah>};
}

}  // namespace bybobylab::fx
