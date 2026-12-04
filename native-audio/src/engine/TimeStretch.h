// Byboby-lab - playback-speed processing for practice mode.
//
// Two modes, both pull-driven and allocation-free while running:
//   * pitch-preserving: WSOLA (waveform-similarity overlap-add). Segments of the input are
//     re-spaced in time; each new segment is placed where it best matches the natural
//     continuation of the previous one, so pitch stays put while tempo changes.
//   * varispeed: 4-point Hermite resampling (tape-style, pitch follows speed).
#pragma once

#include <algorithm>
#include <cmath>
#include <cstring>
#include <vector>

namespace bybobylab {

class TimeStretcher {
public:
    /// Supplies up to `frames` interleaved stereo frames; returns how many were written.
    using PullFn = size_t (*)(void* user, float* interleavedStereo, size_t frames);

    void prepare(double sampleRate) {
        hop_ = int(0.015 * sampleRate);
        window_ = hop_ * 2;
        search_ = int(0.012 * sampleRate);
        capacity_ = 16384;
        while (capacity_ < (window_ + search_ * 2) * 4) capacity_ *= 2;
        in_.assign(size_t(capacity_) * 2, 0.0f);
        mono_.assign(size_t(capacity_), 0.0f);
        ola_.assign(size_t(window_) * 2, 0.0f);
        ready_.assign(size_t(hop_) * 2, 0.0f);
        hann_.resize(size_t(window_));
        for (int i = 0; i < window_; ++i) hann_[size_t(i)] = 0.5f - 0.5f * std::cos(6.28318530718f * float(i) / float(window_));
        reset();
    }

    void reset() {
        count_ = 0;
        anaPos_ = 0.0;
        prevEnd_ = -1;
        readyPos_ = hop_;
        varPos_ = 1.0;
        std::fill(ola_.begin(), ola_.end(), 0.0f);
    }

    /// Input frames that have been pulled but not yet played (for position reporting).
    double bufferedFrames() const { return std::max(0.0, double(count_) - anaPos_); }

    void processStretch(float* outL, float* outR, int n, float rate, PullFn pull, void* user) {
        int done = 0;
        while (done < n) {
            if (readyPos_ >= hop_) synthesise(rate, pull, user);
            const int take = std::min(n - done, hop_ - readyPos_);
            for (int i = 0; i < take; ++i) {
                outL[done + i] = ready_[size_t(readyPos_ + i) * 2];
                outR[done + i] = ready_[size_t(readyPos_ + i) * 2 + 1];
            }
            readyPos_ += take;
            done += take;
        }
    }

    void processVarispeed(float* outL, float* outR, int n, float rate, PullFn pull, void* user) {
        for (int i = 0; i < n; ++i) {
            const int idx = int(varPos_);
            ensure(idx + 3, pull, user);
            const float f = float(varPos_ - double(idx));
            for (int c = 0; c < 2; ++c) {
                const float ym1 = in_[size_t(idx - 1) * 2 + c], y0 = in_[size_t(idx) * 2 + c];
                const float y1 = in_[size_t(idx + 1) * 2 + c], y2 = in_[size_t(idx + 2) * 2 + c];
                const float c1 = 0.5f * (y1 - ym1), c2 = ym1 - 2.5f * y0 + 2.0f * y1 - 0.5f * y2;
                const float c3 = 0.5f * (y2 - ym1) + 1.5f * (y0 - y1);
                (c == 0 ? outL : outR)[i] = ((c3 * f + c2) * f + c1) * f + y0;
            }
            varPos_ += rate;
            if (varPos_ > 8192.0) {
                const int drop = int(varPos_) - 1;
                discard(drop);
                varPos_ -= drop;
            }
        }
        anaPos_ = varPos_;
    }

private:
    /// Makes sure at least `frames` input frames are buffered (zero-padding if the source runs dry).
    void ensure(int frames, PullFn pull, void* user) {
        if (frames > capacity_) frames = capacity_;
        while (count_ < frames) {
            const size_t want = size_t(std::min(capacity_ - count_, std::max(frames - count_, 512)));
            const size_t got = pull(user, &in_[size_t(count_) * 2], want);
            if (got < want) std::memset(&in_[size_t(count_ + int(got)) * 2], 0, (want - got) * 2 * sizeof(float));
            for (size_t i = 0; i < want; ++i) {
                const size_t at = size_t(count_) + i;
                mono_[at] = 0.5f * (in_[at * 2] + in_[at * 2 + 1]);
            }
            count_ += int(want);
        }
    }

    void discard(int frames) {
        if (frames <= 0) return;
        if (frames > count_) frames = count_;
        std::memmove(&in_[0], &in_[size_t(frames) * 2], size_t(count_ - frames) * 2 * sizeof(float));
        std::memmove(&mono_[0], &mono_[size_t(frames)], size_t(count_ - frames) * sizeof(float));
        count_ -= frames;
    }

    void synthesise(float rate, PullFn pull, void* user) {
        int nominal = int(anaPos_);
        // keep the buffer compact: everything before the earliest position we may still read can go
        const int keepFrom = std::max(0, std::min(nominal - search_, prevEnd_ < 0 ? nominal : prevEnd_) - 8);
        if (keepFrom > capacity_ / 4) {
            discard(keepFrom);
            anaPos_ -= keepFrom;
            nominal -= keepFrom;
            if (prevEnd_ >= 0) prevEnd_ -= keepFrom;
        }
        const int lo = std::max(0, nominal - search_), hi = nominal + search_;
        ensure(std::max(hi, std::max(prevEnd_, 0)) + window_ + 4, pull, user);

        int chosen = nominal;
        if (prevEnd_ >= 0 && prevEnd_ + window_ <= count_) {
            // find the candidate that continues the previous segment most naturally
            const float* ref = &mono_[size_t(prevEnd_)];
            float best = -1.0e30f;
            for (int c = lo; c <= hi; c += 2) {
                if (c + window_ > count_) break;
                const float* cand = &mono_[size_t(c)];
                float corr = 0.0f, energy = 1.0e-9f;
                for (int k = 0; k < hop_; k += 4) {
                    corr += ref[k] * cand[k];
                    energy += cand[k] * cand[k];
                }
                const float score = corr / std::sqrt(energy);
                if (score > best) {
                    best = score;
                    chosen = c;
                }
            }
        }
        for (int i = 0; i < window_; ++i) {
            const float w = hann_[size_t(i)];
            ola_[size_t(i) * 2] += w * in_[size_t(chosen + i) * 2];
            ola_[size_t(i) * 2 + 1] += w * in_[size_t(chosen + i) * 2 + 1];
        }
        std::memcpy(ready_.data(), ola_.data(), size_t(hop_) * 2 * sizeof(float));
        std::memmove(&ola_[0], &ola_[size_t(hop_) * 2], size_t(hop_) * 2 * sizeof(float));
        std::memset(&ola_[size_t(hop_) * 2], 0, size_t(hop_) * 2 * sizeof(float));
        readyPos_ = 0;
        prevEnd_ = chosen + hop_;
        anaPos_ += double(hop_) * double(rate);
    }

    int hop_ = 720, window_ = 1440, search_ = 576, capacity_ = 16384;
    std::vector<float> in_, mono_, ola_, ready_, hann_;
    int count_ = 0, prevEnd_ = -1, readyPos_ = 0;
    double anaPos_ = 0.0, varPos_ = 1.0;
};

}  // namespace bybobylab
