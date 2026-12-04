#include "Looper.h"

#include <algorithm>
#include <cmath>

namespace bybobylab {

LoopMemory::LoopMemory(double rate, double seconds) : sampleRate(rate), capacity(int64_t(rate * seconds)) {
    for (auto* v : {&l, &r, &ul, &ur}) v->assign(size_t(capacity), 0.0f);
}

void Looper::prepare(double sampleRate) {
    sr_ = sampleRate;
    if (!mem_ || mem_->sampleRate != sampleRate) {
        state_ = Empty;
        len_ = 0;
        undo_ = NoUndo;
    } else if (state_ == Playing || state_ == Overdubbing) {
        if (state_ == Overdubbing) endOverdub();
        state_ = Stopped;
    } else if (state_ == Recording) {
        state_ = Empty;
    }
    waiting_ = NotWaiting;
    closeAt_ = -1;
    pos_ = 0;
    tail_ = 0;
    swapLen_ = swapDone_ = 0;
    cmdCount_ = 0;
    gain_ = level.load();
    statePub.store(state_);
    waitingPub.store(waiting_);
    undoPub.store(undo_);
    lengthPub.store(len_);
    positionPub.store(0);
    busyPub.store(false);
}

LoopMemory* Looper::adopt(LoopMemory* m) {
    LoopMemory* old = mem_;
    mem_ = m;
    if (!old || !m || old->sampleRate != m->sampleRate) {
        state_ = Empty;
        len_ = pos_ = recorded_ = 0;
        undo_ = NoUndo;
        waiting_ = NotWaiting;
        swapLen_ = swapDone_ = 0;
    }
    return old;
}

void Looper::command(int cmd) {
    if (cmdCount_ < 16) cmds_[cmdCount_++] = cmd;
}

void Looper::startRecording() {
    state_ = Recording;
    recorded_ = 0;
    closeAt_ = -1;
    undo_ = NoUndo;
    waiting_ = NotWaiting;
}

void Looper::closeLoop(int64_t length) {
    LoopMemory& m = *mem_;
    length = std::min(length, recorded_);
    if (length < int64_t(sr_ * 0.05)) {  // too short to be a loop: treat it as a slip of the foot
        state_ = Empty;
        len_ = 0;
        waiting_ = NotWaiting;
        return;
    }
    // material recorded past the end of the loop continues over its start
    const int64_t extra = std::min(recorded_ - length, length);
    for (int64_t k = 0; k < extra; ++k) {
        m.l[size_t(k)] += m.l[size_t(length + k)];
        m.r[size_t(k)] += m.r[size_t(length + k)];
    }
    // short fades at both ends keep the seam from clicking
    const int64_t fade = std::min<int64_t>(int64_t(sr_ * 0.004), length / 8);
    for (int64_t k = 0; k < fade; ++k) {
        const float g = float(k) / float(fade);
        m.l[size_t(k)] *= g;
        m.r[size_t(k)] *= g;
        m.l[size_t(length - 1 - k)] *= g;
        m.r[size_t(length - 1 - k)] *= g;
    }
    len_ = length;
    pos_ = extra % length;
    state_ = Playing;
    waiting_ = NotWaiting;
    closeAt_ = -1;
}

void Looper::startOverdub() {
    state_ = Overdubbing;
    odStart_ = pos_;
    odCovered_ = 0;
}

void Looper::endOverdub() {
    state_ = Playing;
    undoStart_ = odStart_;
    undoLen_ = std::min(odCovered_, len_);
    undo_ = undoLen_ > 0 ? CanUndo : undo_;
}

void Looper::stopPlayback() {
    state_ = Stopped;
    tailTotal_ = std::max<int64_t>(1, int64_t(sr_ * 0.012));
    tail_ = tailTotal_;
}

void Looper::handle(int cmd, const Sync& sync, bool& keep) {
    keep = false;
    const bool swapping = swapLen_ > 0;
    switch (cmd) {
        case CmdPress:
            if (swapping && (state_ == Playing || state_ == Stopped)) {
                keep = true;  // wait until the undo has been applied
                return;
            }
            if (waiting_ == WaitingToRecord || waiting_ == WaitingToPlay) {  // second press cancels the wait
                waiting_ = NotWaiting;
                return;
            }
            switch (state_) {
                case Empty:
                    if (sync.active) waiting_ = WaitingToRecord;
                    else startRecording();
                    break;
                case Recording:
                    if (closeAt_ >= 0) break;
                    if (sync.active && sync.barFrames > 1.0) {
                        const int64_t bars = std::max<int64_t>(1, std::llround(double(recorded_) / sync.barFrames));
                        const int64_t target = std::llround(double(bars) * sync.barFrames);
                        if (target > recorded_) {
                            closeAt_ = target;
                            waiting_ = WaitingToClose;
                        } else {
                            closeLoop(target);
                        }
                    } else {
                        closeLoop(recorded_);
                    }
                    break;
                case Playing: startOverdub(); break;
                case Overdubbing: endOverdub(); break;
                case Stopped:
                    if (sync.active) {
                        waiting_ = WaitingToPlay;
                    } else {
                        pos_ = 0;
                        state_ = Playing;
                        tail_ = 0;
                    }
                    break;
                default: break;
            }
            break;
        case CmdStop:
            if (state_ == Recording) {
                closeLoop(closeAt_ >= 0 ? std::min(closeAt_, recorded_) : recorded_);
                if (state_ == Playing) stopPlayback();
            } else if (state_ == Overdubbing) {
                endOverdub();
                stopPlayback();
            } else if (state_ == Playing) {
                stopPlayback();
            }
            waiting_ = NotWaiting;
            break;
        case CmdClear:
            state_ = Empty;
            len_ = pos_ = recorded_ = 0;
            undo_ = NoUndo;
            waiting_ = NotWaiting;
            closeAt_ = -1;
            swapLen_ = swapDone_ = 0;
            tail_ = 0;
            break;
        case CmdUndo:
            if (swapping) {
                keep = true;
                return;
            }
            if (state_ == Overdubbing) endOverdub();
            if (undo_ != NoUndo && len_ > 0 && undoLen_ > 0) {
                swapLen_ = undoLen_;
                swapDone_ = 0;
                // start at the play head so that what plays next is already the restored version
                const int64_t rel = ((pos_ - undoStart_) % len_ + len_) % len_;
                swapFrom_ = rel < undoLen_ ? rel : 0;
            }
            break;
        default: break;
    }
}

void Looper::runSwap() {
    if (swapLen_ <= 0 || !mem_ || len_ <= 0) return;
    LoopMemory& m = *mem_;
    const int64_t chunk = std::max<int64_t>(1024, int64_t(sr_ * 0.5));
    const int64_t end = std::min(swapLen_, swapDone_ + chunk);
    for (int64_t k = swapDone_; k < end; ++k) {
        const int64_t idx = (swapFrom_ + k) % swapLen_;
        const size_t p = size_t((undoStart_ + idx) % len_);
        std::swap(m.l[p], m.ul[p]);
        std::swap(m.r[p], m.ur[p]);
    }
    swapDone_ = end;
    if (swapDone_ >= swapLen_) {
        swapLen_ = swapDone_ = 0;
        undo_ = undo_ == CanUndo ? CanRedo : CanUndo;
    }
}

void Looper::process(const float* inL, const float* inR, float* outL, float* outR, int n, const Sync& sync) {
    std::fill(outL, outL + n, 0.0f);
    std::fill(outR, outR + n, 0.0f);
    if (!mem_) {
        cmdCount_ = 0;
        return;
    }
    LoopMemory& m = *mem_;

    // commands (a command that has to wait stays queued)
    int kept[16], keptCount = 0;
    for (int c = 0; c < cmdCount_; ++c) {
        bool keep = false;
        handle(cmds_[c], sync, keep);
        if (keep) kept[keptCount++] = cmds_[c];
    }
    for (int c = 0; c < keptCount; ++c) cmds_[c] = kept[c];
    cmdCount_ = keptCount;
    if (!sync.active && (waiting_ == WaitingToRecord || waiting_ == WaitingToPlay)) {
        // the drums stopped while we were waiting for their bar line: start now
        if (waiting_ == WaitingToRecord) startRecording();
        else {
            pos_ = 0;
            state_ = Playing;
            tail_ = 0;
        }
        waiting_ = NotWaiting;
    }

    const float target = level.load(std::memory_order_relaxed);
    for (int i = 0; i < n; ++i) {
        if (i == sync.barStart) {
            if (waiting_ == WaitingToRecord) {
                startRecording();
            } else if (waiting_ == WaitingToPlay) {
                pos_ = 0;
                state_ = Playing;
                tail_ = 0;
                waiting_ = NotWaiting;
            }
        }
        gain_ += 0.002f * (target - gain_);
        switch (state_) {
            case Recording:
                if (recorded_ < m.capacity) {
                    m.l[size_t(recorded_)] = inL[i];
                    m.r[size_t(recorded_)] = inR[i];
                    ++recorded_;
                }
                if ((closeAt_ >= 0 && recorded_ >= closeAt_) || recorded_ >= m.capacity) {
                    int64_t length = recorded_;
                    if (sync.active && sync.barFrames > 1.0 && closeAt_ < 0)  // ran out of memory: keep whole bars
                        length = std::max<int64_t>(1, int64_t(double(recorded_) / sync.barFrames)) * std::llround(sync.barFrames);
                    closeLoop(length);
                }
                break;
            case Playing:
            case Overdubbing: {
                const size_t p = size_t(pos_);
                outL[i] = m.l[p] * gain_;
                outR[i] = m.r[p] * gain_;
                if (state_ == Overdubbing) {
                    if (odCovered_ < len_) {
                        m.ul[p] = m.l[p];
                        m.ur[p] = m.r[p];
                        ++odCovered_;
                    }
                    m.l[p] += inL[i];
                    m.r[p] += inR[i];
                }
                if (++pos_ >= len_) pos_ = 0;
                break;
            }
            case Stopped:
                if (tail_ > 0 && len_ > 0) {
                    const float g = gain_ * float(tail_) / float(tailTotal_);
                    outL[i] = m.l[size_t(pos_)] * g;
                    outR[i] = m.r[size_t(pos_)] * g;
                    if (++pos_ >= len_) pos_ = 0;
                    if (--tail_ == 0) pos_ = 0;
                }
                break;
            default: break;
        }
    }
    runSwap();

    statePub.store(state_, std::memory_order_relaxed);
    waitingPub.store(waiting_, std::memory_order_relaxed);
    undoPub.store(undo_, std::memory_order_relaxed);
    positionPub.store(state_ == Recording ? recorded_ : pos_, std::memory_order_relaxed);
    lengthPub.store(len_, std::memory_order_relaxed);
    recordedPub.store(recorded_, std::memory_order_relaxed);
    busyPub.store(swapLen_ > 0, std::memory_order_relaxed);
}

}  // namespace bybobylab
