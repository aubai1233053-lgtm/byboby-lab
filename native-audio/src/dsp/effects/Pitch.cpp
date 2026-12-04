// Byboby-lab - pitch effects: Pitch Shifter (correlation-spliced dual-tap delay-line shifter) and Octaver
// (analog-style: flip-flop divider for the octave below, full-wave rectifier for the octave above).
#include "../../core/Dsp.h"
#include "EffectsInternal.h"

namespace bybobylab::fx {
namespace {

// ---------------------------------------------------------------------------------------------
/// Two read taps sweep through a delay line at a rate that resamples the signal by the pitch
/// ratio. Each tap is Hann-windowed over its sweep and the two windows always sum to one.
/// When a tap starts a new sweep it does not simply jump back by a fixed distance: it searches
/// a short range of start positions for the one whose waveform lines up best with what the other
/// tap is currently playing (normalised cross-correlation). The crossfade between the taps is then
/// phase-coherent, which removes most of the tremolo and detuning that plain delay-line shifters
/// produce. Larger windows follow low notes more smoothly at the cost of latency - that is the
/// trade-off the Tracking control selects.
class PitchShifter final : public Effect {
    enum { kSemitones, kFine, kMix, kTracking };
    struct Tap {
        float delay = 64.0f;
        float phase = 0.0f;
    };
    float sr_ = 48000.0f;
    DelayLine dl_;
    Tap tap_[2];
    Smoother mixS_;
    Biquad lp_;

    /// Picks the start delay in [lo, lo + range] that best matches the signal at `reference`.
    float findSplice(float reference, float lo, int range, int span) const {
        const int ref = int(reference);
        float best = -1.0e30f, bestDelay = lo;
        for (int c = 0; c <= range; c += 2) {
            const int d = int(lo) + c;
            float corr = 0.0f, energy = 1.0e-9f;
            for (int k = 0; k < span; k += 2) {
                const float a = dl_.read(ref + k), b = dl_.read(d + k);
                corr += a * b;
                energy += b * b;
            }
            const float score = corr / std::sqrt(energy);
            if (score > best) {
                best = score;
                bestDelay = float(d);
            }
        }
        return bestDelay;
    }

public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        dl_.resize(int(sr_ * 0.25f));
        mixS_.setTime(20.0f, sr_);
        mixS_.snap(p(kMix) * 0.01f);
        lp_.setLowpass(std::min(9500.0, ctx.sampleRate * 0.4), 0.707, sr_);
        reset();
    }
    void reset() override {
        dl_.clear();
        lp_.reset();
        tap_[0].phase = 0.0f;
        tap_[1].phase = 0.5f;
        tap_[0].delay = tap_[1].delay = 64.0f;
    }

