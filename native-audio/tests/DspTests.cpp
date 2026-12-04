// Byboby-lab - tests for the DSP layer: primitives, every effect, amplifier models, cabinet convolution, rigs.
#include <algorithm>
#include <cstdlib>
#include <random>

#include "TestFramework.h"
#include "TestUtil.h"
#include "core/Dsp.h"
#include "core/Fft.h"
#include "core/Oversampler.h"
#include "dsp/Amp.h"
#include "dsp/Cabinet.h"
#include "dsp/Effect.h"
#include "dsp/Rig.h"

using namespace bybobylab;
using namespace bybobylab::test;

namespace {

const double kSr = 48000.0;
const int kBlock = 256;

ProcessContext ctx() {
    ProcessContext c;
    c.sampleRate = kSr;
    c.maxBlock = 1024;
    return c;
}

/// Runs a mono signal through an effect in blocks; returns the left output.
std::vector<float> runFx(Effect& fx, const std::vector<float>& in, std::vector<float>* right = nullptr) {
    std::vector<float> l = in, r = in;
    for (size_t pos = 0; pos < in.size(); pos += kBlock) {
        const int n = int(std::min<size_t>(kBlock, in.size() - pos));
        fx.process(l.data() + pos, r.data() + pos, n);
    }
    if (right) *right = r;
    return l;
}

std::unique_ptr<Effect> make(const char* type) {
    auto fx = createEffect(type);
    if (fx) fx->prepare(ctx());
    return fx;
}

int paramIndex(const char* type, const char* id) {
    const EffectDesc* d = findEffectDesc(type);
    for (size_t i = 0; d && i < d->params.size(); ++i)
        if (d->params[i].id == id) return int(i);
    return -1;
}

void setParam(Effect& fx, const char* type, const char* id, float v) {
    const int i = paramIndex(type, id);
    CHECK_MSG(i >= 0, std::string("unknown param ") + type + "." + id);
    if (i >= 0) fx.params[i].store(v);
}

}  // namespace

BYBOBYLAB_TEST(fft_roundtrip_and_peak) {
    Fft fft(1024);
    std::vector<float> re(1024), im(1024, 0.0f), orig;
    for (int i = 0; i < 1024; ++i) re[size_t(i)] = std::sin(2.0f * kPiF * 32.0f * float(i) / 1024.0f);
    orig = re;
    fft.forward(re.data(), im.data());
    int best = 0;
    for (int i = 1; i < 512; ++i)
        if (std::hypot(re[size_t(i)], im[size_t(i)]) > std::hypot(re[size_t(best)], im[size_t(best)])) best = i;
    CHECK(best == 32);
    fft.inverse(re.data(), im.data());
    float err = 0.0f;
    for (int i = 0; i < 1024; ++i) err = std::max(err, std::fabs(re[size_t(i)] - orig[size_t(i)]));
    CHECK(err < 1.0e-4f);
}

BYBOBYLAB_TEST(oversampler_is_transparent_in_band) {
    for (int stages = 1; stages <= 3; ++stages) {
        Oversampler os;
        os.prepare(stages, 512);
        std::vector<float> in = sine(1000.0, 0.5f, 1.0, kSr), out(in.size());
        for (size_t pos = 0; pos + 512 <= in.size(); pos += 512) {
            os.up(in.data() + pos, 512);
            os.down(out.data() + pos, 512);
        }
        const float gain = rms(out, 4096, 40000) / rms(in, 4096, 40000);
        CHECK_NEAR(linToDb(gain), 0.0, 0.1);
    }
}

BYBOBYLAB_TEST(oversampler_rejects_images) {
    // a 15 kHz tone upsampled 4x must not carry its image at 33 kHz
    Oversampler os;
    os.prepare(2, 4096);
    std::vector<float> in = sine(15000.0, 0.5f, 4096.0 / kSr, kSr);
    float* up = os.up(in.data(), 4096);
    std::vector<float> hi(up + 8192, up + 16384);
    const float tone = magnitudeAt(hi, 15000.0, kSr * 4.0), image = magnitudeAt(hi, 33000.0, kSr * 4.0);
    CHECK(linToDb(image / tone) < -60.0f);
}

