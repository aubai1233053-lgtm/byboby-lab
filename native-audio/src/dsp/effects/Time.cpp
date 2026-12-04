// Byboby-lab - time-based effects: stereo Delay (free or tempo-synced) and Reverb (Room / Hall / Spring / Ambient).
#include "../../core/Dsp.h"
#include "EffectsInternal.h"

namespace bybobylab::fx {
namespace {

// ---------------------------------------------------------------------------------------------
class Delay final : public Effect {
    enum { kTime, kFeedback, kMix, kWidth, kSync, kDivision };
    float sr_ = 48000.0f;
    const std::atomic<float>* bpm_ = nullptr;
    DelayLine dl_[2];
    OnePole lp_[2], hp_[2];
    Smoother timeS_, mixS_, fbS_;
    bool primed_ = false;

    float targetSamples() const {
        float seconds;
        if (p(kSync) > 0.5f) {
            static const float beats[6] = {1.0f, 0.75f, 0.5f, 1.0f / 3.0f, 0.25f, 2.0f};
            const float bpm = bpm_ ? clampv(bpm_->load(std::memory_order_relaxed), 30.0f, 300.0f) : 120.0f;
            seconds = 60.0f / bpm * beats[clampv(int(p(kDivision) + 0.5f), 0, 5)];
        } else {
            seconds = p(kTime) * 0.001f;
        }
        return clampv(seconds, 0.01f, 2.0f) * sr_;
    }

public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        bpm_ = ctx.bpm;
        for (int c = 0; c < 2; ++c) {
            dl_[c].resize(int(sr_ * 2.05f));
            lp_[c].setCutoff(5500.0f, sr_);
            hp_[c].setCutoff(110.0f, sr_);
            lp_[c].reset();
            hp_[c].reset();
        }
        timeS_.setTime(120.0f, sr_);
        mixS_.setTime(20.0f, sr_);
        fbS_.setTime(20.0f, sr_);
        primed_ = false;
    }
    void reset() override {
        for (auto& d : dl_) d.clear();
    }

    void process(float* l, float* r, int n) override {
        const float target = targetSamples();
        const float fb = clampv(p(kFeedback) * 0.01f, 0.0f, 0.95f), mix = p(kMix) * 0.01f, w = p(kWidth) * 0.01f;
        if (!primed_) {
            timeS_.snap(target);
            mixS_.snap(mix);
            fbS_.snap(fb);
            primed_ = true;
        }
        for (int i = 0; i < n; ++i) {
            const float t = timeS_.next(target), m = mixS_.next(mix), f = fbS_.next(fb);
            const float dL = dl_[0].readLinear(t), dR = dl_[1].readLinear(t);
            // feedback path is band-limited so repeats darken like tape and cannot build up rumble
            const float fL = hp_[0].hp(lp_[0].lp(dL)), fR = hp_[1].hp(lp_[1].lp(dR));
            const float mono = 0.5f * (l[i] + r[i]);
            // width 0: two independent delays; width 1: ping-pong (input enters left, repeats cross over)
            const float inL = l[i] * (1.0f - w) + mono * w * 1.4f;
            const float inR = r[i] * (1.0f - w);
            dl_[0].write(fastTanh(inL + f * ((1.0f - w) * fL + w * fR)));
            dl_[1].write(fastTanh(inR + f * ((1.0f - w) * fR + w * fL)));
            const float dry = std::min(1.0f, 2.0f * (1.0f - m)), wet = std::min(1.0f, 2.0f * m);
            l[i] = l[i] * dry + dL * wet;
            r[i] = r[i] * dry + dR * wet;
        }
    }
};

// ---------------------------------------------------------------------------------------------
/// Reverb. Room / Hall / Ambient use an 8-line feedback delay network with a Householder matrix,
/// input diffusion, in-loop damping and gentle modulation. Spring uses three dispersive loops
/// (all-pass chains inside the feedback path) which produce the characteristic chirp.
class Reverb final : public Effect {
    enum { kType, kSize, kDecay, kDamping, kWet, kDry, kPreDelay, kWidth };
    static constexpr int kLines = 8, kSprings = 3, kSpringAp = 14;

    float sr_ = 48000.0f;
    DelayLine pre_[2], line_[kLines], diff_[4], spring_[kSprings];
    OnePole damp_[kLines], springLp_[kSprings], springHp_[kSprings];
    float len_[kLines];   // smoothed line lengths in samples
    float apz_[kSprings][kSpringAp];
    float springFb_[kSprings];
    Lfo lfo_;
    Smoother wetS_, dryS_, preS_;
    bool primed_ = false;

