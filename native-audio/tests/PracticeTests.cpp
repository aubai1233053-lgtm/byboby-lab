// Byboby-lab - tests of the practice tools: tuner (pitch detection), drum machine and looper.
#include <cstring>
#include <functional>
#include <set>

#include "TestFramework.h"
#include "TestUtil.h"
#include "dsp/PitchDetector.h"
#include "engine/Engine.h"
#include "json.hpp"

using namespace bybobylab;
using namespace bybobylab::test;
using nlohmann::json;

namespace {

const double kRate = 48000.0;
const char* kClean = R"({"slots":[],"amp":{"enabled":false},"cab":{"enabled":false}})";

/// A plucked string: eight harmonics with a slow decay and a little noise.
std::vector<float> pluck(double hz, double seconds, double sr, float level = 0.3f, unsigned seed = 3) {
    std::vector<float> v(size_t(seconds * sr));
    std::vector<float> nz = noise(seconds, 0.002f, sr, seed);
    for (size_t i = 0; i < v.size(); ++i) {
        const double t = double(i) / sr;
        double s = 0.0;
        for (int h = 1; h <= 8; ++h) s += std::sin(2.0 * 3.14159265358979323846 * hz * h * t + 0.3 * h) / double(h) * std::exp(-t * (0.8 + 0.6 * h));
        v[i] = float(level * s) + nz[i];
    }
    return v;
}

double cents(double got, double want) { return 1200.0 * std::log2(got / want); }

/// Drives an engine block by block with a mono input function; keeps the stereo output.
struct Bench {
    Engine engine;
    int block = 480;
    int64_t at = 0;
    std::vector<float> outL, outR;
    std::function<float(int64_t)> input = [](int64_t) { return 0.0f; };

    Bench() {
        engine.prepareOffline(kRate);
        engine.setRig(kClean);
    }
    void run(double seconds) {
        std::vector<float> in(static_cast<size_t>(block)), out(static_cast<size_t>(block) * 2);
        const int blocks = int(seconds * kRate / block + 0.5);
        for (int b = 0; b < blocks; ++b) {
            for (int i = 0; i < block; ++i) in[size_t(i)] = input(at + i);
            engine.audioCallback(in.data(), 1, out.data(), 2, block);
            at += block;
            for (int i = 0; i < block; ++i) {
                outL.push_back(out[size_t(i) * 2]);
                outR.push_back(out[size_t(i) * 2 + 1]);
            }
        }
    }
    void clear() {
        outL.clear();
        outR.clear();
    }
    std::vector<double> looper() {
        std::vector<double> s(8);
        engine.looperState(s.data());
        return s;
    }
};

float sineAt(double hz, float amp, int64_t i) { return amp * float(std::sin(2.0 * 3.14159265358979323846 * hz * double(i) / kRate)); }

}  // namespace

// ------------------------------------------------------------------------------------------------ tuner
BYBOBYLAB_TEST(pitch_detector_finds_every_guitar_note) {
    PitchDetector det;
    // drop A low string up to the high E string's 17th fret, including the drop tunings' low notes
    const double notes[] = {55.0, 61.735, 65.406, 69.296, 73.416, 82.407, 110.0, 146.83, 196.0, 246.94, 329.63, 440.0, 659.26, 880.0};
    for (double sr : {48000.0, 44100.0}) {
        const int n = PitchDetector::windowFor(sr);
        for (double hz : notes) {
            const std::vector<float> v = pluck(hz, 0.6, sr);
            const PitchResult r = det.analyze(v.data() + size_t(sr * 0.25), n, sr);
            CHECK_MSG(r.hz > 0.0 && std::fabs(cents(r.hz, hz)) < 1.0,
                      "at " + std::to_string(int(sr)) + " Hz: " + std::to_string(hz) + " Hz read as " + std::to_string(r.hz));
            CHECK(r.clarity > 0.8);
        }
    }
    // a string 12 cents sharp reads 12 cents sharp
    const double sharp = 110.0 * std::pow(2.0, 12.0 / 1200.0);
    const std::vector<float> v = pluck(sharp, 0.6, kRate);
    const PitchResult r = det.analyze(v.data() + 12000, PitchDetector::windowFor(kRate), kRate);
    CHECK_NEAR(cents(r.hz, 110.0), 12.0, 0.5);
}

BYBOBYLAB_TEST(pitch_detector_ignores_silence_and_noise) {
    PitchDetector det;
    const int n = PitchDetector::windowFor(kRate);
    const std::vector<float> quiet(size_t(n), 0.0f);
    CHECK(det.analyze(quiet.data(), n, kRate).hz == 0.0);
    const std::vector<float> hiss = noise(0.2, 0.3f, kRate, 9);
    const PitchResult r = det.analyze(hiss.data(), n, kRate);
    CHECK_MSG(r.hz == 0.0, "noise read as " + std::to_string(r.hz) + " Hz, clarity " + std::to_string(r.clarity));
    CHECK(r.levelDb > -20.0);
}