BYBOBYLAB_TEST(biquad_peak_gain) {
    Biquad b;
    b.setPeak(1000.0, 1.0, 12.0, kSr);
    CHECK_NEAR(linToDb(float(b.magnitudeAt(1000.0, kSr))), 12.0, 0.05);
    CHECK_NEAR(linToDb(float(b.magnitudeAt(50.0, kSr))), 0.0, 0.3);
    b.setLowpass(1000.0, 0.707, kSr);
    CHECK_NEAR(linToDb(float(b.magnitudeAt(1000.0, kSr))), -3.0, 0.1);
}

BYBOBYLAB_TEST(catalog_is_complete) {
    const char* required[] = {"distortion", "overdrive", "fuzz",    "reverb",     "delay",   "chorus",       "flanger", "phaser", "tremolo",
                              "compressor", "sustainer", "noisegate", "parametriceq", "wah",   "pitchshifter", "octaver", "limiter"};
    for (const char* t : required) {
        CHECK_MSG(findEffectDesc(t) != nullptr, t);
        CHECK_MSG(createEffect(t) != nullptr, t);
    }
    CHECK(createEffect("does-not-exist") == nullptr);
    for (const EffectDesc& d : effectCatalog()) {
        CHECK(int(d.params.size()) <= Effect::kMaxParams);
        for (const ParamDesc& p : d.params) {
            CHECK_MSG(p.min < p.max, d.type + "." + p.id);
            CHECK_MSG(p.def >= p.min && p.def <= p.max, d.type + "." + p.id);
        }
    }
}

BYBOBYLAB_TEST(every_effect_is_stable_at_any_setting) {
    std::mt19937 rng(42);
    std::vector<float> in = guitarLike(2.0, kSr);
    for (const EffectDesc& d : effectCatalog()) {
        for (int trial = 0; trial < 6; ++trial) {
            auto fx = make(d.type.c_str());
            for (size_t i = 0; i < d.params.size(); ++i) {
                const ParamDesc& p = d.params[i];
                float v = p.def;
                if (trial == 1) v = p.min;
                else if (trial == 2) v = p.max;
                else if (trial > 2) v = p.min + (p.max - p.min) * std::uniform_real_distribution<float>(0.0f, 1.0f)(rng);
                if (p.kind != ParamKind::Knob) v = std::round(v);
                fx->params[i].store(v);
            }
            std::vector<float> r;
            std::vector<float> l = runFx(*fx, in, &r);
            // hot input: full-scale square-ish signal must not blow anything up either
            std::vector<float> loud(4800);
            for (size_t i = 0; i < loud.size(); ++i) loud[i] = (i / 100) % 2 ? 1.0f : -1.0f;
            std::vector<float> l2 = runFx(*fx, loud);
            const float pk = std::max({peak(l), peak(r), peak(l2)});
            CHECK_MSG(allFinite(l) && allFinite(r) && allFinite(l2), d.type + " produced non-finite output, trial " + std::to_string(trial));
            // bounded, not quiet: +24 dB of make-up gain on a full-scale input is allowed to be loud
            CHECK_MSG(pk < 40.0f, d.type + " peak " + std::to_string(pk) + " trial " + std::to_string(trial));
        }
    }
}

BYBOBYLAB_TEST(effects_decay_to_silence) {
    // feedback paths (delay, reverb, flanger, phaser) must die away after the input stops
    for (const char* type : {"delay", "reverb", "flanger", "phaser", "chorus"}) {
        auto fx = make(type);
        const EffectDesc* d = findEffectDesc(type);
        for (size_t i = 0; i < d->params.size(); ++i) {
            if (d->params[i].id == "feedback") fx->params[i].store(d->params[i].max);
            if (d->params[i].id == "decay") fx->params[i].store(1.0f);
        }
        std::vector<float> in = guitarLike(1.0, kSr);
        in.resize(size_t(kSr * 40.0), 0.0f);
        std::vector<float> out = runFx(*fx, in);
        const float tailLevel = rms(out, out.size() - 4800, 4800);
        CHECK_MSG(tailLevel < 1.0e-3f, std::string(type) + " tail rms " + std::to_string(tailLevel));
    }
}

BYBOBYLAB_TEST(compressor_reduces_loud_signals) {
    auto fx = make("compressor");
    setParam(*fx, "compressor", "threshold", -30.0f);
    setParam(*fx, "compressor", "ratio", 8.0f);
    setParam(*fx, "compressor", "makeup", 0.0f);
    setParam(*fx, "compressor", "knee", 0.0f);
    std::vector<float> out = runFx(*fx, sine(440.0, 0.5f, 1.0, kSr));
    // -6 dBFS in, threshold -30, ratio 8: expected output near -30 + 24/8 = -27 dBFS
    CHECK_NEAR(linToDb(peak(out, 24000, 20000)), -27.0, 1.5);
    auto quiet = make("compressor");
    setParam(*quiet, "compressor", "makeup", 0.0f);
    std::vector<float> q = runFx(*quiet, sine(440.0, 0.01f, 0.5, kSr));
    CHECK_NEAR(linToDb(peak(q, 12000, 10000)), -40.0, 0.5);
}

