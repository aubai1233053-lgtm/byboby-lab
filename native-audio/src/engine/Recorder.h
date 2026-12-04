// Byboby-lab - recorder. The audio thread pushes samples into lock-free rings; a writer thread drains
// them to WAV files. Up to two files are written at once: the dry input (DI) and the processed signal.
#pragma once

#include <atomic>
#include <string>
#include <thread>

#include "../core/Realtime.h"
#include "../io/AudioFile.h"

namespace bybobylab {

struct RecordConfig {
    std::string diPath;         // dry input after input gain; empty = not recorded
    std::string processedPath;  // rig output (stereo); empty = not recorded
    bool diStereo = false;      // record input channels 1+2 as a stereo file instead of the selected mono channel
    int bitDepth = 24;          // 16, 24 or 32 (float)
    int sampleRate = 48000;
};

struct RecordResult {
    std::string diPath, processedPath;
    int64_t frames = 0;
    int64_t droppedFrames = 0;
    bool ok = false;
    std::string error;
};

class Recorder {
public:
    Recorder();
    ~Recorder();

    /// Control thread: creates the files and starts the writer thread.
    bool start(const RecordConfig& config, std::string& error);
    /// Control thread: flushes, finalises the files and returns what was written.
    RecordResult stop();
    bool isOpen() const { return open_.load(); }

    /// Audio thread. `second` may be null when the DI is mono.
    void pushDi(const float* first, const float* second, int n);
    void pushProcessed(const float* left, const float* right, int n);

    int64_t framesCaptured() const { return captured_.load(std::memory_order_relaxed); }

private:
    void writerLoop();
    void drain(SampleRing& ring, WavWriter& writer, int channels);

    RecordConfig config_;
    SampleRing diRing_, procRing_;
    WavWriter diWriter_, procWriter_;
    std::thread thread_;
    std::atomic<bool> open_{false}, stopping_{false};
    std::atomic<int64_t> captured_{0}, dropped_{0};
    std::vector<float> scratch_, interleave_;
};

}  // namespace bybobylab