BYBOBYLAB_TEST(tuner_reads_the_engine_input_and_mutes_only_the_output) {
    Bench rig;
    rig.input = [](int64_t i) { return sineAt(82.407, 0.2f, i); };
    rig.run(0.4);
    double t[3];
    rig.engine.tunerRead(t);
    CHECK_MSG(std::fabs(cents(t[0], 82.407)) < 1.0, "read " + std::to_string(t[0]));
    CHECK(t[2] > -20.0 && t[2] < -10.0);
    CHECK(peak(rig.outL, size_t(kRate * 0.3)) > 0.15f);

    rig.engine.setTunerMute(true);
    rig.clear();
    rig.run(0.4);
    CHECK(peak(rig.outL, size_t(kRate * 0.1)) < 1.0e-4f);
    rig.engine.tunerRead(t);
    CHECK(std::fabs(cents(t[0], 82.407)) < 1.0);  // the tuner still hears it
    float meters[Engine::kMeterCount];
    rig.engine.readMeters(meters, Engine::kMeterCount);
    CHECK(meters[Engine::kGuitarL] > 0.1f);  // and the guitar is still processed (recordings get it)

    rig.engine.setTunerMute(false);
    rig.clear();
    rig.run(0.2);
    CHECK(peak(rig.outL, size_t(kRate * 0.1)) > 0.15f);

    // when no audio arrives any more the tuner stops showing the last note
    for (int i = 0; i < 8; ++i) rig.engine.tunerRead(t);
    CHECK(t[0] == 0.0);
}

// ------------------------------------------------------------------------------------------------ drums
BYBOBYLAB_TEST(drum_patterns_are_well_formed) {
    const auto& list = drumPatterns();
    CHECK(list.size() >= 8);
    std::set<std::string> ids;
    for (const DrumPattern& p : list) {
        CHECK_MSG(ids.insert(p.id).second, std::string("duplicate id ") + p.id);
        CHECK(p.beatsPerBar >= 2 && p.beatsPerBar <= 12 && p.stepsPerBeat >= 1 && p.stepsPerBeat <= 4);
        const size_t steps = size_t(p.beatsPerBar * p.stepsPerBeat);
        int lanes = 0;
        for (const char* lane : {p.kick, p.snare, p.hat, p.openHat, p.ride, p.crash, p.tomHigh, p.tomLow}) {
            if (!lane) continue;
            ++lanes;
            CHECK_MSG(std::strlen(lane) == steps, std::string(p.id) + ": lane length " + std::to_string(std::strlen(lane)));
            for (const char* c = lane; *c; ++c) CHECK(std::strchr("Xxo.", *c) != nullptr);
        }
        CHECK(lanes >= 2 && p.kick && p.snare);
    }
    Engine engine;
    const json d = json::parse(engine.describeJson());
    CHECK(d["drums"].size() == list.size());
    CHECK(d["looperSeconds"] == 60.0);
    CHECK(d["meters"]["drums"] == int(Engine::kDrums) && d["meters"]["looper"] == int(Engine::kLooper));
}

BYBOBYLAB_TEST(drums_keep_time_and_stay_in_level) {
    const auto& list = drumPatterns();
    for (size_t p = 0; p < list.size(); ++p) {
        DrumMachine dm;
        dm.prepare(kRate);
        dm.pattern.store(int(p));
        dm.gain.store(1.0f);
        dm.on.store(true);
        const double bpm = 120.0;
        std::vector<float> l(512), r(512), all;
        std::vector<int64_t> bars;
        int64_t at = 0;
        const int64_t total = int64_t(kRate * 9.0);
        while (at < total) {
            DrumMachine::Events ev;
            dm.render(l.data(), r.data(), 512, bpm, ev);
            if (ev.barStart >= 0) bars.push_back(at + ev.barStart);
            for (int i = 0; i < 512; ++i) all.push_back(0.5f * (l[size_t(i)] + r[size_t(i)]));
            at += 512;
        }
        const double barFrames = kRate * 60.0 / bpm * list[p].beatsPerBar;
        CHECK(bars.size() >= 2 && bars[0] == 0);
        for (size_t b = 1; b < bars.size(); ++b)
            CHECK_MSG(std::fabs(double(bars[b] - bars[0]) - barFrames * double(b)) <= 1.0, std::string(list[p].id) + " bar line drifted");
        CHECK(allFinite(all));
        const float pk = peak(all), level = 20.0f * std::log10(rms(all) + 1.0e-9f);
        CHECK_MSG(pk <= 1.0f, std::string(list[p].id) + " peak " + std::to_string(pk));
        CHECK_MSG(level > -30.0f && level < -10.0f, std::string(list[p].id) + " level " + std::to_string(level) + " dB RMS");
        std::printf("    %-10s peak %.2f  %.1f dB RMS\n", list[p].id, pk, level);
    }
}