BYBOBYLAB_TEST(noise_gate_closes_and_opens) {
    auto fx = make("noisegate");
    setParam(*fx, "noisegate", "threshold", -40.0f);
    setParam(*fx, "noisegate", "range", -80.0f);
    std::vector<float> quiet = runFx(*fx, sine(440.0, dbToLin(-60.0f), 3.0, kSr));
    CHECK(linToDb(peak(quiet, 120000, 15000)) < -130.0f);
    std::vector<float> loud = runFx(*fx, sine(440.0, dbToLin(-12.0f), 1.0, kSr));
    CHECK_NEAR(linToDb(peak(loud, 30000, 15000)), -12.0, 0.5);
}

BYBOBYLAB_TEST(limiter_never_exceeds_ceiling) {
    auto fx = make("limiter");
    setParam(*fx, "limiter", "threshold", -12.0f);
    setParam(*fx, "limiter", "ceiling", -3.0f);
    std::vector<float> in = guitarLike(1.0, kSr);
    for (float& v : in) v *= 6.0f;
    std::vector<float> out = runFx(*fx, in);
    CHECK(peak(out) <= dbToLin(-3.0f) + 1.0e-5f);
}

BYBOBYLAB_TEST(sustainer_holds_a_decaying_note) {
    auto fx = make("sustainer");
    setParam(*fx, "sustainer", "sustain", 10.0f);
    setParam(*fx, "sustainer", "output", 0.0f);
    std::vector<float> in = sine(220.0, 0.3f, 3.0, kSr);
    for (size_t i = 0; i < in.size(); ++i) in[i] *= std::exp(-float(i) / float(kSr) * 1.6f);  // ~ -14 dB per second
    std::vector<float> out = runFx(*fx, in);
    const float inDrop = linToDb(rms(in, 24000, 4800) / rms(in, 120000, 4800));
    const float outDrop = linToDb(rms(out, 24000, 4800) / rms(out, 120000, 4800));
    CHECK_MSG(inDrop > 25.0f && outDrop < 6.0f, "in drop " + std::to_string(inDrop) + " dB, out drop " + std::to_string(outDrop) + " dB");
}

BYBOBYLAB_TEST(parametric_eq_boosts_selected_band) {
    auto fx = make("parametriceq");
    setParam(*fx, "parametriceq", "band3_freq", 1000.0f);
    setParam(*fx, "parametriceq", "band3_gain", 12.0f);
    setParam(*fx, "parametriceq", "band3_q", 1.0f);
    std::vector<float> at = runFx(*fx, sine(1000.0, 0.1f, 0.5, kSr));
    CHECK_NEAR(linToDb(rms(at, 12000, 10000) / (0.1f / std::sqrt(2.0f))), 12.0, 0.3);
    auto off = make("parametriceq");
    setParam(*off, "parametriceq", "band3_freq", 1000.0f);
    setParam(*off, "parametriceq", "band3_gain", 12.0f);
    setParam(*off, "parametriceq", "band3_on", 0.0f);
    std::vector<float> flat = runFx(*off, sine(1000.0, 0.1f, 0.5, kSr));
    CHECK_NEAR(linToDb(rms(flat, 12000, 10000) / (0.1f / std::sqrt(2.0f))), 0.0, 0.1);
}

BYBOBYLAB_TEST(wah_moves_its_peak_with_position) {
    auto measure = [](float position) {
        auto fx = make("wah");
        setParam(*fx, "wah", "position", position);
        setParam(*fx, "wah", "sensitivity", 0.0f);
        std::vector<float> out = runFx(*fx, noise(1.0, 0.2f, kSr, 7));
        std::vector<float> seg(out.begin() + 16384, out.begin() + 16384 + 16384);
        float best = 0.0f, bestHz = 0.0f;
        for (float hz = 200.0f; hz < 6000.0f; hz *= 1.06f) {
            const float m = bandEnergy(seg, hz, kSr);
            if (m > best) {
                best = m;
                bestHz = hz;
            }
        }
        return bestHz;
    };
    const float low = measure(0.0f), high = measure(100.0f);
    CHECK_MSG(low < 700.0f && high > 1500.0f, "heel " + std::to_string(low) + " Hz, toe " + std::to_string(high) + " Hz");
}

