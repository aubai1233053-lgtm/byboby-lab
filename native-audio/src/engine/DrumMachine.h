// Byboby-lab - practice drum machine.
//
// A small synthesized kit (kick, snare, closed and open hi-hat, crash, ride, two toms - no samples)
// playing one-bar patterns at the engine tempo. Every fourth bar can end in a fill, and the bar after
// a fill starts with a crash. Pattern changes wait for the next bar line. The drums go to the master
// bus only: the recorder never sees them.
//
// Threads: control threads write the atomics; render() runs on the audio thread and never allocates.
#pragma once

#include <atomic>
#include <cstdint>
#include <vector>

#include "../core/Dsp.h"

namespace bybobylab {

/// One pattern: lanes are strings with one character per step ('X' accent, 'x' normal, 'o' ghost note,
/// '.' rest), one bar long. A lane may be null.
struct DrumPattern {
    const char* id;
    const char* name;
    const char* summary;
    int beatsPerBar;
    int stepsPerBeat;
    const char* kick;
    const char* snare;
    const char* hat;
    const char* openHat;
    const char* ride;
    const char* crash;
    const char* tomHigh;
    const char* tomLow;
};

const std::vector<DrumPattern>& drumPatterns();

class DrumMachine {
public:
    enum Voice { Kick, Snare, HatClosed, HatOpen, Crash, Ride, TomHigh, TomLow, kVoices };

    /// What happened during one render() call, for the metronome and the looper.
    struct Events {
        int barStart = -1;       // offset of a bar line inside the block, or -1
        int beats = 0;           // beat onsets inside the block
        int beatAt[16] = {};
        bool beatAccent[16] = {};
        bool running = false;
        double barFrames = 0.0;  // length of a bar at the current tempo and pattern
    };

    void prepare(double sampleRate);

    /// Audio thread. Writes n frames of drums into l / r (overwrites).
    void render(float* l, float* r, int n, double bpm, Events& ev);

    /// Length of one bar of the current pattern at `bpm`, in frames.
    double barFrames(double bpm) const;

    // ---- control (any thread) ----
    std::atomic<bool> on{false};
    std::atomic<int> pattern{0};
    std::atomic<float> gain{0.5f};
    std::atomic<bool> fills{true};

    // ---- published by the audio thread ----
    std::atomic<bool> runningPub{false};
    std::atomic<int> patternPub{0}, barPub{0}, beatPub{0};

private:
    struct Env {
        float v = 0.0f, k = 0.0f;
        inline void hit(float amp, float coef) {
            v = amp;
            k = coef;
        }
        inline float next() {
            const float o = v;
            v *= k;
            return o;
        }
    };

    void triggerStep(int offset, Events& ev);
    void hit(int voice, float velocity);
    float coef(float seconds) const { return std::exp(-1.0f / (seconds * float(sr_))); }
    inline float noise() {
        rng_ ^= rng_ << 13;
        rng_ ^= rng_ >> 17;
        rng_ ^= rng_ << 5;
        return float(int32_t(rng_)) * (1.0f / 2147483648.0f);
    }

    double sr_ = 48000.0;
    bool running_ = false;
    int current_ = 0, step_ = 0, bar_ = 0;
    double untilStep_ = 0.0;
    float level_ = 0.5f;
    uint32_t rng_ = 0x9E3779B9u;

    // voices
    Env kickAmp_, kickPitch_, kickClick_;
    float kickPhase_ = 0.0f;
    Env snareTone_, snareNoise_;
    float snarePhase1_ = 0.0f, snarePhase2_ = 0.0f;
    Env hatClosed_, hatOpen_, crash_, ride_;
    Env tomAmp_[2], tomPitch_[2];
    float tomPhase_[2] = {0.0f, 0.0f};
    float metalPhase_[6] = {};
    float metalInc_[6] = {};
    Biquad snareHp_, snareLp_, hatHp_, crashHp_, crashLp_, rideBp_, clickHp_;
};

}  // namespace bybobylab
