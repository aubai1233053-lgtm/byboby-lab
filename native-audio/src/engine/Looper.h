// Byboby-lab - phrase looper for practice.
//
// One stereo loop of up to 60 seconds, recorded from the guitar rig's output (before the guitar volume),
// played back into the master bus. The recorder never sees the loop.
//
//   Empty --press--> Recording --press--> Playing --press--> Overdubbing --press--> Playing ...
//   stop: -> Stopped (the loop is kept), press in Stopped plays it from the start; clear: -> Empty.
//   undo: takes back the last overdub; pressed again it puts it back (redo).
//
// With sync on and the drums running, recording and playback start on the next bar line and a loop is
// closed on a whole number of bars (pressing late folds the overhang into the start of the loop).
//
// Memory (about 46 MB at 48 kHz) is allocated on a control thread the first time the looper is used and
// handed to the audio thread through an atomic exchange. Undo swaps the changed range back in pieces of
// half a second per callback, starting at the play head, so no single callback does much work.
#pragma once

#include <atomic>
#include <cstdint>
#include <vector>

#include "../core/Realtime.h"

namespace bybobylab {

struct LoopMemory final : Retirable {
    LoopMemory(double sampleRate, double seconds);
    double sampleRate;
    int64_t capacity;
    std::vector<float> l, r, ul, ur;  // the loop and the undo layer
};

class Looper {
public:
    static constexpr double kMaxSeconds = 60.0;
    enum State { Empty = 0, Recording = 1, Playing = 2, Overdubbing = 3, Stopped = 4 };
    enum Command { CmdPress = 1, CmdStop = 2, CmdClear = 3, CmdUndo = 4 };
    enum Waiting { NotWaiting = 0, WaitingToRecord = 1, WaitingToClose = 2, WaitingToPlay = 3 };
    enum UndoState { NoUndo = 0, CanUndo = 1, CanRedo = 2 };

    /// Bar information from the drum machine for the current block.
    struct Sync {
        bool active = false;      // drums running and sync switched on
        double barFrames = 0.0;
        int barStart = -1;        // offset of a bar line inside the block, or -1
    };

    /// Control thread, audio stopped (sample-rate change): playback stops, the content is kept if the memory is.
    void prepare(double sampleRate);

    LoopMemory* memory() const { return mem_; }
    /// Audio thread (or a control thread while the audio is stopped). The previous memory is returned to the caller.
    LoopMemory* adopt(LoopMemory* m);

    /// Audio thread: queue a command; it is carried out at the start of the next process() call.
    void command(int cmd);

    /// Audio thread. in = the guitar to record, out = the loop playback (overwritten).
    void process(const float* inL, const float* inR, float* outL, float* outR, int n, const Sync& sync);

    // ---- control ----
    std::atomic<float> level{1.0f};
    std::atomic<bool> syncEnabled{true};

    // ---- published by the audio thread ----
    std::atomic<int> statePub{Empty}, waitingPub{NotWaiting}, undoPub{NoUndo};
    std::atomic<int64_t> positionPub{0}, lengthPub{0}, recordedPub{0};
    std::atomic<bool> busyPub{false};  // an undo / redo is being applied

private:
    void handle(int cmd, const Sync& sync, bool& keep);
    void startRecording();
    void closeLoop(int64_t length);
    void startOverdub();
    void endOverdub();
    void stopPlayback();
    void runSwap();

    double sr_ = 48000.0;
    LoopMemory* mem_ = nullptr;
    int state_ = Empty, waiting_ = NotWaiting, undo_ = NoUndo;
    int64_t len_ = 0, pos_ = 0, recorded_ = 0, closeAt_ = -1;
    int64_t odStart_ = 0, odCovered_ = 0, undoStart_ = 0, undoLen_ = 0;
    int64_t swapLen_ = 0, swapDone_ = 0, swapFrom_ = 0;
    int64_t tail_ = 0, tailTotal_ = 1;  // fade-out after stop
    float gain_ = 1.0f;
    int cmds_[16] = {};
    int cmdCount_ = 0;
};

}  // namespace bybobylab