BYBOBYLAB_TEST(delay_places_echo_at_requested_time) {
    auto fx = make("delay");
    setParam(*fx, "delay", "time", 250.0f);
    setParam(*fx, "delay", "feedback", 0.0f);
    setParam(*fx, "delay", "mix", 100.0f);
    setParam(*fx, "delay", "width", 0.0f);
    std::vector<float> in(size_t(kSr), 0.0f);
    in[100] = 0.5f;
    std::vector<float> out = runFx(*fx, in);
    size_t at = 0;
    for (size_t i = 0; i < out.size(); ++i)
        if (std::fabs(out[i]) > std::fabs(out[at])) at = i;
    CHECK_NEAR(double(at) - 100.0, 0.25 * kSr, 3.0);
}

BYBOBYLAB_TEST(delay_sync_follows_tempo) {
    std::atomic<float> bpm{150.0f};
    ProcessContext c = ctx();
    c.bpm = &bpm;
    auto fx = createEffect("delay");
    setParam(*fx, "delay", "sync", 1.0f);
    setParam(*fx, "delay", "division", 0.0f);  // quarter note = 400 ms at 150 bpm
    setParam(*fx, "delay", "feedback", 0.0f);
    setParam(*fx, "delay", "mix", 100.0f);
    setParam(*fx, "delay", "width", 0.0f);
    fx->prepare(c);
    std::vector<float> in(size_t(kSr), 0.0f);
    in[0] = 0.5f;
    std::vector<float> out = runFx(*fx, in);
    size_t at = 0;
    for (size_t i = 0; i < out.size(); ++i)
        if (std::fabs(out[i]) > std::fabs(out[at])) at = i;
    CHECK_NEAR(double(at), 0.4 * kSr, 3.0);
}

BYBOBYLAB_TEST(reverb_types_have_distinct_tails) {
    float decayed[4];
    for (int type = 0; type < 4; ++type) {
        auto fx = make("reverb");
        setParam(*fx, "reverb", "type", float(type));
        setParam(*fx, "reverb", "dry", 0.0f);
        setParam(*fx, "reverb", "wet", 100.0f);
        setParam(*fx, "reverb", "decay", 2.0f);
        std::vector<float> in(size_t(kSr * 3.0), 0.0f);
        for (int i = 0; i < 480; ++i) in[size_t(i)] = (i % 7 < 3) ? 0.5f : -0.5f;
        std::vector<float> out = runFx(*fx, in);
        const float early = rms(out, 4800, 9600), late = rms(out, size_t(kSr * 2.0), 9600);
        CHECK_MSG(early > 1.0e-4f, "reverb type " + std::to_string(type) + " is silent");
        CHECK_MSG(late < early, "reverb type " + std::to_string(type) + " does not decay");
        decayed[type] = linToDb(late / early);
    }
    CHECK(std::fabs(decayed[0] - decayed[3]) > 0.5f || std::fabs(decayed[1] - decayed[2]) > 0.5f);
}

BYBOBYLAB_TEST(tremolo_modulates_amplitude) {
    auto fx = make("tremolo");
    setParam(*fx, "tremolo", "rate", 5.0f);
    setParam(*fx, "tremolo", "depth", 100.0f);
    std::vector<float> out = runFx(*fx, sine(440.0, 0.5f, 1.0, kSr));
    float lo = 1.0f, hi = 0.0f;
    for (size_t start = 9600; start + 480 < out.size(); start += 480) {
        const float p = peak(out, start, 480);
        lo = std::min(lo, p);
        hi = std::max(hi, p);
    }
    CHECK(hi > 0.45f && lo < 0.05f);
}

BYBOBYLAB_TEST(pitch_shifter_shifts_by_an_octave) {
    for (float semis : {12.0f, -12.0f, 7.0f}) {
        auto fx = make("pitchshifter");
        setParam(*fx, "pitchshifter", "semitones", semis);
        setParam(*fx, "pitchshifter", "mix", 100.0f);
        std::vector<float> out = runFx(*fx, sine(330.0, 0.4f, 1.5, kSr));
        const double expected = 330.0 * std::pow(2.0, semis / 12.0);
        const double found = dominantFrequency(std::vector<float>(out.begin() + 24000, out.begin() + 24000 + 32768), kSr);
        CHECK_NEAR(found, expected, expected * 0.02);
    }
}

