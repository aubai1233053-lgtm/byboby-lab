#include "MusicPlayer.h"

#include <chrono>

namespace bybobylab {

const float MusicPlayer::kEqFrequencies[MusicPlayer::kEqBands] = {31.25f, 62.5f, 125.0f, 250.0f, 500.0f,
                                                                  1000.0f, 2000.0f, 4000.0f, 8000.0f, 16000.0f};

MusicPlayer::MusicPlayer() : markers_(1024) {
    for (auto& g : eqGains_) g.store(0.0f);
    for (float& g : eqApplied_) g = 1.0e9f;
    recent_.assign(kSpectrumSize, 0.0f);
    ring_.resize(1 << 17);
    chunk_.assign(size_t(2048) * 2, 0.0f);
    scratch_.assign(size_t(8192) * 2, 0.0f);
    thread_ = std::thread([this] { decoderLoop(); });
}

MusicPlayer::~MusicPlayer() {
    {
        std::lock_guard<std::mutex> lk(mx_);
        quit_ = true;
    }
    cv_.notify_all();
    if (thread_.joinable()) thread_.join();
}

void MusicPlayer::prepare(double sampleRate) {
    std::lock_guard<std::recursive_mutex> control(ctl_);
    if (prepared_ && sampleRate == sr_) return;
    // The engine only calls this while no audio callback is running.
    const std::string path = path_;
    const double position = positionSeconds();
    const int previousState = state_.load();
    close();

    sr_ = sampleRate;
    size_t ringSize = 1 << 16;
    while (ringSize < size_t(sr_ * 2.0 * 0.75)) ringSize <<= 1;
    ring_.resize(ringSize);
    chunk_.assign(size_t(2048) * 2, 0.0f);
    scratch_.assign(size_t(8192) * 2, 0.0f);
    stretcher_.prepare(sr_);
    Marker m;
    while (markers_.pop(m)) {}
    discardUntil_.store(0);
    lastSeq_ = discardSeq_.load();
    gain_ = 0.0f;
    for (float& g : eqApplied_) g = 1.0e9f;
    for (auto& band : eq_) {
        band[0].reset();
        band[1].reset();
    }
    prepared_ = true;

    if (!path.empty()) {
        std::string error;
        if (open(path, previousState == Playing, position, error, nullptr) && previousState == Stopped) state_.store(Stopped);
    }
}

bool MusicPlayer::open(const std::string& path, bool autoPlay, double startSeconds, std::string& error, AudioFileInfo* info) {
    // Opening a file can take a moment (MP3 length scan): do it before taking the control lock so that
    // play / pause / seek from the user interface never wait for it.
    double rate;
    {
        std::lock_guard<std::recursive_mutex> control(ctl_);
        rate = sr_;
    }
    std::unique_ptr<AudioSource> src = openAudioSource(path, 2, rate, error);
    if (!src) return false;
    std::lock_guard<std::recursive_mutex> control(ctl_);
    if (rate != sr_) {  // the device was reconfigured meanwhile
        src = openAudioSource(path, 2, sr_, error);
        if (!src) return false;
    }
    const int64_t length = src->lengthFrames();
    if (info) {
        info->sampleRate = src->sampleRate();
        info->channels = src->channels();
        info->frames = length;
        info->seconds = double(length) / sr_;
    }
    const int64_t start = clampv<int64_t>(int64_t(startSeconds * sr_), 0, std::max<int64_t>(0, length - 1));
    {
        std::lock_guard<std::mutex> lk(mx_);
        pendingSource_ = std::move(src);
        pendingStart_ = start;
        hasPendingSource_ = true;
        pendingNext_.reset();
        hasPendingNext_ = false;
        path_ = path;
    }
    posFrames_.store(start);
    durationFrames_.store(length);
    playing_.store(autoPlay);
    state_.store(autoPlay ? Playing : Paused);
    cv_.notify_all();
    return true;
}

void MusicPlayer::queueNext(const std::string& path) {
    double rate;
    {
        std::lock_guard<std::recursive_mutex> control(ctl_);
        rate = sr_;
    }
    std::unique_ptr<AudioSource> src;
    if (!path.empty()) {
        std::string error;
        src = openAudioSource(path, 2, rate, error);
    }
    std::lock_guard<std::recursive_mutex> control(ctl_);
    if (rate != sr_) src.reset();  // prepared for another sample rate: playback simply ends at the track boundary instead
    {
        std::lock_guard<std::mutex> lk(mx_);
        pendingNext_ = std::move(src);
        hasPendingNext_ = true;
    }
    cv_.notify_all();
}

void MusicPlayer::play() {
    std::lock_guard<std::recursive_mutex> control(ctl_);
    if (path_.empty()) return;
    if (state_.load() == Ended) seek(0.0);
    playing_.store(true);
    state_.store(Playing);
}

void MusicPlayer::pause() {
    std::lock_guard<std::recursive_mutex> control(ctl_);
    if (state_.load() == Playing) {
        playing_.store(false);
        state_.store(Paused);
    }
}

void MusicPlayer::stop() {
    std::lock_guard<std::recursive_mutex> control(ctl_);
    playing_.store(false);
    if (!path_.empty()) seek(0.0);
    state_.store(Stopped);
}

void MusicPlayer::close() {
    std::lock_guard<std::recursive_mutex> control(ctl_);
    playing_.store(false);
    {
        std::unique_lock<std::mutex> lk(mx_);
        closeRequested_ = true;
        cv_.notify_all();
        cv_.wait(lk, [this] { return !closeRequested_ || quit_; });
        path_.clear();
    }
    state_.store(Stopped);
    posFrames_.store(0);
    durationFrames_.store(0);
}

void MusicPlayer::seek(double seconds) {
    std::lock_guard<std::recursive_mutex> control(ctl_);
    const int64_t target = std::max<int64_t>(0, int64_t(seconds * sr_));
    {
        std::lock_guard<std::mutex> lk(mx_);
        seekRequest_ = target;
    }
    posFrames_.store(target);
    if (state_.load() == Ended) state_.store(Paused);
    cv_.notify_all();
}

void MusicPlayer::setLoop(bool on, double startSeconds, double endSeconds) {
    loopStart_.store(std::max<int64_t>(0, int64_t(startSeconds * sr_)));
    loopEnd_.store(std::max<int64_t>(0, int64_t(endSeconds * sr_)));
    loopOn_.store(on && endSeconds > startSeconds + 0.05);
}

void MusicPlayer::setSpeed(float rate, bool preservePitch) {
    speed_.store(clampv(rate, 0.25f, 2.0f));
    preservePitch_.store(preservePitch);
}

void MusicPlayer::setEq(bool enabled, float preampDb, const float* gainsDb) {
    eqEnabled_.store(enabled);
    eqPreamp_.store(clampv(preampDb, -24.0f, 12.0f));
    if (gainsDb)
        for (int b = 0; b < kEqBands; ++b) eqGains_[b].store(clampv(gainsDb[b], -12.0f, 12.0f));
}

double MusicPlayer::positionSeconds() const { return double(posFrames_.load()) / sr_; }
double MusicPlayer::durationSeconds() const { return double(durationFrames_.load()) / sr_; }

void MusicPlayer::copyRecent(float* dst, int n) const {
    n = std::min(n, kSpectrumSize);
    const uint32_t w = recentPos_.load(std::memory_order_relaxed);
    for (int i = 0; i < n; ++i) dst[i] = recent_[(w - uint32_t(n) + uint32_t(i)) & (kSpectrumSize - 1)];
}

// ------------------------------------------------------------------------------------------------
// decoder thread
void MusicPlayer::decoderLoop() {
    std::unique_lock<std::mutex> lk(mx_);
    auto publishSeek = [this](int64_t position, int64_t duration, bool newTrack) {
        ++seekSeq_;
        const Marker m{ring_.writePos(), SeekMark, position, duration, seekSeq_, newTrack};
        markers_.push(m);
        if (newTrack) {
            durationFrames_.store(duration);
            serial_.fetch_add(1);
        }
        discardUntil_.store(m.at, std::memory_order_release);
        discardSeq_.store(seekSeq_, std::memory_order_release);
    };
    while (!quit_) {
        if (closeRequested_) {
            cur_.reset();
            next_.reset();
            pendingSource_.reset();
            pendingNext_.reset();
            hasPendingSource_ = hasPendingNext_ = false;
            nextQueued_.store(false);
            seekRequest_ = -1;
            eof_ = true;
            publishSeek(0, 0, false);
            closeRequested_ = false;
            cv_.notify_all();
        }
        if (hasPendingSource_) {
            cur_ = std::move(pendingSource_);
            hasPendingSource_ = false;
            next_.reset();
            nextQueued_.store(false);
            decodePos_ = pendingStart_;
            if (decodePos_ > 0) cur_->seek(decodePos_);
            eof_ = false;
            seekRequest_ = -1;
            publishSeek(decodePos_, cur_->lengthFrames(), true);
        }
        if (hasPendingNext_) {
            next_ = std::move(pendingNext_);
            hasPendingNext_ = false;
            nextQueued_.store(next_ != nullptr);
        }
        if (seekRequest_ >= 0 && cur_) {
            const int64_t length = cur_->lengthFrames();
            const int64_t target = length > 0 ? std::min(seekRequest_, length) : seekRequest_;
            seekRequest_ = -1;
            cur_->seek(target);
            decodePos_ = target;
            eof_ = false;
            publishSeek(target, length, false);
        }
        const size_t targetFill = size_t(sr_ * 0.25) * 2;
        if (cur_ && !eof_ && ring_.available() < targetFill && ring_.space() >= chunk_.size()) {
            lk.unlock();
            decodeChunk();
            lk.lock();
            continue;
        }
        cv_.wait_for(lk, std::chrono::milliseconds(8));
    }
}

void MusicPlayer::decodeChunk() {
    const bool loop = loopOn_.load();
    const int64_t loopStart = loopStart_.load(), loopEnd = loopEnd_.load();
    const bool loopActive = loop && loopEnd > loopStart && decodePos_ < loopEnd;
    int64_t want = int64_t(chunk_.size() / 2);
    if (loopActive) want = std::min(want, loopEnd - decodePos_);
    const int64_t got = want > 0 ? cur_->read(chunk_.data(), want) : 0;
    if (got > 0) {
        ring_.write(chunk_.data(), size_t(got) * 2);
        decodePos_ += got;
    }
    if (loopActive && (decodePos_ >= loopEnd || got < want)) {
        cur_->seek(loopStart);
        decodePos_ = loopStart;
        markers_.push(Marker{ring_.writePos(), Jump, loopStart, 0, seekSeq_, false});
        return;
    }
    if (got < want) {
        if (next_) {  // gapless: the following track continues in the very next frame
            cur_ = std::move(next_);
            nextQueued_.store(false);
            decodePos_ = 0;
            markers_.push(Marker{ring_.writePos(), NextTrack, 0, cur_->lengthFrames(), seekSeq_, true});
        } else {
            markers_.push(Marker{ring_.writePos(), End, decodePos_, 0, seekSeq_, false});
            eof_ = true;
        }
    }
}

// ------------------------------------------------------------------------------------------------
// audio thread
void MusicPlayer::applyMarker(const Marker& m) {
    switch (m.type) {
        case Jump:
        case SeekMark:
            posFrames_.store(m.position, std::memory_order_relaxed);
            break;
        case NextTrack:
            posFrames_.store(0, std::memory_order_relaxed);
            durationFrames_.store(m.duration, std::memory_order_relaxed);
            serial_.fetch_add(1, std::memory_order_relaxed);
            break;
        case End:
            ended_ = true;
            playing_.store(false, std::memory_order_relaxed);
            state_.store(Ended, std::memory_order_relaxed);
            break;
    }
}

size_t MusicPlayer::pull(float* dst, size_t frames) {
    size_t done = 0;
    while (done < frames && !ended_) {
        const uint64_t readFrame = ring_.readPos();
        size_t limit = frames - done;
        Marker m;
        if (markers_.peek(m)) {
            if (m.at <= readFrame) {
                markers_.pop(m);
                applyMarker(m);
                continue;
            }
            limit = std::min<size_t>(limit, size_t((m.at - readFrame) / 2));
            if (limit == 0) limit = 1;
        }
        const size_t got = ring_.read(dst + done * 2, limit * 2) / 2;
        posFrames_.fetch_add(int64_t(got), std::memory_order_relaxed);
        done += got;
        if (got > 0) flowing_ = true;
        if (got < limit) {
            // nothing decoded yet: either the very end of the stream or a genuine underrun
            Marker next;
            if (markers_.peek(next) && next.at <= ring_.readPos()) continue;
            // waiting for the first audio after an open or a seek is not an underrun; running dry mid-stream is
            if (flowing_) underruns_.fetch_add(1, std::memory_order_relaxed);
            flowing_ = false;
            break;
        }
    }
    return done;
}

void MusicPlayer::updateEq() {
    for (int b = 0; b < kEqBands; ++b) {
        const float g = eqGains_[b].load(std::memory_order_relaxed);
        if (g == eqApplied_[b]) continue;
        const float hz = std::min(kEqFrequencies[b], float(sr_ * 0.45));
        eq_[b][0].setPeak(hz, 1.41, g, sr_);
        eq_[b][1].b0 = eq_[b][0].b0;
        eq_[b][1].b1 = eq_[b][0].b1;
        eq_[b][1].b2 = eq_[b][0].b2;
        eq_[b][1].a1 = eq_[b][0].a1;
        eq_[b][1].a2 = eq_[b][0].a2;
        eqApplied_[b] = g;
    }
}

void MusicPlayer::process(float* outL, float* outR, int n) {
    std::memset(outL, 0, size_t(n) * sizeof(float));
    std::memset(outR, 0, size_t(n) * sizeof(float));
    if (!prepared_) return;

    const uint32_t seq = discardSeq_.load(std::memory_order_acquire);
    if (seq != lastSeq_) {
        // a seek or a new file: drop everything decoded before it and continue from the new position
        ring_.skipTo(discardUntil_.load(std::memory_order_acquire));
        Marker m;
        while (markers_.peek(m) && (int32_t(m.seq - seq) < 0 || (m.seq == seq && m.type == SeekMark))) {
            markers_.pop(m);
            if (m.seq == seq && m.type == SeekMark) posFrames_.store(m.position, std::memory_order_relaxed);
        }
        lastSeq_ = seq;
        stretcher_.reset();
        gain_ = 0.0f;
        ended_ = false;
        flowing_ = false;
    }

    const bool playing = playing_.load(std::memory_order_relaxed);
    if (!playing && gain_ < 1.0e-4f) {
        gain_ = 0.0f;
        return;
    }

    const float rate = speed_.load(std::memory_order_relaxed);
    const int mode = std::fabs(rate - 1.0f) < 1.0e-4f ? 0 : (preservePitch_.load(std::memory_order_relaxed) ? 1 : 2);
    if (mode != mode_) {
        stretcher_.reset();
        mode_ = mode;
    }
    if (mode == 0) {
        const size_t got = pull(scratch_.data(), size_t(n));
        for (size_t i = 0; i < got; ++i) {
            outL[i] = scratch_[i * 2];
            outR[i] = scratch_[i * 2 + 1];
        }
    } else if (mode == 1) {
        stretcher_.processStretch(outL, outR, n, rate, &MusicPlayer::pullThunk, this);
    } else {
        stretcher_.processVarispeed(outL, outR, n, rate, &MusicPlayer::pullThunk, this);
    }

    // 10-band graphic EQ with a click-free enable crossfade
    const float eqTarget = eqEnabled_.load(std::memory_order_relaxed) ? 1.0f : 0.0f;
    if (eqTarget > 0.0f || eqMix_ > 0.0f) {
        updateEq();
        const float preTarget = dbToLin(eqPreamp_.load(std::memory_order_relaxed));
        const float step = float(1.0 / (0.02 * sr_));
        for (int i = 0; i < n; ++i) {
            preamp_ += 0.002f * (preTarget - preamp_);
            float l = outL[i] * preamp_, r = outR[i] * preamp_;
            for (int b = 0; b < kEqBands; ++b) {
                l = eq_[b][0].process(l);
                r = eq_[b][1].process(r);
            }
            eqMix_ = eqTarget > eqMix_ ? std::min(eqTarget, eqMix_ + step) : std::max(eqTarget, eqMix_ - step);
            outL[i] += eqMix_ * (l - outL[i]);
            outR[i] += eqMix_ * (r - outR[i]);
        }
    }

    // spectrum tap (before volume so the display does not shrink with the fader)
    uint32_t w = recentPos_.load(std::memory_order_relaxed);
    for (int i = 0; i < n; ++i) recent_[(w++) & (kSpectrumSize - 1)] = 0.5f * (outL[i] + outR[i]);
    recentPos_.store(w, std::memory_order_relaxed);

    const float volTarget = volume_.load(std::memory_order_relaxed);
    const float gainTarget = playing ? 1.0f : 0.0f;
    const float gainStep = float(1.0 / (0.006 * sr_));
    float pl = 0.0f, pr = 0.0f;
    for (int i = 0; i < n; ++i) {
        vol_ += 0.002f * (volTarget - vol_);
        gain_ = gainTarget > gain_ ? std::min(gainTarget, gain_ + gainStep) : std::max(gainTarget, gain_ - gainStep);
        outL[i] *= vol_ * gain_;
        outR[i] *= vol_ * gain_;
        pl = std::max(pl, std::fabs(outL[i]));
        pr = std::max(pr, std::fabs(outR[i]));
    }
    if (pl > peakL.load(std::memory_order_relaxed)) peakL.store(pl, std::memory_order_relaxed);
    if (pr > peakR.load(std::memory_order_relaxed)) peakR.store(pr, std::memory_order_relaxed);
}

}  // namespace bybobylab
