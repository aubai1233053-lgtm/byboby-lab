// Byboby-lab - modulation effects: Chorus, Flanger, Phaser, Tremolo.
#include "../../core/Dsp.h"
#include "EffectsInternal.h"

namespace bybobylab::fx {
namespace {

// ---------------------------------------------------------------------------------------------
class Chorus final : public Effect {
    enum { kRate, kDepth, kMix, kWidth };
    float sr_ = 48000.0f;
    DelayLine dl_[2];
    Lfo lfo_;
    Smoother mixS_, depthS_;

public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        for (auto& d : dl_) d.resize(int(sr_ * 0.06f));
        mixS_.setTime(20.0f, sr_);
        depthS_.setTime(40.0f, sr_);
        mixS_.snap(p(kMix) * 0.01f);
        depthS_.snap(p(kDepth) * 0.01f);
    }
    void reset() override {
        for (auto& d : dl_) d.clear();
    }

    void process(float* l, float* r, int n) override {
        lfo_.setRate(p(kRate), sr_);
        const float mix = p(kMix) * 0.01f, depth = p(kDepth) * 0.01f, width = p(kWidth) * 0.01f;
        const float base = 0.012f * sr_, swing = 0.006f * sr_;
        for (int i = 0; i < n; ++i) {
            const float d = depthS_.next(depth), m = mixS_.next(mix);
            // two voices per side, the right pair offset in LFO phase by up to 90 degrees
            const float pl = lfo_.phase, pr = lfo_.phase + 0.25f * width;
            dl_[0].write(l[i]);
            dl_[1].write(r[i]);
            const float wl = 0.5f * (dl_[0].readCubic(base + swing * d * Lfo::sine(pl)) +
                                     dl_[0].readCubic(base * 1.35f + swing * d * Lfo::sine(pl + 0.37f)));
            const float wr = 0.5f * (dl_[1].readCubic(base + swing * d * Lfo::sine(pr)) +
                                     dl_[1].readCubic(base * 1.35f + swing * d * Lfo::sine(pr + 0.37f)));
            l[i] = l[i] * (1.0f - 0.5f * m) + wl * m;
            r[i] = r[i] * (1.0f - 0.5f * m) + wr * m;
            lfo_.advance();
        }
    }
};

// ---------------------------------------------------------------------------------------------
class Flanger final : public Effect {
    enum { kRate, kDepth, kFeedback, kManual, kMix };
    float sr_ = 48000.0f;
    DelayLine dl_[2];
    Lfo lfo_;
    float fb_[2] = {0.0f, 0.0f};
    Smoother manS_, mixS_;

public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        for (auto& d : dl_) d.resize(int(sr_ * 0.03f));
        manS_.setTime(40.0f, sr_);
        mixS_.setTime(20.0f, sr_);
        manS_.snap(p(kManual) * 0.01f);
        mixS_.snap(p(kMix) * 0.01f);
        fb_[0] = fb_[1] = 0.0f;
    }
    void reset() override {
        for (auto& d : dl_) d.clear();
        fb_[0] = fb_[1] = 0.0f;
    }

    void process(float* l, float* r, int n) override {
        lfo_.setRate(p(kRate), sr_);
        const float depth = p(kDepth) * 0.01f, fb = clampv(p(kFeedback) * 0.01f, -0.95f, 0.95f);
        const float manual = p(kManual) * 0.01f, mix = p(kMix) * 0.01f;
        const float minD = 0.0003f * sr_, range = 0.0068f * sr_;
        for (int i = 0; i < n; ++i) {
            const float man = manS_.next(manual), m = mixS_.next(mix);
            for (int c = 0; c < 2; ++c) {
                float* x = c == 0 ? l : r;
                const float lfo = 0.5f + 0.5f * Lfo::triangle(lfo_.phase + (c ? 0.12f : 0.0f));
                // manual sets the centre of the sweep, depth how far the LFO moves around it
                const float pos = clampv(man * (1.0f - depth) + lfo * depth, 0.0f, 1.0f);
                const float d = minD + range * pos * pos;
                dl_[c].write(x[i] + fastTanh(fb_[c]) * fb);
                const float w = dl_[c].readCubic(d + 1.0f);
                fb_[c] = w;
                x[i] = x[i] * (1.0f - 0.5f * m) + w * m;
            }
            lfo_.advance();
        }
    }
};

