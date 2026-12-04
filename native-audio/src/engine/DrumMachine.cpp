#include "DrumMachine.h"

#include <cstring>

namespace bybobylab {

const std::vector<DrumPattern>& drumPatterns() {
    // id, name, summary, beats per bar, steps per beat,
    //   kick, snare, closed hat, open hat, ride, crash, high tom, low tom
    static const std::vector<DrumPattern> patterns = {
        {"rock", "Rock beat", "Eighth-note hi-hat, snare on 2 and 4. The everyday rock groove.", 4, 2,
         "X...Xx..", "..X...X.", "XxXxXxXx", nullptr, nullptr, nullptr, nullptr, nullptr},
        {"four", "Four on the floor", "Kick on every beat, open hi-hat on the off-beats. Punk and dance rock.", 4, 2,
         "X.X.X.X.", "..X...X.", "x.x.x.x.", ".x.x.x.x", nullptr, nullptr, nullptr, nullptr},
        {"groove16", "Sixteenth groove", "Sixteenth-note hi-hat with ghost notes. Funk, alt-rock and nu-metal verses.", 4, 4,
         "X......x..X.....", "....X..o....X..o", "XoxoXoxoXoxoXoxo", nullptr, nullptr, nullptr, nullptr, nullptr},
        {"halftime", "Half-time", "Snare on beat 3 only. Heavy, slow-feeling grooves and breakdowns.", 4, 4,
         "X.....X..x......", "........X.......", "X.x.X.x.X.x.X.x.", nullptr, nullptr, nullptr, nullptr, nullptr},
        {"shuffle", "Shuffle", "Triplet swing feel (12/8 over four beats). Blues and boogie.", 4, 3,
         "X.....X.x...", "...X.....X..", "X.xX.xX.xX.x", nullptr, nullptr, nullptr, nullptr, nullptr},
        {"ballad68", "6/8 ballad", "Six eighth notes per bar; the tempo counts eighth notes.", 6, 1,
         "X.....", "...X..", "xxxxxx", nullptr, nullptr, nullptr, nullptr, nullptr},
        {"thrash", "Thrash skank", "Kick on the beat, snare on every off-beat. Fast thrash metal.", 4, 2,
         "X.X.X.X.", ".X.X.X.X", "XXXXXXXX", nullptr, nullptr, nullptr, nullptr, nullptr},
        {"gallop", "Gallop", "Eighth and two sixteenths on the kick, ride on the beat. Galloping metal riffs.", 4, 4,
         "X.XXX.XXX.XXX.XX", "....X.......X...", nullptr, nullptr, "X...X...X...X...", nullptr, nullptr, nullptr},
        {"double", "Double kick", "Sixteenth notes on two bass drums, snare on 2 and 4.", 4, 4,
         "XxxxXxxxXxxxXxxx", "....X.......X...", nullptr, nullptr, "X...X...X...X...", nullptr, nullptr, nullptr},
        {"blast", "Blast beat", "Kick and snare alternating on sixteenths. Extreme metal.", 4, 4,
         "X.X.X.X.X.X.X.X.", ".X.X.X.X.X.X.X.X", nullptr, nullptr, "X.x.X.x.X.x.X.x.", nullptr, nullptr, nullptr},
    };
    return patterns;
}

namespace {

float velocityOf(const char* lane, int step) {
    if (!lane) return 0.0f;
    switch (lane[step]) {
        case 'X': return 1.0f;
        case 'x': return 0.72f;
        case 'o': return 0.38f;
        default: return 0.0f;
    }
}

// pan -1 (left) .. +1 (right), from the listener's side of the kit
// overall kit level at a volume of 0 dB: about -14 to -24 dB RMS depending on the pattern, peaks below -1 dBFS
constexpr float kKitGain = 0.5f;

constexpr float kPan[DrumMachine::kVoices] = {0.0f, 0.05f, 0.3f, 0.3f, -0.35f, 0.4f, -0.2f, 0.3f};

}  // namespace

void DrumMachine::prepare(double sampleRate) {
    sr_ = sampleRate;
    running_ = false;
    runningPub.store(false);
    for (Env* e : {&kickAmp_, &kickPitch_, &kickClick_, &snareTone_, &snareNoise_, &hatClosed_, &hatOpen_, &crash_, &ride_, &tomAmp_[0],
                   &tomAmp_[1], &tomPitch_[0], &tomPitch_[1]})
        e->v = 0.0f;
    snareHp_.setHighpass(1400.0, 0.7, sr_);
    snareLp_.setLowpass(9000.0, 0.7, sr_);
    hatHp_.setHighpass(7200.0, 0.9, sr_);
    crashHp_.setHighpass(3800.0, 0.7, sr_);
    crashLp_.setLowpass(13000.0, 0.7, sr_);
    rideBp_.setBandpass(5200.0, 0.9, sr_);
    clickHp_.setHighpass(2500.0, 0.7, sr_);
    // inharmonic square-wave cluster (the classic analog cymbal source)
    static const float metal[6] = {205.3f, 304.4f, 369.6f, 522.7f, 540.0f, 800.0f};
    for (int i = 0; i < 6; ++i) metalInc_[i] = float(metal[i] * 1.7 / sr_);
    level_ = gain.load();
}

double DrumMachine::barFrames(double bpm) const {
    const auto& list = drumPatterns();
    const DrumPattern& p = list[size_t(clampv(running_ ? current_ : pattern.load(std::memory_order_relaxed), 0, int(list.size()) - 1))];
    return sr_ * 60.0 / std::max(1.0, bpm) * p.beatsPerBar;
}

void DrumMachine::hit(int voice, float v) {
    switch (voice) {
        case Kick:
            kickAmp_.hit(v, coef(0.30f));
            kickPitch_.hit(1.0f, coef(0.032f));
            kickClick_.hit(v, coef(0.0025f));
            kickPhase_ = 0.0f;
            break;
        case Snare:
            snareTone_.hit(v, coef(0.075f));
            snareNoise_.hit(v, coef(0.16f));
            snarePhase1_ = snarePhase2_ = 0.0f;
            break;
        case HatClosed:
            hatClosed_.hit(v, coef(0.038f));
            hatOpen_.k = coef(0.010f);  // a closed hi-hat chokes the open one
            break;
        case HatOpen: hatOpen_.hit(v, coef(0.30f)); break;
        case Crash: crash_.hit(v, coef(1.25f)); break;
        case Ride: ride_.hit(v, coef(0.75f)); break;
        case TomHigh:
        case TomLow: {
            const int t = voice == TomHigh ? 0 : 1;
            tomAmp_[t].hit(v, coef(t == 0 ? 0.22f : 0.30f));
            tomPitch_[t].hit(1.0f, coef(0.06f));
            tomPhase_[t] = 0.0f;
            break;
        }
        default: break;
    }
}

void DrumMachine::triggerStep(int offset, Events& ev) {
    const auto& list = drumPatterns();
    if (step_ == 0) {
        current_ = clampv(pattern.load(std::memory_order_relaxed), 0, int(list.size()) - 1);  // changes wait for the bar line
        ev.barStart = offset;
    }
    const DrumPattern& p = list[size_t(current_)];
    const int spb = p.stepsPerBeat, total = p.beatsPerBar * spb;
    if (step_ % spb == 0 && ev.beats < 16) {
        ev.beatAt[ev.beats] = offset;
        ev.beatAccent[ev.beats] = step_ == 0;
        ++ev.beats;
    }
    // fill region: the end of every fourth bar
    const int fillLength = std::min(total - 1, spb == 1 ? 3 : 2 * spb);
    const bool fillBar = fills.load(std::memory_order_relaxed) && bar_ % 4 == 3;
    const int fillStart = total - fillLength;
    if (fillBar && step_ >= fillStart) {
        const int k = step_ - fillStart;
        const float v = 0.7f + 0.3f * float(k) / float(std::max(1, fillLength - 1));
        const int group = k * 3 / fillLength;
        hit(group == 0 ? Snare : (group == 1 ? TomHigh : TomLow), v);
        if (k == 0) hit(Kick, 0.8f);
        return;
    }
    if (bar_ % 4 == 0 && step_ == 0 && bar_ > 0) hit(Crash, 0.9f);  // the bar after a phrase opens with a crash
    const float kv = velocityOf(p.kick, step_);
    if (kv > 0.0f) hit(Kick, kv);
    const float sv = velocityOf(p.snare, step_);
    if (sv > 0.0f) hit(Snare, sv);
    const bool crashed = bar_ % 4 == 0 && step_ == 0 && bar_ > 0;
    const float hv = velocityOf(p.hat, step_);
    if (hv > 0.0f && !crashed) hit(HatClosed, hv);
    const float ov = velocityOf(p.openHat, step_);
    if (ov > 0.0f) hit(HatOpen, ov);
    const float rv = velocityOf(p.ride, step_);
    if (rv > 0.0f && !crashed) hit(Ride, rv);
    const float cv = velocityOf(p.crash, step_);
    if (cv > 0.0f) hit(Crash, cv);
    const float t1 = velocityOf(p.tomHigh, step_);
    if (t1 > 0.0f) hit(TomHigh, t1);
    const float t2 = velocityOf(p.tomLow, step_);
    if (t2 > 0.0f) hit(TomLow, t2);
}

void DrumMachine::render(float* l, float* r, int n, double bpm, Events& ev) {
    ev = Events();
    const bool wanted = on.load(std::memory_order_relaxed);
    if (wanted && !running_) {
        running_ = true;
        step_ = 0;
        bar_ = 0;
        untilStep_ = 0.0;
    } else if (!wanted && running_) {
        running_ = false;
    }
    const auto& list = drumPatterns();
    const float target = gain.load(std::memory_order_relaxed);
    const float sr = float(sr_);

    for (int i = 0; i < n; ++i) {
        if (running_) {
            while (untilStep_ <= 0.0) {
                triggerStep(i, ev);
                const DrumPattern& p = list[size_t(current_)];
                untilStep_ += sr_ * 60.0 / std::max(1.0, bpm) / p.stepsPerBeat;
                if (++step_ >= p.beatsPerBar * p.stepsPerBeat) {
                    step_ = 0;
                    ++bar_;
                }
            }
            untilStep_ -= 1.0;
        }
        level_ += 0.002f * (target - level_);

        float out[kVoices] = {};
        const float nz = noise();
        // kick: falling sine plus a short click
        if (kickAmp_.v > 1.0e-5f) {
            const float pitch = kickPitch_.next();
            kickPhase_ += kTwoPiF * (48.0f + 112.0f * pitch) / sr;
            if (kickPhase_ > kTwoPiF) kickPhase_ -= kTwoPiF;
            const float body = std::sin(kickPhase_) * kickAmp_.next();
            out[Kick] = fastTanh(1.8f * body) * 0.62f + clickHp_.process(nz) * kickClick_.next() * 0.25f;
        }
        // snare: two drum-head tones plus filtered noise
        if (snareNoise_.v > 1.0e-5f || snareTone_.v > 1.0e-5f) {
            snarePhase1_ += kTwoPiF * 185.0f / sr;
            snarePhase2_ += kTwoPiF * 330.0f / sr;
            if (snarePhase1_ > kTwoPiF) snarePhase1_ -= kTwoPiF;
            if (snarePhase2_ > kTwoPiF) snarePhase2_ -= kTwoPiF;
            const float tone = (std::sin(snarePhase1_) + 0.6f * std::sin(snarePhase2_)) * snareTone_.next();
            out[Snare] = 0.32f * tone + 0.55f * snareLp_.process(snareHp_.process(nz)) * snareNoise_.next();
        }
        // cymbals share one metallic source
        const bool cymbals = hatClosed_.v > 1.0e-5f || hatOpen_.v > 1.0e-5f || crash_.v > 1.0e-5f || ride_.v > 1.0e-5f;
        if (cymbals) {
            float metal = 0.0f;
            for (int m = 0; m < 6; ++m) {
                metalPhase_[m] += metalInc_[m];
                if (metalPhase_[m] >= 1.0f) metalPhase_[m] -= 1.0f;
                metal += metalPhase_[m] < 0.5f ? 1.0f : -1.0f;
            }
            metal *= 1.0f / 6.0f;
            const float hats = hatHp_.process(0.7f * metal + 0.45f * nz);
            out[HatClosed] = hats * hatClosed_.next() * 0.42f;
            out[HatOpen] = hats * hatOpen_.next() * 0.34f;
            out[Crash] = crashLp_.process(crashHp_.process(0.8f * nz + 0.35f * metal)) * crash_.next() * 0.34f;
            out[Ride] = rideBp_.process(0.65f * metal + 0.25f * nz) * ride_.next() * 0.5f;
        }
        // toms
        for (int t = 0; t < 2; ++t) {
            if (tomAmp_[t].v <= 1.0e-5f) continue;
            const float base = t == 0 ? 150.0f : 98.0f, sweep = t == 0 ? 70.0f : 50.0f;
            tomPhase_[t] += kTwoPiF * (base + sweep * tomPitch_[t].next()) / sr;
            if (tomPhase_[t] > kTwoPiF) tomPhase_[t] -= kTwoPiF;
            out[TomHigh + t] = std::sin(tomPhase_[t]) * tomAmp_[t].next() * 0.5f;
        }

        float sl = 0.0f, sr2 = 0.0f;
        for (int v = 0; v < kVoices; ++v) {
            sl += out[v] * std::min(1.0f, 1.0f - kPan[v]);
            sr2 += out[v] * std::min(1.0f, 1.0f + kPan[v]);
        }
        l[i] = sl * level_ * kKitGain;
        r[i] = sr2 * level_ * kKitGain;
    }

    ev.running = running_;
    ev.barFrames = barFrames(bpm);
    runningPub.store(running_, std::memory_order_relaxed);
    patternPub.store(running_ ? current_ : pattern.load(std::memory_order_relaxed), std::memory_order_relaxed);
    barPub.store(step_ == 0 && bar_ > 0 ? bar_ - 1 : bar_, std::memory_order_relaxed);  // the bar of the last step played
    if (running_) {
        const DrumPattern& p = list[size_t(current_)];
        const int lastStep = (step_ + p.beatsPerBar * p.stepsPerBeat - 1) % (p.beatsPerBar * p.stepsPerBeat);
        beatPub.store(lastStep / p.stepsPerBeat, std::memory_order_relaxed);
    }
}

}  // namespace bybobylab