BYBOBYLAB_TEST(octaver_generates_sub_and_upper_octave) {
    auto down = make("octaver");
    setParam(*down, "octaver", "down", 100.0f);
    setParam(*down, "octaver", "up", 0.0f);
    setParam(*down, "octaver", "mix", 100.0f);
    std::vector<float> o1 = runFx(*down, sine(220.0, 0.3f, 1.5, kSr));
    std::vector<float> seg1(o1.begin() + 24000, o1.begin() + 24000 + 32768);
    CHECK_MSG(magnitudeAt(seg1, 110.0, kSr) > magnitudeAt(seg1, 220.0, kSr) * 0.5f, "sub octave missing");
    CHECK(magnitudeAt(seg1, 110.0, kSr) > 0.02f);

    auto up = make("octaver");
    setParam(*up, "octaver", "down", 0.0f);
    setParam(*up, "octaver", "up", 100.0f);
    setParam(*up, "octaver", "mix", 100.0f);
    std::vector<float> o2 = runFx(*up, sine(330.0, 0.3f, 1.5, kSr));
    std::vector<float> seg2(o2.begin() + 24000, o2.begin() + 24000 + 32768);
    CHECK(magnitudeAt(seg2, 660.0, kSr) > 0.02f);
}

BYBOBYLAB_TEST(drive_pedals_add_harmonics_and_stay_bounded) {
    for (const char* type : {"distortion", "overdrive", "fuzz"}) {
        auto fx = make(type);
        std::vector<float> out = runFx(*fx, sine(330.0, 0.25f, 1.0, kSr));
        std::vector<float> seg(out.begin() + 8192, out.begin() + 8192 + 32768);
        const float fund = magnitudeAt(seg, 330.0, kSr), third = magnitudeAt(seg, 990.0, kSr);
        CHECK_MSG(third > fund * 0.03f, std::string(type) + " third harmonic only " + std::to_string(third / fund * 100.0f) + " %");
        CHECK_MSG(peak(out) < 2.0f, std::string(type) + " output too hot");
        // blend at zero must return the dry signal
        auto dry = make(type);
        setParam(*dry, type, "blend", 0.0f);
        std::vector<float> d = runFx(*dry, sine(220.0, 0.2f, 0.5, kSr));
        std::vector<float> dseg(d.begin() + 4096, d.begin() + 4096 + 16384);
        CHECK(magnitudeAt(dseg, 660.0, kSr) < magnitudeAt(dseg, 220.0, kSr) * 0.01f);
    }
}

BYBOBYLAB_TEST(tone_stack_has_the_classic_mid_scoop) {
    ToneStack ts;
    const ToneStack::Components c = {250e3, 1e6, 25e3, 56e3, 250e-12, 20e-9, 20e-9};
    ts.set(c, 0.5, 0.5, 0.5, kSr);
    const double low = ts.magnitudeAt(80.0, kSr), mid = ts.magnitudeAt(450.0, kSr), high = ts.magnitudeAt(5000.0, kSr);
    CHECK_MSG(mid < low && mid < high, "80 Hz " + std::to_string(low) + ", 450 Hz " + std::to_string(mid) + ", 5 kHz " + std::to_string(high));
    CHECK(low < 1.0 && high < 1.0 && mid > 0.005);  // passive network: always a loss
    ToneStack lo, hi;
    lo.set(c, 0.02, 0.5, 0.5, kSr);
    hi.set(c, 0.9, 0.5, 0.5, kSr);
    for (double hz : {40.0, 80.0, 160.0, 450.0, 1000.0, 5000.0})
        std::printf("    tone stack %6.0f Hz: bass min %6.1f dB  noon %6.1f dB  bass max %6.1f dB\n", hz,
                    20.0 * std::log10(lo.magnitudeAt(hz, kSr)), 20.0 * std::log10(ts.magnitudeAt(hz, kSr)),
                    20.0 * std::log10(hi.magnitudeAt(hz, kSr)));
    CHECK(hi.magnitudeAt(80.0, kSr) > lo.magnitudeAt(80.0, kSr) * 1.5);
    lo.set(c, 0.5, 0.5, 0.1, kSr);
    hi.set(c, 0.5, 0.5, 0.9, kSr);
    CHECK(hi.magnitudeAt(5000.0, kSr) > lo.magnitudeAt(5000.0, kSr) * 1.5);
    lo.set(c, 0.5, 0.1, 0.5, kSr);
    hi.set(c, 0.5, 0.9, 0.5, kSr);
    CHECK(hi.magnitudeAt(450.0, kSr) > lo.magnitudeAt(450.0, kSr) * 1.3);
    // impulse response must be stable at the oversampled rate too
    ToneStack os;
    os.set(c, 0.5, 0.5, 0.5, kSr * 4.0);
    float last = 0.0f;
    for (int i = 0; i < 400000; ++i) last = os.process(i == 0 ? 1.0f : 0.0f);
    CHECK(std::isfinite(last) && std::fabs(last) < 1.0e-6f);
}