    static const float* baseMs(int type) {
        static const float room[kLines] = {11.3f, 13.7f, 17.9f, 21.1f, 25.3f, 29.9f, 34.7f, 39.1f};
        static const float hall[kLines] = {31.1f, 37.3f, 43.7f, 50.3f, 58.9f, 67.1f, 76.3f, 85.7f};
        static const float amb[kLines] = {41.3f, 53.9f, 67.7f, 79.3f, 97.1f, 113.9f, 131.3f, 149.9f};
        return type == 0 ? room : (type == 3 ? amb : hall);
    }

    inline float diffuse(DelayLine& d, float x, int len, float g) {
        const float delayed = d.read(len);
        const float v = x - g * delayed;
        d.write(v);
        return delayed + g * v;
    }

public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        for (auto& d : pre_) d.resize(int(sr_ * 0.26f));
        for (auto& d : line_) d.resize(int(sr_ * 0.32f));
        for (auto& d : diff_) d.resize(int(sr_ * 0.02f));
        for (auto& d : spring_) d.resize(int(sr_ * 0.08f));
        for (int i = 0; i < kLines; ++i) len_[i] = 0.03f * sr_;
        lfo_.setRate(0.37f, sr_);
        wetS_.setTime(25.0f, sr_);
        dryS_.setTime(25.0f, sr_);
        preS_.setTime(60.0f, sr_);
        primed_ = false;
        reset();
    }
    void reset() override {
        for (auto& d : pre_) d.clear();
        for (auto& d : line_) d.clear();
        for (auto& d : diff_) d.clear();
        for (auto& d : spring_) d.clear();
        for (auto& d : damp_) d.reset();
        std::memset(apz_, 0, sizeof(apz_));
        std::memset(springFb_, 0, sizeof(springFb_));
    }