BYBOBYLAB_TEST(drum_pattern_changes_wait_for_the_bar_line) {
    DrumMachine dm;
    dm.prepare(kRate);
    dm.pattern.store(0);
    dm.on.store(true);
    std::vector<float> l(480), r(480);
    DrumMachine::Events ev;
    for (int i = 0; i < 50; ++i) dm.render(l.data(), r.data(), 480, 120.0, ev);  // half a bar at 120 bpm
    dm.pattern.store(3);
    dm.render(l.data(), r.data(), 480, 120.0, ev);
    CHECK(dm.patternPub.load() == 0);
    int64_t frames = 51 * 480;
    while (frames < 96000 + 480) {
        dm.render(l.data(), r.data(), 480, 120.0, ev);
        frames += 480;
    }
    CHECK(dm.patternPub.load() == 3);
    dm.on.store(false);
    dm.render(l.data(), r.data(), 480, 120.0, ev);
    CHECK(!dm.runningPub.load() && !ev.running);
}

BYBOBYLAB_TEST(metronome_follows_the_drums) {
    Bench rig;
    rig.engine.setMonitoring(false);
    rig.engine.setTempo(150.0f);
    rig.engine.setMetronome(true, 4, 0.0f);
    rig.engine.drumsSet(true, 5, -80.0f, false);  // 6/8: six beats per bar, drums themselves silent
    rig.run(0.1);                                 // let the drums' level ramp down and the first click ring out
    rig.clear();
    rig.run(2.0);
    std::vector<size_t> onsets;
    for (size_t i = 1; i < rig.outL.size(); ++i)
        if (std::fabs(rig.outL[i]) > 0.02f && (onsets.empty() || i - onsets.back() > 4800)) onsets.push_back(i);
    CHECK_MSG(onsets.size() == 5, "clicks: " + std::to_string(onsets.size()));
    if (onsets.size() >= 3) CHECK_NEAR(double(onsets[2] - onsets[1]), kRate * 60.0 / 150.0, 2.0);
    double s[6];
    rig.engine.drumsState(s);
    CHECK(s[0] == 1.0 && s[1] == 5.0 && s[4] == 6.0);
    rig.engine.drumsSet(false, 5, -80.0f, false);
    rig.run(0.05);
    rig.engine.drumsState(s);
    CHECK(s[0] == 0.0);
}

BYBOBYLAB_TEST(drums_reach_the_output_but_never_the_recorder_input) {
    Bench rig;
    rig.engine.setMonitoring(false);
    rig.engine.drumsSet(true, 0, -6.0f, true);
    rig.run(1.0);
    CHECK(peak(rig.outL) > 0.05f);
    float meters[Engine::kMeterCount];
    rig.engine.readMeters(meters, Engine::kMeterCount);
    CHECK(meters[Engine::kDrums] > 0.05f);
    CHECK(meters[Engine::kGuitarL] == 0.0f);
}