BYBOBYLAB_TEST(amp_models_are_distinct_and_level_matched) {
    std::vector<float> in = guitarLike(2.0, kSr);
    std::vector<float> levels, thd;
    for (int m = 0; m < Amp::kNumModels; ++m) {
        Amp amp;
        amp.model.store(m);
        amp.prepare(kSr, 1024);
        std::vector<float> out = in;
        for (size_t pos = 0; pos < out.size(); pos += kBlock) amp.process(out.data() + pos, int(std::min<size_t>(kBlock, out.size() - pos)));
        CHECK_MSG(allFinite(out), "amp model " + std::to_string(m));
        const float level = linToDb(rms(out, 24000, 48000));
        levels.push_back(level);

        Amp tone;
        tone.model.store(m);
        tone.prepare(kSr, 1024);
        std::vector<float> s = sine(220.0, 0.12f, 1.0, kSr);
        for (size_t pos = 0; pos < s.size(); pos += kBlock) tone.process(s.data() + pos, int(std::min<size_t>(kBlock, s.size() - pos)));
        std::vector<float> seg(s.begin() + 8192, s.begin() + 8192 + 32768);
        const float f1 = magnitudeAt(seg, 220.0, kSr);
        float harm = 0.0f;
        for (int h = 2; h <= 9; ++h) harm += magnitudeAt(seg, 220.0 * h, kSr) * magnitudeAt(seg, 220.0 * h, kSr);
        thd.push_back(std::sqrt(harm) / std::max(f1, 1.0e-9f));
        std::printf("    amp %d %-16s level %6.1f dBFS rms   thd %5.1f %%   peak %.2f\n", m, Amp::models()[size_t(m)].name.c_str(),
                    level, thd.back() * 100.0f, peak(out));
        CHECK_MSG(peak(out) < 1.5f, "amp model " + std::to_string(m) + " peak");
    }
    const float lo = *std::min_element(levels.begin(), levels.end()), hi = *std::max_element(levels.begin(), levels.end());
    CHECK_MSG(hi - lo < 6.0f, "amp models differ by " + std::to_string(hi - lo) + " dB at default settings");
    CHECK_MSG(lo > -30.0f && hi < -8.0f, "amp level range " + std::to_string(lo) + " .. " + std::to_string(hi));
    CHECK_MSG(thd[0] < 0.08f, "clean model distorts: " + std::to_string(thd[0]));
    CHECK_MSG(thd[6] > thd[0] * 5.0f && thd[5] > thd[3] * 0.8f, "gain structure is not ordered");
}

BYBOBYLAB_TEST(amp_controls_do_what_they_say) {
    auto run = [](int param, float value, double hz) {
        Amp amp;
        amp.model.store(0);
        amp.params[Amp::kGain].store(2.0f);
        amp.params[param].store(value);
        amp.prepare(kSr, 1024);
        std::vector<float> s = sine(hz, 0.02f, 0.6, kSr);
        for (size_t pos = 0; pos < s.size(); pos += kBlock) amp.process(s.data() + pos, int(std::min<size_t>(kBlock, s.size() - pos)));
        return linToDb(rms(s, 14000, 12000));
    };
    CHECK(run(Amp::kBass, 9.0f, 90.0) > run(Amp::kBass, 1.0f, 90.0) + 4.0f);
    CHECK(run(Amp::kTreble, 9.0f, 5000.0) > run(Amp::kTreble, 1.0f, 5000.0) + 4.0f);
    CHECK(run(Amp::kMid, 9.0f, 500.0) > run(Amp::kMid, 1.0f, 500.0) + 3.0f);
    CHECK(run(Amp::kPresence, 10.0f, 6000.0) > run(Amp::kPresence, 0.0f, 6000.0) + 3.0f);
    CHECK(run(Amp::kMaster, 8.0f, 440.0) > run(Amp::kMaster, 3.0f, 440.0) + 6.0f);
    CHECK(run(Amp::kGain, 9.0f, 440.0) > run(Amp::kGain, 1.0f, 440.0) + 6.0f);
    CHECK(run(Amp::kBright, 1.0f, 6000.0) > run(Amp::kBright, 0.0f, 6000.0) + 2.0f);
}