    void process(float* l, float* r, int n) override {
        const float semis = std::round(p(kSemitones)) + p(kFine) * 0.01f;
        const float ratio = std::pow(2.0f, semis / 12.0f);
        static const float windowMs[3] = {24.0f, 44.0f, 76.0f};
        static const float searchMs[3] = {6.0f, 11.0f, 14.0f};
        const int quality = clampv(int(p(kTracking) + 0.5f), 0, 2);
        const float win = windowMs[quality] * 0.001f * sr_;
        const int range = int(searchMs[quality] * 0.001f * sr_);
        const int span = int(0.006f * sr_);
        const float rate = 1.0f - ratio;  // change of delay per sample
        const float phaseInc = std::fabs(rate) / win;
        const float lo = rate < 0.0f ? win + 4.0f : 4.0f;  // shifting up consumes delay, so start far back
        const float maxDelay = float(dl_.capacity() - span - 8);
        const float mix = p(kMix) * 0.01f;

        for (int i = 0; i < n; ++i) {
            const float m = 0.5f * (l[i] + r[i]);
            dl_.write(m);
            float wet = 0.0f;
            if (std::fabs(rate) < 1.0e-5f) {
                wet = dl_.read(int(lo) + 1);  // unison: a single fixed tap, no comb filtering
            } else {
                for (int t = 0; t < 2; ++t) {
                    Tap& tap = tap_[t];
                    tap.phase += phaseInc;
                    if (tap.phase >= 1.0f) {
                        tap.phase -= 1.0f;
                        tap.delay = findSplice(clampv(tap_[1 - t].delay, 4.0f, maxDelay), lo, range, span);
                    }
                    tap.delay = clampv(tap.delay + rate, 3.0f, maxDelay);
                    const float g = 0.5f - 0.5f * std::cos(kTwoPiF * tap.phase);
                    wet += g * dl_.readCubic(tap.delay);
                }
            }
            wet = lp_.process(wet);
            const float mx = mixS_.next(mix);
            l[i] = r[i] = m + mx * (wet - m);
        }
    }
};

// ---------------------------------------------------------------------------------------------
class Octaver final : public Effect {
    enum { kUp, kDown, kMix, kLevel };
    float sr_ = 48000.0f, flip_ = 1.0f;
    bool high_ = false;
    Biquad track_, subLp1_, subLp2_, upHp_, upLp_;
    DcBlocker upDc_;
    EnvFollower env_;
    Smoother upS_, downS_, mixS_, levelS_;

public:
    void prepare(const ProcessContext& ctx) override {
        sr_ = float(ctx.sampleRate);
        track_.setLowpass(380.0, 0.707, sr_);
        subLp1_.setLowpass(260.0, 0.707, sr_);
        subLp2_.setLowpass(420.0, 0.707, sr_);
        upHp_.setHighpass(180.0, 0.707, sr_);
        upLp_.setLowpass(4200.0, 0.707, sr_);
        upDc_.setCutoff(60.0f, sr_);
        env_.set(3.0f, 90.0f, sr_);
        for (Smoother* s : {&upS_, &downS_, &mixS_, &levelS_}) s->setTime(20.0f, sr_);
        upS_.snap(p(kUp) * 0.01f);
        downS_.snap(p(kDown) * 0.01f);
        mixS_.snap(p(kMix) * 0.01f);
        levelS_.snap(dbToLin(p(kLevel)));
        reset();
    }
    void reset() override {
        for (Biquad* b : {&track_, &subLp1_, &subLp2_, &upHp_, &upLp_}) b->reset();
        upDc_.reset();
        env_.reset();
        flip_ = 1.0f;
        high_ = false;
    }

    void process(float* l, float* r, int n) override {
        const float up = p(kUp) * 0.01f, down = p(kDown) * 0.01f, mix = p(kMix) * 0.01f, level = dbToLin(p(kLevel));
        for (int i = 0; i < n; ++i) {
            const float m = 0.5f * (l[i] + r[i]);

            // octave down: isolate the fundamental, divide its zero crossings by two with a flip-flop
            // and use the resulting half-rate square to invert every other cycle of the signal
            const float t = track_.process(m);
            const float th = env_.process(t) * 0.3f + 1.0e-5f;
            if (!high_ && t > th) {
                high_ = true;
                flip_ = -flip_;
            } else if (high_ && t < -th) {
                high_ = false;
            }
            const float sub = subLp2_.process(subLp1_.process(t * flip_)) * 2.6f;

            // octave up: full-wave rectification doubles the fundamental
            const float rect = std::fabs(upHp_.process(m));
            const float oct = upLp_.process(upDc_.process(rect)) * 1.8f;

            const float wet = sub * downS_.next(down) + oct * upS_.next(up);
            const float mx = mixS_.next(mix);
            const float y = (m * (1.0f - 0.5f * mx) + wet * mx) * levelS_.next(level);
            l[i] = r[i] = y;
        }
    }
};

template <class T>
std::unique_ptr<Effect> make() { return std::unique_ptr<Effect>(new T()); }

}  // namespace

Entry pitchShifterEntry() {
    EffectDesc d{"pitchshifter", "Pitch Shifter", "Pitch", "#D94F8A", "Polyphonic delay-line pitch shifter, +/- one octave", {}};
    d.params = {knob("semitones", "Semitones", -12, 12, 7, "st"), knob("fine", "Fine", -50, 50, 0, "ct"),
                knob("mix", "Mix", 0, 100, 50, "%"), choice("tracking", "Tracking", {"Fast", "Balanced", "Smooth"}, 1)};
    return {d, &make<PitchShifter>};
}
Entry octaverEntry() {
    EffectDesc d{"octaver", "Octaver", "Pitch", "#6B8E23", "Analog-style octave up and down (best on single notes)", {}};
    d.params = {knob("up", "Octave Up", 0, 100, 0, "%"), knob("down", "Octave Down", 0, 100, 70, "%"),
                knob("mix", "Mix", 0, 100, 70, "%"), knob("level", "Level", -24, 12, 0, "dB")};
    return {d, &make<Octaver>};
}

}  // namespace bybobylab::fx
