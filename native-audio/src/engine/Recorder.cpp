#include "Recorder.h"

#include <chrono>

namespace bybobylab {

Recorder::Recorder() {
    diRing_.resize(1 << 20);    // > 5 s of stereo at 96 kHz between writer wake-ups
    procRing_.resize(1 << 20);
    scratch_.assign(1 << 15, 0.0f);
    interleave_.assign(size_t(8192) * 2, 0.0f);
}

Recorder::~Recorder() {
    if (open_.load()) stop();
}

bool Recorder::start(const RecordConfig& config, std::string& error) {
    if (open_.load()) {
        error = "A recording is already in progress";
        return false;
    }
    if (config.diPath.empty() && config.processedPath.empty()) {
        error = "No recording target was specified";
        return false;
    }
    config_ = config;
    if (!config.diPath.empty() && !diWriter_.open(config.diPath, config.sampleRate, config.diStereo ? 2 : 1, config.bitDepth, error))
        return false;
    if (!config.processedPath.empty() && !procWriter_.open(config.processedPath, config.sampleRate, 2, config.bitDepth, error)) {
        diWriter_.close();
        return false;
    }
    diRing_.resize(diRing_.capacity());
    procRing_.resize(procRing_.capacity());
    captured_.store(0);
    dropped_.store(0);
    stopping_.store(false);
    open_.store(true);
    thread_ = std::thread([this] { writerLoop(); });
    return true;
}

RecordResult Recorder::stop() {
    RecordResult r;
    if (!open_.load()) {
        r.error = "No recording in progress";
        return r;
    }
    stopping_.store(true);
    if (thread_.joinable()) thread_.join();
    r.frames = std::max(diWriter_.framesWritten(), procWriter_.framesWritten());
    if (diWriter_.isOpen()) r.diPath = config_.diPath;
    if (procWriter_.isOpen()) r.processedPath = config_.processedPath;
    diWriter_.close();
    procWriter_.close();
    r.droppedFrames = dropped_.load();
    r.ok = true;
    open_.store(false);
    return r;
}

void Recorder::pushDi(const float* first, const float* second, int n) {
    if (!diWriter_.isOpen()) {
        if (!procWriter_.isOpen()) return;
    } else if (config_.diStereo) {
        int done = 0;
        while (done < n) {
            const int c = std::min(n - done, int(interleave_.size() / 2));
            for (int i = 0; i < c; ++i) {
                interleave_[size_t(i) * 2] = first[done + i];
                interleave_[size_t(i) * 2 + 1] = second ? second[done + i] : first[done + i];
            }
            const size_t wrote = diRing_.write(interleave_.data(), size_t(c) * 2);
            if (wrote < size_t(c) * 2) dropped_.fetch_add(int64_t(c) - int64_t(wrote / 2), std::memory_order_relaxed);
            done += c;
        }
    } else {
        const size_t wrote = diRing_.write(first, size_t(n));
        if (wrote < size_t(n)) dropped_.fetch_add(int64_t(n) - int64_t(wrote), std::memory_order_relaxed);
    }
    captured_.fetch_add(n, std::memory_order_relaxed);
}

void Recorder::pushProcessed(const float* left, const float* right, int n) {
    if (!procWriter_.isOpen()) return;
    int done = 0;
    while (done < n) {
        const int c = std::min(n - done, int(interleave_.size() / 2));
        for (int i = 0; i < c; ++i) {
            interleave_[size_t(i) * 2] = left[done + i];
            interleave_[size_t(i) * 2 + 1] = right[done + i];
        }
        const size_t wrote = procRing_.write(interleave_.data(), size_t(c) * 2);
        if (wrote < size_t(c) * 2 && !diWriter_.isOpen()) dropped_.fetch_add(int64_t(c) - int64_t(wrote / 2), std::memory_order_relaxed);
        done += c;
    }
}

void Recorder::drain(SampleRing& ring, WavWriter& writer, int channels) {
    if (!writer.isOpen()) return;
    for (;;) {
        size_t want = std::min(ring.available(), scratch_.size());
        want -= want % size_t(channels);
        if (want == 0) break;
        const size_t got = ring.read(scratch_.data(), want);
        writer.write(scratch_.data(), int64_t(got / size_t(channels)));
    }
}

void Recorder::writerLoop() {
    for (;;) {
        const bool last = stopping_.load();
        drain(diRing_, diWriter_, config_.diStereo ? 2 : 1);
        drain(procRing_, procWriter_, 2);
        if (last) break;
        std::this_thread::sleep_for(std::chrono::milliseconds(15));
    }
}

}  // namespace bybobylab