BYBOBYLAB_TEST(amp_model_switch_is_click_free_and_safe) {
    Amp amp;
    amp.prepare(kSr, 1024);
    std::vector<float> s = sine(220.0, 0.1f, 2.0, kSr);
    int model = 0;
    for (size_t pos = 0; pos < s.size(); pos += 64) {
        if ((pos / 64) % 20 == 0) amp.model.store(model++ % Amp::kNumModels);
        amp.process(s.data() + pos, int(std::min<size_t>(64, s.size() - pos)));
    }
    CHECK(allFinite(s));
    CHECK(peak(s) < 1.5f);
}

BYBOBYLAB_TEST(convolver_matches_direct_convolution) {
    std::mt19937 rng(3);
    std::uniform_real_distribution<float> u(-1.0f, 1.0f);
    for (int len : {1, 40, 64, 65, 200, 1000, 3000}) {
        std::vector<float> ir(static_cast<size_t>(len));
        for (float& v : ir) v = u(rng);
        std::unique_ptr<IrData> data(IrData::build(ir));
        double energy = 0.0;
        for (float v : ir) energy += double(v) * v;
        const float norm = float(1.0 / std::sqrt(energy));  // build() normalises to unit energy

        std::vector<float> in(4000), out(4000), ref(4000, 0.0f);
        for (float& v : in) v = u(rng);
        Convolver conv;
        conv.setIr(data.get());
        for (size_t pos = 0; pos < in.size();) {  // irregular block sizes on purpose
            const int n = int(std::min<size_t>(1 + (pos * 7) % 97, in.size() - pos));
            conv.process(in.data() + pos, out.data() + pos, n);
            pos += size_t(n);
        }
        for (size_t t = 0; t < ref.size(); ++t) {
            double acc = 0.0;
            for (size_t k = 0; k < ir.size() && k <= t; ++k) acc += double(ir[k]) * norm * in[t - k];
            ref[t] = float(acc);
        }
        float err = 0.0f;
        for (size_t t = 0; t < ref.size(); ++t) err = std::max(err, std::fabs(ref[t] - out[t]));
        CHECK_MSG(err < 2.0e-4f, "IR length " + std::to_string(len) + " max error " + std::to_string(err));
    }
}

BYBOBYLAB_TEST(cabinet_models_roll_off_highs_and_differ) {
    std::vector<float> responses;
    for (int m = 0; m < int(cabinetModels().size()); ++m) {
        std::vector<float> ir = generateCabinetIr(m, 0.3f, 0.2f, 0, kSr);
        CHECK(allFinite(ir));
        CHECK(!ir.empty());
        const float m1k = responseAt(ir, 1000.0, kSr), m12k = responseAt(ir, 12000.0, kSr), m25 = responseAt(ir, 25.0, kSr);
        if (cabinetModels()[size_t(m)].id != "acoustic-body") CHECK_MSG(m12k < m1k * 0.1f, cabinetModels()[size_t(m)].id + " keeps too much top end");
        CHECK_MSG(m25 < m1k * 0.5f, cabinetModels()[size_t(m)].id + " keeps subsonic content");
        responses.push_back(linToDb(responseAt(ir, 3000.0, kSr) / m1k));
    }
    CHECK(*std::max_element(responses.begin(), responses.end()) - *std::min_element(responses.begin(), responses.end()) > 3.0f);
    // microphone position: centre is brighter than edge
    std::vector<float> centre = generateCabinetIr(4, 0.0f, 0.2f, 0, kSr), edge = generateCabinetIr(4, 1.0f, 0.2f, 0, kSr);
    CHECK(responseAt(centre, 4000.0, kSr) / responseAt(centre, 500.0, kSr) > 1.5f * responseAt(edge, 4000.0, kSr) / responseAt(edge, 500.0, kSr));
}

