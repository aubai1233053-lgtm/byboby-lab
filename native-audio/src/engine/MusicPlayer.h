// Byboby-lab - music playback path: file -> decoder thread -> lock-free ring -> (speed) -> 10-band EQ -> volume.
//
// The audio thread never touches the decoder. A dedicated thread keeps a quarter of a second of
// decoded audio in a ring buffer; seeks, loop jumps, gapless track changes and end-of-stream are
// communicated through position-stamped markers so that every transition lands on the exact frame.
#pragma once

#include <atomic>
#include <condition_variable>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "../core/Dsp.h"
#include "../core/Realtime.h"
#include "../io/AudioFile.h"
#include "TimeStretch.h"

namespace bybobylab {

class MusicPlayer {
public:
    enum State { Stopped = 0, Playing = 1, Paused = 2, Ended = 3 };
    static constexpr int kEqBands = 10;
    static constexpr int kSpectrumSize = 4096;
    static const float kEqFrequencies[kEqBands];

    MusicPlayer();
    ~MusicPlayer();

    /// Control thread. Must be called before process(); re-opens the current file if the rate changed.
    void prepare(double sampleRate);

    bool open(const std::string& path, bool autoPlay, double startSeconds, std::string& error, AudioFileInfo* info);
    /// Pre-opens the track that should follow the current one without a gap ("" clears it).
    void queueNext(const std::string& path);
    void play();
    void pause();
    void stop();
    void close();
    void seek(double seconds);
    void setLoop(bool on, double startSeconds, double endSeconds);
    void setSpeed(float rate, bool preservePitch);
    void setVolume(float linear) { volume_.store(clampv(linear, 0.0f, 2.0f)); }
    void setEq(bool enabled, float preampDb, const float* gainsDb);

    /// Audio thread. Overwrites outL / outR with n frames.
    void process(float* outL, float* outR, int n);

    int state() const { return state_.load(); }
    double positionSeconds() const;
    double durationSeconds() const;
    /// Incremented every time playback crosses into a new track (open or gapless transition).
    int trackSerial() const { return serial_.load(); }
    int underruns() const { return underruns_.load(); }
    bool hasQueuedNext() const { return nextQueued_.load(); }

    /// Copies the most recent `n` post-EQ mono samples (for the spectrum display). Any thread.
    void copyRecent(float* dst, int n) const;

    std::atomic<float> peakL{0.0f}, peakR{0.0f};

private:
    struct Marker {
        uint64_t at;      // absolute ring position (samples) where the event takes effect
        int type;         // MarkerType
        int64_t position; // new playback position in frames
        int64_t duration; // duration of the new track (NextTrack / Seek after open)
        uint32_t seq;
        bool newTrack;
    };
    enum MarkerType { Jump, NextTrack, End, SeekMark };

    void decoderLoop();
    void decodeChunk();
    void applyMarker(const Marker& m);
    size_t pull(float* interleaved, size_t frames);
    static size_t pullThunk(void* user, float* interleaved, size_t frames) {
        return static_cast<MusicPlayer*>(user)->pull(interleaved, frames);
    }
    void updateEq();

    double sr_ = 48000.0;
    bool prepared_ = false;

    // ---- decoder thread state (cur_/next_ are touched by the decoder thread only) ----
    std::thread thread_;
    std::mutex mx_;
    std::recursive_mutex ctl_;  // serialises control-thread calls (open, prepare, transport); never taken by the audio or decoder thread
    std::condition_variable cv_;
    bool quit_ = false;
    std::unique_ptr<AudioSource> cur_, next_;
    std::unique_ptr<AudioSource> pendingSource_, pendingNext_;
    bool hasPendingSource_ = false, hasPendingNext_ = false, closeRequested_ = false;
    int64_t pendingStart_ = 0;
    int64_t seekRequest_ = -1;
    int64_t decodePos_ = 0;
    bool eof_ = true;
    uint32_t seekSeq_ = 0;
    std::vector<float> chunk_;
    std::string path_;

    std::atomic<bool> loopOn_{false};
    std::atomic<int64_t> loopStart_{0}, loopEnd_{0};
    std::atomic<bool> nextQueued_{false};

    // ---- shared ----
    SampleRing ring_;
    SpscQueue<Marker> markers_{64};
    std::atomic<uint64_t> discardUntil_{0};
    std::atomic<uint32_t> discardSeq_{0};

    std::atomic<int> state_{Stopped};
    std::atomic<bool> playing_{false};
    std::atomic<int64_t> posFrames_{0}, durationFrames_{0};
    std::atomic<int> serial_{0}, underruns_{0};
    std::atomic<float> volume_{1.0f}, speed_{1.0f};
    std::atomic<bool> preservePitch_{true};
    std::atomic<bool> eqEnabled_{false};
    std::atomic<float> eqPreamp_{0.0f};
    std::atomic<float> eqGains_[kEqBands];

    // ---- audio thread state ----
    uint32_t lastSeq_ = 0;
    float gain_ = 0.0f, vol_ = 1.0f, eqMix_ = 0.0f, preamp_ = 1.0f;
    int mode_ = 0;  // 0 direct, 1 stretch, 2 varispeed
    TimeStretcher stretcher_;
    std::vector<float> scratch_;
    Biquad eq_[kEqBands][2];
    float eqApplied_[kEqBands];
    bool ended_ = false;
    bool flowing_ = false;  // audio has been delivered since the last open / seek / underrun

    mutable std::vector<float> recent_;
    std::atomic<uint32_t> recentPos_{0};
};

}  // namespace bybobylab