// ---------------------------------------------------------------------------------------------
class Phaser final : public Effect {
    enum { kRate, kDepth, kFeedback, kStages, kMix };
    static constexpr int kMaxStages = 12;
    float sr_ = 48000.0f;
    float z_[2][kMaxStages];
    float fb_[2] = {0.0f, 0.0f};
    Lfo lfo_;
    Smoother mixS_;

public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        mixS_.setTime(20.0f, sr_);
        mixS_.snap(p(kMix) * 0.01f);
        reset();
    }
    void reset() override {
        std::memset(z_, 0, sizeof(z_));
        fb_[0] = fb_[1] = 0.0f;
    }

    void process(float* l, float* r, int n) override {
        lfo_.setRate(p(kRate), sr_);
        const float depth = p(kDepth) * 0.01f, fb = clampv(p(kFeedback) * 0.01f, 0.0f, 0.93f), mix = p(kMix) * 0.01f;
        const int stages = clampv(2 + 2 * int(p(kStages) + 0.5f), 2, kMaxStages);
        for (int i = 0; i < n; ++i) {
            const float m = mixS_.next(mix);
            for (int c = 0; c < 2; ++c) {
                float* x = c == 0 ? l : r;
                const float lfo = 0.5f + 0.5f * Lfo::sine(lfo_.phase + (c ? 0.08f : 0.0f));
                // exponential sweep of the all-pass corner between 220 Hz and ~3.5 kHz
                const float hz = 220.0f * std::pow(16.0f, 0.5f + depth * (lfo - 0.5f));
                const float t = std::tan(kPiF * std::min(hz, sr_ * 0.45f) / sr_);
                const float a = (t - 1.0f) / (t + 1.0f);
                float v = x[i] + fb_[c] * fb;
                for (int s = 0; s < stages; ++s) {
                    const float y = a * v + z_[c][s];
                    z_[c][s] = v - a * y;
                    v = y;
                }
                fb_[c] = fastTanh(v);
                x[i] = x[i] * (1.0f - 0.5f * m) + v * 0.5f * m;  // equal sum gives the deepest notches
            }
            lfo_.advance();
        }
    }
};

// ---------------------------------------------------------------------------------------------
class Tremolo final : public Effect {
    enum { kRate, kDepth, kWaveform };
    float sr_ = 48000.0f;
    Lfo lfo_;
    OnePole edge_;
    Smoother depthS_;

public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        edge_.setCutoff(180.0f, sr_);  // rounds the square wave so it does not click
        depthS_.setTime(30.0f, sr_);
        depthS_.snap(p(kDepth) * 0.01f);
    }

    void process(float* l, float* r, int n) override {
        lfo_.setRate(p(kRate), sr_);
        const float depth = p(kDepth) * 0.01f;
        const int wave = int(p(kWaveform) + 0.5f);
        for (int i = 0; i < n; ++i) {
            float w;  // 0..1
            switch (wave) {
                case 1: w = 0.5f + 0.5f * Lfo::triangle(lfo_.phase); break;
                case 2: w = edge_.lp(lfo_.phase < 0.5f ? 1.0f : 0.0f); break;
                default: w = 0.5f + 0.5f * Lfo::sine(lfo_.phase); break;
            }
            const float g = 1.0f - depthS_.next(depth) * (1.0f - w);
            l[i] *= g;
            r[i] *= g;
            lfo_.advance();
        }
    }
};

template <class T>
std::unique_ptr<Effect> make() { return std::unique_ptr<Effect>(new T()); }

}  // namespace

Entry chorusEntry() {
    EffectDesc d{"chorus", "Chorus", "Modulation", "#2FB5C9", "Stereo dual-voice chorus", {}};
    d.params = {knob("rate", "Rate", 0.05f, 8, 0.8f, "Hz", 0.5f), knob("depth", "Depth", 0, 100, 45, "%"),
                knob("mix", "Mix", 0, 100, 50, "%"), knob("width", "Width", 0, 100, 100, "%")};
    return {d, &make<Chorus>};
}
Entry flangerEntry() {
    EffectDesc d{"flanger", "Flanger", "Modulation", "#9B59D0", "Through-zero style comb sweep with feedback", {}};
    d.params = {knob("rate", "Rate", 0.02f, 10, 0.35f, "Hz", 0.4f), knob("depth", "Depth", 0, 100, 65, "%"),
                knob("feedback", "Feedback", -95, 95, 45, "%"), knob("manual", "Manual", 0, 100, 40, "%"),
                knob("mix", "Mix", 0, 100, 50, "%")};
    return {d, &make<Flanger>};
}
Entry phaserEntry() {
    EffectDesc d{"phaser", "Phaser", "Modulation", "#E08A2B", "All-pass phaser, 2 to 12 stages", {}};
    d.params = {knob("rate", "Rate", 0.02f, 10, 0.5f, "Hz", 0.4f), knob("depth", "Depth", 0, 100, 70, "%"),
                knob("feedback", "Feedback", 0, 93, 35, "%"),
                choice("stages", "Stages", {"2", "4", "6", "8", "10", "12"}, 1), knob("mix", "Mix", 0, 100, 100, "%")};
    return {d, &make<Phaser>};
}
Entry tremoloEntry() {
    EffectDesc d{"tremolo", "Tremolo", "Modulation", "#C9B42F", "Amplitude modulation: sine, triangle or square", {}};
    d.params = {knob("rate", "Rate", 0.1f, 20, 5, "Hz", 0.5f), knob("depth", "Depth", 0, 100, 60, "%"),
                choice("waveform", "Waveform", {"Sine", "Triangle", "Square"}, 0)};
    return {d, &make<Tremolo>};
}

}  // namespace bybobylab::fx