BYBOBYLAB_TEST(cabinet_stage_swaps_impulse_responses_smoothly) {
    ImmediateRetirer retirer;
    CabinetStage stage;
    stage.prepare(kSr, &retirer);
    std::vector<float> s = sine(440.0, 0.3f, 1.0, kSr);
    float maxStep = 0.0f, prev = 0.0f;
    for (size_t pos = 0; pos < s.size(); pos += 128) {
        if ((pos / 128) % 40 == 0) stage.submitIr(IrData::build(generateCabinetIr(int(pos / 128 / 40) % 9, 0.3f, 0.2f, 0, kSr)));
        stage.process(s.data() + pos, 128);
        for (size_t i = pos; i < pos + 128 && i < s.size(); ++i) {
            if (pos > 4096) maxStep = std::max(maxStep, std::fabs(s[i] - prev));
            prev = s[i];
        }
    }
    CHECK(allFinite(s));
    CHECK_MSG(maxStep < 0.2f, "largest sample step " + std::to_string(maxStep));
}

BYBOBYLAB_TEST(rig_builds_from_json_and_processes) {
    ImmediateRetirer retirer;
    std::string error;
    const auto desc = nlohmann::json::parse(R"({
        "slots": [
            {"type": "noisegate", "enabled": true},
            {"type": "overdrive", "enabled": true, "params": {"drive": 7.0, "level": 6.0}},
            {"type": "delay", "enabled": true, "post": true, "params": [300, 30, 25, 50, 0, 1]},
            {"type": "reverb", "enabled": false, "post": true}
        ],
        "amp": {"enabled": true, "model": 3, "params": [6, 5, 6, 6, 5, 5, 0, 3]},
        "cab": {"enabled": true, "model": 4, "micPosition": 0.3, "micDistance": 0.2, "micType": 0, "levelDb": 0}
    })");
    std::unique_ptr<Rig> rig = Rig::build(desc, ctx(), &retirer, error);
    CHECK_MSG(rig != nullptr, error);
    if (!rig) return;
    CHECK(rig->slotCount() == 4);
    CHECK_NEAR(rig->slot(1).fx->params[0].load(), 7.0, 1.0e-6);
    CHECK_NEAR(rig->slot(2).fx->params[0].load(), 300.0, 1.0e-6);
    CHECK(rig->slot(2).post);

    std::vector<float> l = guitarLike(2.0, kSr), r = l;
    for (size_t pos = 0; pos < l.size(); pos += kBlock) {
        if (pos == size_t(kBlock) * 100) rig->setSlotEnabled(3, true);   // toggling while running
        if (pos == size_t(kBlock) * 200) rig->ampEnabled.store(false);
        if (pos == size_t(kBlock) * 250) rig->ampEnabled.store(true);
        rig->process(l.data() + pos, r.data() + pos, int(std::min<size_t>(kBlock, l.size() - pos)));
    }
    CHECK(allFinite(l) && allFinite(r));
    CHECK(rms(l, 48000, 24000) > 1.0e-3f);
    CHECK(peak(l) < 2.0f);
    CHECK(rig->slot(0).activity.load() > 0.0f);

    rig->setSlotParam(1, 0, 99999.0f);  // out-of-range values are clamped
    CHECK_NEAR(rig->slot(1).fx->params[0].load(), 10.0, 1.0e-6);

    std::string bad;
    CHECK(Rig::build(nlohmann::json::parse(R"({"slots":[{"type":"nope"}]})"), ctx(), &retirer, bad) == nullptr);
    CHECK(!bad.empty());
}

BYBOBYLAB_TEST(rig_without_amp_keeps_stereo_effects_wide) {
    ImmediateRetirer retirer;
    std::string error;
    const auto desc = nlohmann::json::parse(R"({"slots":[{"type":"chorus","params":{"mix":100,"depth":100,"width":100}}]})");
    std::unique_ptr<Rig> rig = Rig::build(desc, ctx(), &retirer, error);
    CHECK(rig != nullptr);
    if (!rig) return;
    std::vector<float> l = sine(440.0, 0.3f, 1.0, kSr), r = l;
    for (size_t pos = 0; pos < l.size(); pos += kBlock) rig->process(l.data() + pos, r.data() + pos, int(std::min<size_t>(kBlock, l.size() - pos)));
    float diff = 0.0f;
    for (size_t i = 0; i < l.size(); ++i) diff = std::max(diff, std::fabs(l[i] - r[i]));
    CHECK(diff > 0.05f);
}
