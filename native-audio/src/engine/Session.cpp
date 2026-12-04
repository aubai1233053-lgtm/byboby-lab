#include "Session.h"

#include <windows.h>

#include <cmath>

#include "../core/Dsp.h"

namespace bybobylab {

using nlohmann::json;

// ------------------------------------------------------------------------------------------------
std::shared_ptr<AudioBuffer> AudioCache::get(const std::string& path, double sampleRate, std::string& error) {
    int64_t stamp = 0;
    WIN32_FILE_ATTRIBUTE_DATA data;
    if (GetFileAttributesExW(widen(path).c_str(), GetFileExInfoStandard, &data)) {
        stamp = (int64_t(data.ftLastWriteTime.dwHighDateTime) << 32) ^ int64_t(data.ftLastWriteTime.dwLowDateTime) ^
                (int64_t(data.nFileSizeLow) << 20);
    }
    {
        std::lock_guard<std::mutex> lk(mx_);
        auto it = entries_.find(path);
        if (it != entries_.end() && it->second.stamp == stamp && it->second.sampleRate == sampleRate) {
            if (auto alive = it->second.buffer.lock()) return alive;
        }
    }
    std::shared_ptr<AudioBuffer> loaded = loadAudioFile(path, sampleRate, error);
    if (!loaded) return nullptr;
    std::lock_guard<std::mutex> lk(mx_);
    Entry e;
    e.buffer = loaded;
    e.stamp = stamp;
    e.sampleRate = sampleRate;
    entries_[path] = e;
    for (auto it = entries_.begin(); it != entries_.end();) {  // forget files nobody references any more
        if (it->second.buffer.expired()) it = entries_.erase(it);
        else ++it;
    }
    return loaded;
}

void AudioCache::clear() {
    std::lock_guard<std::mutex> lk(mx_);
    entries_.clear();
}

// ------------------------------------------------------------------------------------------------
std::unique_ptr<SessionData> SessionData::build(const json& desc, const ProcessContext& ctx, Retirer* retirer, AudioCache& cache,
                                                std::string& error) {
    std::unique_ptr<SessionData> s(new SessionData());
    s->tl_.assign(size_t(ctx.maxBlock), 0.0f);
    s->tr_.assign(size_t(ctx.maxBlock), 0.0f);
    s->declick_ = std::max<int64_t>(16, int64_t(0.003 * ctx.sampleRate));
    const double sr = ctx.sampleRate;
    auto tracks = desc.find("tracks");
    if (tracks == desc.end() || !tracks->is_array()) return s;

    std::string warnings;
    for (const json& tj : *tracks) {
        if (int(s->tracks_.size()) >= kMaxTracks) break;
        std::unique_ptr<Track> t(new Track());
        t->gain.store(clampv(tj.value("gain", 1.0f), 0.0f, 4.0f));
        t->pan.store(clampv(tj.value("pan", 0.0f), -1.0f, 1.0f));
        t->mute.store(tj.value("mute", false));
        t->solo.store(tj.value("solo", false));

        auto rig = tj.find("rig");
        if (rig != tj.end() && rig->is_object()) {
            std::string rigError;
            t->rig = Rig::build(*rig, ctx, retirer, rigError);
            if (!rigError.empty()) warnings += (warnings.empty() ? "" : "; ") + rigError;
        }

        auto clips = tj.find("clips");
        if (clips != tj.end() && clips->is_array()) {
            for (const json& cj : *clips) {
                const std::string file = cj.value("file", std::string());
                if (file.empty()) continue;
                std::string loadError;
                Clip c;
                c.audio = cache.get(file, sr, loadError);
                if (!c.audio) {
                    warnings += (warnings.empty() ? "" : "; ") + (loadError.empty() ? "Cannot load " + file : loadError);
                    continue;
                }
                c.start = std::max<int64_t>(0, int64_t(std::llround(cj.value("start", 0.0) * sr)));
                c.offset = clampv<int64_t>(int64_t(std::llround(cj.value("offset", 0.0) * sr)), 0, c.audio->frames);
                const double lengthSec = cj.value("length", 0.0);
                const int64_t available = c.audio->frames - c.offset;
                c.length = lengthSec > 0.0 ? std::min<int64_t>(int64_t(std::llround(lengthSec * sr)), available) : available;
                if (c.length <= 0) continue;
                c.gain = clampv(cj.value("gain", 1.0f), 0.0f, 8.0f);
                c.fadeIn = std::max<int64_t>(0, int64_t(cj.value("fadeIn", 0.0) * sr));
                c.fadeOut = std::max<int64_t>(0, int64_t(cj.value("fadeOut", 0.0) * sr));
                s->length_ = std::max(s->length_, c.start + c.length);
                t->clips.push_back(std::move(c));
            }
        }
        s->tracks_.push_back(std::move(t));
    }
    error = warnings;  // non-fatal: missing files are skipped and reported
    return s;
}

void SessionData::adoptMixState(SessionData& previous) {
    const int n = std::min(trackCount(), previous.trackCount());
    for (int i = 0; i < n; ++i) {
        Track& a = track(i);
        Track& b = previous.track(i);
        a.gl = b.gl;
        a.gr = b.gr;
        a.started = b.started;
    }
}

void SessionData::render(int64_t position, float* outL, float* outR, int n) {
    bool anySolo = false;
    for (auto& t : tracks_) anySolo = anySolo || t->solo.load(std::memory_order_relaxed);

    for (auto& tp : tracks_) {
        Track& t = *tp;
        const bool audible = !t.mute.load(std::memory_order_relaxed) && (!anySolo || t.solo.load(std::memory_order_relaxed));
        const float gain = audible ? t.gain.load(std::memory_order_relaxed) : 0.0f;
        // constant-power pan, compensated so that the centre position is unity gain
        const float angle = (t.pan.load(std::memory_order_relaxed) + 1.0f) * 0.25f * kPiF;
        const float targetL = gain * std::cos(angle) * 1.41421356f, targetR = gain * std::sin(angle) * 1.41421356f;
        if (!t.started) {
            t.gl = targetL;
            t.gr = targetR;
            t.started = true;
        }
        if (targetL == 0.0f && targetR == 0.0f && t.gl < 1.0e-4f && t.gr < 1.0e-4f) continue;  // silent: skip all work

        std::memset(tl_.data(), 0, size_t(n) * sizeof(float));
        std::memset(tr_.data(), 0, size_t(n) * sizeof(float));
        bool any = false;
        for (const Clip& c : t.clips) {
            const int64_t from = std::max(position, c.start), to = std::min(position + n, c.start + c.length);
            if (from >= to) continue;
            any = true;
            const AudioBuffer& a = *c.audio;
            const float* srcL = a.data[0].data();
            const float* srcR = a.channels > 1 ? a.data[1].data() : srcL;
            const int64_t fi = std::max(c.fadeIn, declick_), fo = std::max(c.fadeOut, declick_);
            for (int64_t p = from; p < to; ++p) {
                const int64_t rel = p - c.start;       // position inside the clip
                const int64_t idx = c.offset + rel;    // position inside the file
                float g = c.gain;
                if (rel < fi) g *= float(rel) / float(fi);
                if (c.length - rel <= fo) g *= float(c.length - rel) / float(fo);
                const size_t o = size_t(p - position);
                tl_[o] += srcL[idx] * g;
                tr_[o] += srcR[idx] * g;
            }
        }
        if (!any && !t.rig) continue;
        if (t.rig) t.rig->process(tl_.data(), tr_.data(), n);

        float peak = 0.0f;
        for (int i = 0; i < n; ++i) {
            t.gl += 0.004f * (targetL - t.gl);
            t.gr += 0.004f * (targetR - t.gr);
            const float l = tl_[size_t(i)] * t.gl, r = tr_[size_t(i)] * t.gr;
            outL[i] += l;
            outR[i] += r;
            peak = std::max(peak, std::max(std::fabs(l), std::fabs(r)));
        }
        if (peak > t.peak.load(std::memory_order_relaxed)) t.peak.store(peak, std::memory_order_relaxed);
    }
}

}  // namespace bybobylab