// ------------------------------------------------------------------------------------------------ looper
BYBOBYLAB_TEST(looper_records_plays_overdubs_and_undoes) {
    Bench rig;
    rig.engine.setMonitoring(false);  // the output then holds only the loop
    double s[8];
    rig.engine.looperState(s);
    CHECK(s[0] == -1.0);  // no memory yet
    CHECK(rig.engine.looperEnable().empty());
    CHECK(rig.engine.looperEnable().empty());  // a second call keeps what is there
    rig.run(0.01);
    CHECK(rig.looper()[0] == Looper::Empty && rig.looper()[6] == 60.0);

    rig.input = [](int64_t i) { return sineAt(440.0, 0.2f, i); };
    rig.engine.looperCommand(Looper::CmdPress);
    rig.run(1.0);
    CHECK(rig.looper()[0] == Looper::Recording);
    rig.engine.looperCommand(Looper::CmdPress);
    rig.input = [](int64_t) { return 0.0f; };
    rig.clear();
    rig.run(1.0);
    auto st = rig.looper();
    CHECK(st[0] == Looper::Playing);
    CHECK_NEAR(st[2], 1.0, 0.011);
    const float one = rms(rig.outL, 2400, 40000);
    CHECK_NEAR(one, 0.2 / std::sqrt(2.0), 0.01);

    // overdub a second tone
    rig.engine.looperCommand(Looper::CmdPress);
    rig.input = [](int64_t i) { return sineAt(660.0, 0.2f, i); };
    rig.run(1.0);
    CHECK(rig.looper()[0] == Looper::Overdubbing);
    rig.engine.looperCommand(Looper::CmdPress);
    rig.input = [](int64_t) { return 0.0f; };
    rig.run(0.02);
    CHECK(rig.looper()[3] == Looper::CanUndo);
    rig.clear();
    rig.run(1.0);
    const float two = rms(rig.outL, 2400, 40000);
    CHECK_MSG(two > one * 1.3f, "after overdub " + std::to_string(two) + " vs " + std::to_string(one));

    // undo takes the overdub back, redo restores it
    rig.engine.looperCommand(Looper::CmdUndo);
    rig.run(0.3);
    CHECK(rig.looper()[3] == Looper::CanRedo);
    rig.clear();
    rig.run(1.0);
    CHECK_NEAR(rms(rig.outL, 2400, 40000), one, 0.01);
    rig.engine.looperCommand(Looper::CmdUndo);
    rig.run(0.3);
    CHECK(rig.looper()[3] == Looper::CanUndo);
    rig.clear();
    rig.run(1.0);
    CHECK_NEAR(rms(rig.outL, 2400, 40000), two, 0.01);

    // stop keeps the loop, press plays it again, clear empties it
    rig.engine.looperCommand(Looper::CmdStop);
    rig.run(0.1);
    rig.clear();
    rig.run(0.5);
    CHECK(rig.looper()[0] == Looper::Stopped && peak(rig.outL) < 1.0e-6f);
    rig.engine.looperCommand(Looper::CmdPress);
    rig.run(0.5);
    CHECK(rig.looper()[0] == Looper::Playing && peak(rig.outL) > 0.1f);
    rig.engine.looperCommand(Looper::CmdClear);
    rig.clear();
    rig.run(0.2);
    st = rig.looper();
    CHECK(st[0] == Looper::Empty && st[2] == 0.0 && peak(rig.outL) < 1.0e-6f);
    CHECK(allFinite(rig.outL));
}

BYBOBYLAB_TEST(looper_loop_seam_does_not_click) {
    Bench rig;
    rig.engine.setMonitoring(false);
    rig.engine.looperEnable();
    rig.input = [](int64_t i) { return sineAt(220.0, 0.3f, i) + 0.2f; };  // a DC offset would click at the seam without the fades
    rig.engine.looperCommand(Looper::CmdPress);
    rig.run(0.5);
    rig.engine.looperCommand(Looper::CmdPress);
    rig.input = [](int64_t) { return 0.0f; };
    rig.clear();
    rig.run(1.5);
    float jump = 0.0f;
    for (size_t i = 1; i < rig.outL.size(); ++i) jump = std::max(jump, std::fabs(rig.outL[i] - rig.outL[i - 1]));
    CHECK_MSG(jump < 0.03f, "largest step " + std::to_string(jump));
}

BYBOBYLAB_TEST(looper_syncs_to_drum_bars) {
    Bench rig;
    rig.engine.setMonitoring(false);
    rig.engine.looperEnable();
    rig.engine.setTempo(120.0f);                  // one 4/4 bar = 2 s = 96000 frames
    rig.engine.drumsSet(true, 0, -80.0f, false);  // running but silent
    rig.input = [](int64_t i) { return sineAt(330.0, 0.2f, i); };
    rig.run(0.3);
    rig.engine.looperCommand(Looper::CmdPress);
    rig.run(0.1);
    CHECK(rig.looper()[0] == Looper::Empty && rig.looper()[4] == Looper::WaitingToRecord);
    rig.run(1.7);  // the bar line at 2.0 s starts the recording
    auto st = rig.looper();
    CHECK(st[0] == Looper::Recording);
    CHECK_NEAR(st[5], 0.1, 0.011);
    rig.run(1.6);  // 1.7 s recorded: pressing now waits for the end of the bar
    rig.engine.looperCommand(Looper::CmdPress);
    rig.run(0.1);
    CHECK(rig.looper()[0] == Looper::Recording && rig.looper()[4] == Looper::WaitingToClose);
    rig.run(0.4);
    st = rig.looper();
    CHECK(st[0] == Looper::Playing);
    CHECK_NEAR(st[2], 2.0, 1.0e-6);  // exactly one bar

    // pressing late (0.2 bar into the second bar) closes on one bar and folds the overhang over the start
    rig.engine.looperCommand(Looper::CmdClear);
    rig.run(0.01);
    rig.engine.looperCommand(Looper::CmdPress);
    double waited = 0.0;
    while (rig.looper()[0] != Looper::Recording && waited < 3.0) {
        rig.run(0.01);
        waited += 0.01;
    }
    rig.run(2.4 - 0.01);
    rig.engine.looperCommand(Looper::CmdPress);
    rig.run(0.01);
    st = rig.looper();
    CHECK(st[0] == Looper::Playing);
    CHECK_NEAR(st[2], 2.0, 1.0e-6);
    CHECK_NEAR(st[1], 0.4, 0.03);
}
