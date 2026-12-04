// Byboby-lab - offline operations of the engine: mixdown, re-amping, MP3 export, waveform peaks, probing.
// None of these touch the live audio state; they build their own rigs / sessions and can run while
// the device is streaming.
#include "Engine.h"

#include <windows.h>

namespace bybobylab {

using nlohmann::json;

namespace {
std::string failJson(const std::string& message) { return json({{"ok", false}, {"error", message}}).dump(); }
}  // namespace

std::string Engine::renderSession(const std::string& sessionJson, const std::string& outPath, int sampleRate, int bitDepth,
                                  double startSeconds, double endSeconds) {
    const json j = json::parse(sessionJson, nullptr, false);
    if (!j.is_object()) return failJson("The session description is not valid JSON");
    std::lock_guard<std::mutex> lk(offlineMutex_);
    offlineProgress_.store(0.0f);
    offlineCancel_.store(false);

    std::atomic<float> bpm{bpm_.load()};
    ProcessContext ctx;
    ctx.sampleRate = sampleRate > 0 ? double(sampleRate) : sr_;
    ctx.maxBlock = 1024;
    ctx.bpm = &bpm;
    ImmediateRetirer retirer;
    std::string warnings;
    std::unique_ptr<SessionData> session = SessionData::build(j, ctx, &retirer, cache_, warnings);
    if (!session) return failJson(warnings.empty() ? "The session could not be built" : warnings);

    bool hasRig = false;
    for (int t = 0; t < session->trackCount(); ++t) hasRig = hasRig || session->track(t).rig != nullptr;
    const int64_t start = std::max<int64_t>(0, int64_t(startSeconds * ctx.sampleRate));
    int64_t end = endSeconds > startSeconds ? int64_t(endSeconds * ctx.sampleRate)
                                            : session->lengthFrames() + (hasRig ? int64_t(ctx.sampleRate * 3.0) : 0);
    if (end <= start) return failJson("There is nothing to export in the selected range");

    WavWriter writer;
    std::string error;
    if (!writer.open(outPath, int(ctx.sampleRate + 0.5), 2, bitDepth, error)) return failJson(error);

    SafetyLimiter limiter;
    limiter.prepare(ctx.sampleRate);
    std::vector<float> l(1024), r(1024), inter(2048);
    float peak = 0.0f;
    const ScopedNoDenormals noDenormals;
    for (int64_t pos = start; pos < end;) {
        if (offlineCancel_.load()) {
            writer.close();
            DeleteFileW(widen(outPath).c_str());
            return failJson("Cancelled");
        }
        const int n = int(std::min<int64_t>(1024, end - pos));
        std::fill(l.begin(), l.end(), 0.0f);
        std::fill(r.begin(), r.end(), 0.0f);
        session->render(pos, l.data(), r.data(), n);
        for (int i = 0; i < n; ++i) {
            limiter.process(l[size_t(i)], r[size_t(i)]);
            inter[size_t(i) * 2] = l[size_t(i)];
            inter[size_t(i) * 2 + 1] = r[size_t(i)];
            peak = std::max(peak, std::max(std::fabs(l[size_t(i)]), std::fabs(r[size_t(i)])));
        }
        if (!writer.write(inter.data(), n)) {
            writer.close();
            return failJson("Writing the export failed (disk full?)");
        }
        pos += n;
        offlineProgress_.store(float(double(pos - start) / double(end - start)));
    }
    writer.close();
    offlineProgress_.store(1.0f);
    return json({{"ok", true},
                 {"path", outPath},
                 {"seconds", double(end - start) / ctx.sampleRate},
                 {"sampleRate", ctx.sampleRate},
                 {"peakDb", linToDb(peak)},
                 {"limiterDb", linToDb(limiter.minGain)},
                 {"warnings", warnings}})
        .dump();
}

std::string Engine::reamp(const std::string& inputPath, const std::string& rigJson, const std::string& outPath, int bitDepth) {
    const json j = json::parse(rigJson, nullptr, false);
    if (!j.is_object()) return failJson("The rig description is not valid JSON");
    std::lock_guard<std::mutex> lk(offlineMutex_);
    offlineProgress_.store(0.0f);
    offlineCancel_.store(false);

    std::string error;
    std::shared_ptr<AudioBuffer> input = loadAudioFile(inputPath, 0.0, error);
    if (!input || input->frames == 0) return failJson(error.empty() ? "The DI recording is empty" : error);

    std::atomic<float> bpm{bpm_.load()};
    ProcessContext ctx;
    ctx.sampleRate = input->sampleRate;
    ctx.maxBlock = 1024;
    ctx.bpm = &bpm;
    ImmediateRetirer retirer;
    std::string warning;
    std::unique_ptr<Rig> rig = Rig::build(j, ctx, &retirer, warning);
    if (!rig) return failJson(warning.empty() ? "The rig could not be built" : warning);

    WavWriter writer;
    if (!writer.open(outPath, int(ctx.sampleRate + 0.5), 2, bitDepth, error)) return failJson(error);
    const int64_t tail = int64_t(ctx.sampleRate * 2.5);  // let delays and reverbs ring out
    const int64_t total = input->frames + tail;
    std::vector<float> l(1024), r(1024), inter(2048);
    const float* srcL = input->data[0].data();
    const float* srcR = input->channels > 1 ? input->data[1].data() : srcL;
    const ScopedNoDenormals noDenormals;
    for (int64_t pos = 0; pos < total;) {
        if (offlineCancel_.load()) {
            writer.close();
            DeleteFileW(widen(outPath).c_str());
            return failJson("Cancelled");
        }
        const int n = int(std::min<int64_t>(1024, total - pos));
        for (int i = 0; i < n; ++i) {
            const int64_t at = pos + i;
            // the DI is a mono instrument signal: both rig inputs receive the same sample
            const float x = at < input->frames ? 0.5f * (srcL[at] + srcR[at]) : 0.0f;
            l[size_t(i)] = r[size_t(i)] = x;
        }
        rig->process(l.data(), r.data(), n);
        for (int i = 0; i < n; ++i) {
            inter[size_t(i) * 2] = clampv(l[size_t(i)], -1.0f, 1.0f);
            inter[size_t(i) * 2 + 1] = clampv(r[size_t(i)], -1.0f, 1.0f);
        }
        writer.write(inter.data(), n);
        pos += n;
        offlineProgress_.store(float(double(pos) / double(total)));
    }
    writer.close();
    offlineProgress_.store(1.0f);
    return json({{"ok", true}, {"path", outPath}, {"seconds", double(total) / ctx.sampleRate}, {"sampleRate", ctx.sampleRate},
                 {"warnings", warning}})
        .dump();
}

std::string Engine::exportMp3(const std::string& inputPath, const std::string& mp3Path, int kbps) {
    std::lock_guard<std::mutex> lk(offlineMutex_);
    offlineProgress_.store(0.0f);
    offlineCancel_.store(false);
    std::string error;
    if (!encodeMp3(inputPath, mp3Path, kbps, &offlineProgress_, &offlineCancel_, error)) return failJson(error);
    return json({{"ok", true}, {"path", mp3Path}}).dump();
}

std::vector<float> Engine::computePeaks(const std::string& path, int buckets, std::string& error) {
    std::vector<float> peaks;
    buckets = clampv(buckets, 1, 1 << 16);
    std::unique_ptr<AudioSource> src = openAudioSource(path, 0, 0.0, error);
    if (!src) return peaks;
    const int ch = src->channels();
    int64_t total = src->lengthFrames();
    std::vector<float> all;
    const int chunk = 8192;
    std::vector<float> buf(size_t(chunk) * size_t(ch));
    if (total <= 0) {  // length unknown: decode once to find out
        for (;;) {
            const int64_t got = src->read(buf.data(), chunk);
            if (got <= 0) break;
            all.insert(all.end(), buf.begin(), buf.begin() + got * ch);
        }
        total = int64_t(all.size() / size_t(ch));
        if (total <= 0) {
            error = "The file contains no audio";
            return peaks;
        }
    }
    peaks.assign(size_t(buckets) * 2, 0.0f);
    std::vector<bool> touched(static_cast<size_t>(buckets), false);
    auto feed = [&](const float* frames, int64_t first, int64_t count) {
        for (int64_t i = 0; i < count; ++i) {
            const size_t b = size_t(std::min<int64_t>(buckets - 1, (first + i) * buckets / total));
            float lo = frames[i * ch], hi = lo;
            for (int c = 1; c < ch; ++c) {
                lo = std::min(lo, frames[i * ch + c]);
                hi = std::max(hi, frames[i * ch + c]);
            }
            if (!touched[b]) {
                peaks[b * 2] = lo;
                peaks[b * 2 + 1] = hi;
                touched[b] = true;
            } else {
                peaks[b * 2] = std::min(peaks[b * 2], lo);
                peaks[b * 2 + 1] = std::max(peaks[b * 2 + 1], hi);
            }
        }
    };
    if (!all.empty()) {
        feed(all.data(), 0, total);
    } else {
        int64_t pos = 0;
        for (;;) {
            const int64_t got = src->read(buf.data(), chunk);
            if (got <= 0) break;
            feed(buf.data(), pos, std::min(got, total - pos));
            pos += got;
            if (pos >= total) break;
        }
    }
    return peaks;
}

std::string Engine::probeJson(const std::string& path) {
    AudioFileInfo info;
    std::string error;
    if (!probeAudioFile(path, info, error)) return failJson(error);
    return json({{"ok", true}, {"sampleRate", info.sampleRate}, {"channels", info.channels}, {"frames", info.frames},
                 {"seconds", info.seconds}})
        .dump();
}

}  // namespace bybobylab