    void process(float* l, float* r, int n) override {
        const int type = clampv(int(p(kType) + 0.5f), 0, 3);
        const float size = p(kSize) * 0.01f, decay = std::max(0.1f, p(kDecay));
        const float damping = p(kDamping) * 0.01f, width = p(kWidth) * 0.01f;
        const float wet = p(kWet) * 0.01f, dry = p(kDry) * 0.01f;
        const float preTarget = 1.0f + p(kPreDelay) * 0.001f * sr_;
        if (!primed_) {
            wetS_.snap(wet);
            dryS_.snap(dry);
            preS_.snap(preTarget);
            primed_ = true;
        }
        if (type == 2) {
            processSpring(l, r, n, size, decay, damping, width, wet, dry, preTarget);
            return;
        }

        const float* base = baseMs(type);
        const float scale = (type == 0 ? 0.55f + 0.9f * size : 0.6f + 0.8f * size);
        float target[kLines], gain[kLines];
        for (int i = 0; i < kLines; ++i) {
            target[i] = std::min(base[i] * 0.001f * sr_ * scale, float(line_[i].capacity() - 64));
            gain[i] = std::pow(10.0f, -3.0f * target[i] / (decay * sr_));
            damp_[i].setCutoff(16000.0f * std::pow(0.1f, damping), sr_);  // 16 kHz .. 1.6 kHz
        }
        const float modDepth = (type == 3 ? 9.0f : (type == 1 ? 4.0f : 1.5f)) * sr_ / 48000.0f;
        const float dg = type == 3 ? 0.62f : 0.5f;
        const int dlen[4] = {int(0.0047f * sr_), int(0.0036f * sr_), int(0.0127f * sr_), int(0.0093f * sr_)};
        const float norm = 0.5f;  // 2 / kLines for the Householder reflection, folded with input scaling below

        for (int i = 0; i < n; ++i) {
            const float w = wetS_.next(wet), d = dryS_.next(dry), pd = preS_.next(preTarget);
            pre_[0].write(l[i]);
            pre_[1].write(r[i]);
            float inL = pre_[0].readLinear(pd), inR = pre_[1].readLinear(pd);
            inL = diffuse(diff_[0], inL, dlen[0], dg);
            inL = diffuse(diff_[2], inL, dlen[2], dg);
            inR = diffuse(diff_[1], inR, dlen[1], dg);
            inR = diffuse(diff_[3], inR, dlen[3], dg);

            float y[kLines], sum = 0.0f;
            for (int k = 0; k < kLines; ++k) {
                len_[k] += 0.0008f * (target[k] - len_[k]);
                const float mod = modDepth * Lfo::sine(lfo_.phase + 0.125f * float(k));
                y[k] = line_[k].readLinear(len_[k] + mod + modDepth + 1.0f);
                sum += y[k];
            }
            sum *= norm * 0.5f;  // (2/N) * sum with N = 8
            for (int k = 0; k < kLines; ++k) {
                const float v = damp_[k].lp(y[k] - sum) * gain[k];
                line_[k].write(v + ((k & 1) ? inR : inL) * 0.5f);
            }
            lfo_.advance();

            float wl = y[0] - y[2] + y[4] - y[6], wr = y[1] - y[3] + y[5] - y[7];
            const float mid = 0.5f * (wl + wr), side = 0.5f * (wl - wr) * width;
            wl = (mid + side) * 0.5f;
            wr = (mid - side) * 0.5f;
            l[i] = l[i] * d + wl * w;
            r[i] = r[i] * d + wr * w;
        }
    }

private:
    void processSpring(float* l, float* r, int n, float size, float decay, float damping, float width, float wet,
                       float dry, float preTarget) {
        static const float ms[kSprings] = {33.1f, 41.7f, 51.9f};
        static const float coef[kSprings] = {0.62f, 0.66f, 0.58f};
        float len[kSprings], gain[kSprings];
        for (int s = 0; s < kSprings; ++s) {
            len[s] = std::min(ms[s] * 0.001f * sr_ * (0.7f + 0.6f * size), float(spring_[s].capacity() - 8));
            // the all-pass chain adds roughly one sample of delay per stage near DC
            gain[s] = std::pow(10.0f, -3.0f * (len[s] + kSpringAp) / (std::min(decay, 6.0f) * sr_));
            springLp_[s].setCutoff(5200.0f * std::pow(0.35f, damping), sr_);
            springHp_[s].setCutoff(110.0f, sr_);
        }
        for (int i = 0; i < n; ++i) {
            const float w = wetS_.next(wet), d = dryS_.next(dry), pd = preS_.next(preTarget);
            pre_[0].write(0.5f * (l[i] + r[i]));
            const float in = pre_[0].readLinear(pd);
            float out[kSprings];
            for (int s = 0; s < kSprings; ++s) {
                float v = in * 0.6f + springFb_[s] * gain[s];
                for (int a = 0; a < kSpringAp; ++a) {  // dispersion: highs arrive later than lows
                    const float y = coef[s] * v + apz_[s][a];
                    apz_[s][a] = v - coef[s] * y;
                    v = y;
                }
                v = springHp_[s].hp(springLp_[s].lp(v));
                spring_[s].write(v);
                out[s] = spring_[s].readLinear(len[s]);
                springFb_[s] = -out[s];
            }
            const float mid = 0.5f * (out[0] + out[1]) + 0.7f * out[2], side = 0.5f * (out[0] - out[1]) * width;
            l[i] = l[i] * d + (mid + side) * w * 0.9f;
            r[i] = r[i] * d + (mid - side) * w * 0.9f;
        }
    }
};

template <class T>
std::unique_ptr<Effect> make() { return std::unique_ptr<Effect>(new T()); }

}  // namespace

Entry delayEntry() {
    EffectDesc d{"delay", "Delay", "Time", "#3D6FE0", "Stereo delay with ping-pong width and tempo sync", {}};
    d.params = {knob("time", "Time", 20, 2000, 380, "ms", 0.5f), knob("feedback", "Feedback", 0, 95, 35, "%"),
                knob("mix", "Mix", 0, 100, 28, "%"), knob("width", "Stereo Width", 0, 100, 60, "%"),
                toggle("sync", "Sync", false),
                choice("division", "Division", {"1/4", "1/8 dot", "1/8", "1/8 trip", "1/16", "1/2"}, 1)};
    return {d, &make<Delay>};
}
Entry reverbEntry() {
    EffectDesc d{"reverb", "Reverb", "Time", "#4A8FB8", "Room, Hall, Spring and Ambient algorithms", {}};
    d.params = {choice("type", "Type", {"Room", "Hall", "Spring", "Ambient"}, 1), knob("size", "Room Size", 0, 100, 55, "%"),
                knob("decay", "Decay", 0.2f, 12, 2.2f, "s", 0.5f), knob("damping", "Damping", 0, 100, 45, "%"),
                knob("wet", "Wet", 0, 100, 28, "%"), knob("dry", "Dry", 0, 100, 100, "%"),
                knob("predelay", "Pre-delay", 0, 200, 18, "ms", 0.6f), knob("width", "Width", 0, 100, 100, "%")};
    return {d, &make<Reverb>};
}

}  // namespace bybobylab::fx
