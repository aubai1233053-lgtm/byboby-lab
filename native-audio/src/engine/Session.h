// Byboby-lab - multitrack session playback: tracks of audio clips, per-track rig (insert effects),
// volume / pan / mute / solo, mixed sample-accurately at a transport position supplied by the engine.
//
// JSON layout (times in seconds, converted to frames at the engine rate when the session is built):
//   { "tracks": [ { "gain": 1.0, "pan": 0.0, "mute": false, "solo": false, "rig": { ... } | null,
//                   "clips": [ { "file": "C:/.../take.wav", "start": 2.0, "offset": 0.0, "length": 4.5,
//                                "gain": 1.0, "fadeIn": 0.0, "fadeOut": 0.0 } ] } ] }
#pragma once

#include <atomic>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "../core/Realtime.h"
#include "../dsp/Rig.h"
#include "../io/AudioFile.h"
#include "json.hpp"

namespace bybobylab {

/// Decoded audio shared between session snapshots, so that editing a clip never re-reads its file.
class AudioCache {
public:
    std::shared_ptr<AudioBuffer> get(const std::string& path, double sampleRate, std::string& error);
    void clear();

private:
    struct Entry {
        std::weak_ptr<AudioBuffer> buffer;
        int64_t stamp = 0;
        double sampleRate = 0.0;
    };
    std::mutex mx_;
    std::map<std::string, Entry> entries_;
};

class SessionData final : public Retirable {
public:
    static constexpr int kMaxTracks = 64;

    struct Clip {
        std::shared_ptr<AudioBuffer> audio;
        int64_t start = 0, offset = 0, length = 0;  // frames
        int64_t fadeIn = 0, fadeOut = 0;
        float gain = 1.0f;
    };
    struct Track {
        std::vector<Clip> clips;
        std::unique_ptr<Rig> rig;
        std::atomic<float> gain{1.0f}, pan{0.0f};
        std::atomic<bool> mute{false}, solo{false};
        std::atomic<float> peak{0.0f};
        float gl = 0.0f, gr = 0.0f;  // smoothed channel gains (audio thread)
        bool started = false;
    };

    /// Builds a session, loading and resampling every referenced file. Blocking: call from a worker thread.
    static std::unique_ptr<SessionData> build(const nlohmann::json& desc, const ProcessContext& ctx, Retirer* retirer,
                                              AudioCache& cache, std::string& error);

    /// Mixes n frames starting at `position` into outL / outR (adds). n <= ProcessContext::maxBlock.
    void render(int64_t position, float* outL, float* outR, int n);

    int trackCount() const { return int(tracks_.size()); }
    Track& track(int i) { return *tracks_[size_t(i)]; }
    int64_t lengthFrames() const { return length_; }
    /// Copies live mixer state from the session this one replaces, so edits do not reset meters or ramps.
    void adoptMixState(SessionData& previous);

private:
    SessionData() = default;
    std::vector<std::unique_ptr<Track>> tracks_;
    std::vector<float> tl_, tr_;
    int64_t length_ = 0;
    int64_t declick_ = 128;
};

}  // namespace bybobylab
