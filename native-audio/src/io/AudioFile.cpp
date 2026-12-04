#include <atomic>

#include "AudioFile.h"

#include <windows.h>

#include <mfapi.h>
#include <mferror.h>
#include <mfidl.h>
#include <mfreadwrite.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <mutex>

#include "miniaudio.h"

namespace bybobylab {

std::wstring widen(const std::string& utf8) {
    if (utf8.empty()) return std::wstring();
    const int n = MultiByteToWideChar(CP_UTF8, 0, utf8.data(), int(utf8.size()), nullptr, 0);
    std::wstring w(size_t(n), L'\0');
    MultiByteToWideChar(CP_UTF8, 0, utf8.data(), int(utf8.size()), &w[0], n);
    return w;
}

std::string narrow(const std::wstring& wide) {
    if (wide.empty()) return std::string();
    const int n = WideCharToMultiByte(CP_UTF8, 0, wide.data(), int(wide.size()), nullptr, 0, nullptr, nullptr);
    std::string s(size_t(n), '\0');
    WideCharToMultiByte(CP_UTF8, 0, wide.data(), int(wide.size()), &s[0], n, nullptr, nullptr);
    return s;
}

std::string systemTextToUtf8(const char* text) {
    if (!text || !*text) return std::string();
    const int len = int(std::strlen(text));
    if (MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, text, len, nullptr, 0) > 0) return std::string(text, size_t(len));
    const int n = MultiByteToWideChar(CP_ACP, 0, text, len, nullptr, 0);
    if (n <= 0) return std::string();
    std::wstring w(size_t(n), L'\0');
    MultiByteToWideChar(CP_ACP, 0, text, len, &w[0], n);
    return narrow(w);
}

namespace {

std::string lowerExtension(const std::string& path) {
    const size_t dot = path.find_last_of('.');
    if (dot == std::string::npos) return "";
    std::string e = path.substr(dot + 1);
    for (char& c : e) c = char(std::tolower(static_cast<unsigned char>(c)));
    return e;
}

// ---------------------------------------------------------------------------------------------
// miniaudio decoder (WAV, AIFF, FLAC, MP3, Vorbis) with built-in channel / sample-rate conversion
class MaSource final : public AudioSource {
public:
    static std::unique_ptr<MaSource> open(const std::wstring& path, int channels, double sampleRate) {
        std::unique_ptr<MaSource> s(new MaSource());
        ma_decoder_config cfg = ma_decoder_config_init(ma_format_f32, ma_uint32(channels), ma_uint32(sampleRate));
        cfg.seekPointCount = 512;
        if (ma_decoder_init_file_w(path.c_str(), &cfg, &s->dec_) != MA_SUCCESS) return nullptr;
        s->open_ = true;
        ma_uint64 len = 0;
        if (ma_decoder_get_length_in_pcm_frames(&s->dec_, &len) == MA_SUCCESS) s->length_ = int64_t(len);
        return s;
    }
    ~MaSource() override {
        if (open_) ma_decoder_uninit(&dec_);
    }
    int channels() const override { return int(dec_.outputChannels); }
    double sampleRate() const override { return double(dec_.outputSampleRate); }
    int64_t lengthFrames() const override { return length_; }
    int64_t read(float* out, int64_t frames) override {
        ma_uint64 got = 0;
        ma_decoder_read_pcm_frames(&dec_, out, ma_uint64(frames), &got);
        return int64_t(got);
    }
    bool seek(int64_t frame) override { return ma_decoder_seek_to_pcm_frame(&dec_, ma_uint64(std::max<int64_t>(0, frame))) == MA_SUCCESS; }

private:
    MaSource() = default;
    ma_decoder dec_;
    bool open_ = false;
    int64_t length_ = 0;
};

// ---------------------------------------------------------------------------------------------
// Media Foundation
struct ComApartment {
    bool owned = false;
    ComApartment() { owned = SUCCEEDED(CoInitializeEx(nullptr, COINIT_MULTITHREADED)); }
    ~ComApartment() {
        if (owned) CoUninitialize();
    }
};

bool ensureMediaFoundation() {
    thread_local ComApartment apartment;
    static std::once_flag once;
    static bool ok = false;
    std::call_once(once, [] { ok = SUCCEEDED(MFStartup(MF_VERSION, MFSTARTUP_LITE)); });
    return ok;
}

template <class T>
void safeRelease(T*& p) {
    if (p) {
        p->Release();
        p = nullptr;
    }
}

const DWORD kFirstAudio = DWORD(MF_SOURCE_READER_FIRST_AUDIO_STREAM);

class MfSource final : public AudioSource {
public:
    static std::unique_ptr<MfSource> open(const std::wstring& path, std::string& error) {
        if (!ensureMediaFoundation()) {
            error = "Media Foundation is not available";
            return nullptr;
        }
        std::unique_ptr<MfSource> s(new MfSource());
        HRESULT hr = MFCreateSourceReaderFromURL(path.c_str(), nullptr, &s->reader_);
        if (FAILED(hr)) {
            error = "Unsupported or unreadable audio file";
            return nullptr;
        }
        s->reader_->SetStreamSelection(DWORD(MF_SOURCE_READER_ALL_STREAMS), FALSE);
        s->reader_->SetStreamSelection(kFirstAudio, TRUE);
        bool configured = false;
        for (int attempt = 0; attempt < 2 && !configured; ++attempt) {
            IMFMediaType* want = nullptr;
            if (FAILED(MFCreateMediaType(&want))) break;
            want->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Audio);
            want->SetGUID(MF_MT_SUBTYPE, attempt == 0 ? MFAudioFormat_Float : MFAudioFormat_PCM);
            if (attempt == 1) want->SetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, 16);
            configured = SUCCEEDED(s->reader_->SetCurrentMediaType(kFirstAudio, nullptr, want));
            s->isFloat_ = attempt == 0;
            safeRelease(want);
        }
        IMFMediaType* actual = nullptr;
        if (!configured || FAILED(s->reader_->GetCurrentMediaType(kFirstAudio, &actual))) {
            error = "No decodable audio stream found";
            return nullptr;
        }
        UINT32 ch = 0, sr = 0, bits = 0;
        actual->GetUINT32(MF_MT_AUDIO_NUM_CHANNELS, &ch);
        actual->GetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, &sr);
        actual->GetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, &bits);
        safeRelease(actual);
        if (ch == 0 || sr == 0) {
            error = "Audio stream reports an invalid format";
            return nullptr;
        }
        s->channels_ = int(ch);
        s->sampleRate_ = double(sr);
        s->bits_ = bits ? int(bits) : (s->isFloat_ ? 32 : 16);
        PROPVARIANT var;
        PropVariantInit(&var);
        if (SUCCEEDED(s->reader_->GetPresentationAttribute(DWORD(MF_SOURCE_READER_MEDIASOURCE), MF_PD_DURATION, &var)) &&
            var.vt == VT_UI8) {
            s->length_ = int64_t(double(var.uhVal.QuadPart) * 1.0e-7 * s->sampleRate_ + 0.5);
        }
        PropVariantClear(&var);
        return s;
    }
    ~MfSource() override { safeRelease(reader_); }

    int channels() const override { return channels_; }
    double sampleRate() const override { return sampleRate_; }
    int64_t lengthFrames() const override { return length_; }

    int64_t read(float* out, int64_t frames) override {
        int64_t done = 0;
        while (done < frames) {
            const size_t availableFrames = (fifo_.size() - fifoPos_) / size_t(channels_);
            if (availableFrames > 0) {
                const size_t take = std::min<size_t>(availableFrames, size_t(frames - done));
                std::memcpy(out + done * channels_, fifo_.data() + fifoPos_, take * size_t(channels_) * sizeof(float));
                fifoPos_ += take * size_t(channels_);
                done += int64_t(take);
                continue;
            }
            if (eof_ || !pull()) break;
        }
        return done;
    }

    bool seek(int64_t frame) override {
        ensureMediaFoundation();
        PROPVARIANT var;
        PropVariantInit(&var);
        var.vt = VT_I8;
        var.hVal.QuadPart = LONGLONG(double(std::max<int64_t>(0, frame)) / sampleRate_ * 1.0e7);
        const HRESULT hr = reader_->SetCurrentPosition(GUID_NULL, var);
        PropVariantClear(&var);
        fifo_.clear();
        fifoPos_ = 0;
        eof_ = false;
        return SUCCEEDED(hr);
    }

private:
    MfSource() = default;

    bool pull() {
        ensureMediaFoundation();
        fifo_.clear();
        fifoPos_ = 0;
        for (;;) {
            DWORD flags = 0;
            IMFSample* sample = nullptr;
            const HRESULT hr = reader_->ReadSample(kFirstAudio, 0, nullptr, &flags, nullptr, &sample);
            if (FAILED(hr) || (flags & MF_SOURCE_READERF_ERROR)) {
                safeRelease(sample);
                eof_ = true;
                return false;
            }
            if (flags & MF_SOURCE_READERF_ENDOFSTREAM) {
                safeRelease(sample);
                eof_ = true;
                return false;
            }
            if (!sample) continue;  // stream tick or format change without data
            IMFMediaBuffer* buffer = nullptr;
            if (SUCCEEDED(sample->ConvertToContiguousBuffer(&buffer))) {
                BYTE* data = nullptr;
                DWORD len = 0;
                if (SUCCEEDED(buffer->Lock(&data, nullptr, &len))) {
                    append(data, len);
                    buffer->Unlock();
                }
                safeRelease(buffer);
            }
            safeRelease(sample);
            if (!fifo_.empty()) return true;
        }
    }

    void append(const BYTE* data, DWORD bytes) {
        if (isFloat_) {
            const size_t n = bytes / sizeof(float);
            fifo_.resize(n);
            std::memcpy(fifo_.data(), data, n * sizeof(float));
        } else if (bits_ == 16) {
            const size_t n = bytes / 2;
            fifo_.resize(n);
            const int16_t* s = reinterpret_cast<const int16_t*>(data);
            for (size_t i = 0; i < n; ++i) fifo_[i] = float(s[i]) * (1.0f / 32768.0f);
        } else if (bits_ == 24) {
            const size_t n = bytes / 3;
            fifo_.resize(n);
            for (size_t i = 0; i < n; ++i) {
                const int32_t v = (int32_t(data[i * 3]) << 8) | (int32_t(data[i * 3 + 1]) << 16) | (int32_t(data[i * 3 + 2]) << 24);
                fifo_[i] = float(v >> 8) * (1.0f / 8388608.0f);
            }
        } else {  // 32-bit integer
            const size_t n = bytes / 4;
            fifo_.resize(n);
            const int32_t* s = reinterpret_cast<const int32_t*>(data);
            for (size_t i = 0; i < n; ++i) fifo_[i] = float(double(s[i]) / 2147483648.0);
        }
    }

    IMFSourceReader* reader_ = nullptr;
    int channels_ = 0, bits_ = 32;
    double sampleRate_ = 0.0;
    int64_t length_ = 0;
    bool isFloat_ = true, eof_ = false;
    std::vector<float> fifo_;
    size_t fifoPos_ = 0;
};

// ---------------------------------------------------------------------------------------------
// Channel / sample-rate conversion on top of any source
class ConvertingSource final : public AudioSource {
public:
    static std::unique_ptr<AudioSource> wrap(std::unique_ptr<AudioSource> inner, int channels, double sampleRate) {
        const int outCh = channels > 0 ? channels : inner->channels();
        const double outSr = sampleRate > 0.0 ? sampleRate : inner->sampleRate();
        if (outCh == inner->channels() && outSr == inner->sampleRate()) return inner;
        std::unique_ptr<ConvertingSource> s(new ConvertingSource());
        ma_data_converter_config cfg = ma_data_converter_config_init(ma_format_f32, ma_format_f32, ma_uint32(inner->channels()),
                                                                     ma_uint32(outCh), ma_uint32(inner->sampleRate()),
                                                                     ma_uint32(outSr));
        cfg.resampling.linear.lpfOrder = 8;
        if (ma_data_converter_init(&cfg, nullptr, &s->conv_) != MA_SUCCESS) return nullptr;
        s->ready_ = true;
        s->inner_ = std::move(inner);
        s->channels_ = outCh;
        s->sampleRate_ = outSr;
        s->staging_.resize(size_t(4096) * size_t(s->inner_->channels()));
        return s;
    }
    ~ConvertingSource() override {
        if (ready_) ma_data_converter_uninit(&conv_, nullptr);
    }
    int channels() const override { return channels_; }
    double sampleRate() const override { return sampleRate_; }
    int64_t lengthFrames() const override {
        return int64_t(double(inner_->lengthFrames()) * sampleRate_ / inner_->sampleRate() + 0.5);
    }
    int64_t read(float* out, int64_t frames) override {
        int64_t done = 0;
        const int inCh = inner_->channels();
        while (done < frames) {
            if (stagedFrames_ == stagedPos_ && !innerEof_) {
                stagedPos_ = 0;
                stagedFrames_ = inner_->read(staging_.data(), 4096);
                if (stagedFrames_ <= 0) {
                    stagedFrames_ = 0;
                    innerEof_ = true;
                }
            }
            ma_uint64 inCount = ma_uint64(stagedFrames_ - stagedPos_);
            ma_uint64 outCount = ma_uint64(frames - done);
            if (inCount == 0 && innerEof_) break;
            if (ma_data_converter_process_pcm_frames(&conv_, staging_.data() + stagedPos_ * inCh, &inCount, out + done * channels_,
                                                     &outCount) != MA_SUCCESS)
                break;
            stagedPos_ += int64_t(inCount);
            done += int64_t(outCount);
            if (inCount == 0 && outCount == 0) break;
        }
        return done;
    }
    bool seek(int64_t frame) override {
        const bool ok = inner_->seek(int64_t(double(frame) * inner_->sampleRate() / sampleRate_));
        ma_data_converter_reset(&conv_);
        stagedPos_ = stagedFrames_ = 0;
        innerEof_ = false;
        return ok;
    }

private:
    ConvertingSource() = default;
    std::unique_ptr<AudioSource> inner_;
    ma_data_converter conv_;
    bool ready_ = false, innerEof_ = false;
    int channels_ = 2;
    double sampleRate_ = 48000.0;
    std::vector<float> staging_;
    int64_t stagedPos_ = 0, stagedFrames_ = 0;
};

}  // namespace

// ------------------------------------------------------------------------------------------------
std::unique_ptr<AudioSource> openAudioSource(const std::string& utf8Path, int channels, double sampleRate, std::string& error) {
    const std::wstring path = widen(utf8Path);
    if (GetFileAttributesW(path.c_str()) == INVALID_FILE_ATTRIBUTES) {
        error = "File not found: " + utf8Path;
        return nullptr;
    }
    const std::string ext = lowerExtension(utf8Path);
    const bool builtIn = ext == "wav" || ext == "wave" || ext == "flac" || ext == "mp3" || ext == "ogg" || ext == "oga" ||
                         ext == "aif" || ext == "aiff" || ext == "aifc";
    if (builtIn) {
        if (auto s = MaSource::open(path, channels, sampleRate)) return s;
    }
    std::string mfError;
    if (auto mf = MfSource::open(path, mfError)) {
        if (auto wrapped = ConvertingSource::wrap(std::move(mf), channels, sampleRate)) return wrapped;
        mfError = "Could not set up sample-rate conversion";
    }
    if (!builtIn) {
        if (auto s = MaSource::open(path, channels, sampleRate)) return s;
    }
    error = mfError.empty() ? "Unsupported audio format" : mfError;
    return nullptr;
}

bool probeAudioFile(const std::string& utf8Path, AudioFileInfo& info, std::string& error) {
    std::unique_ptr<AudioSource> s = openAudioSource(utf8Path, 0, 0.0, error);
    if (!s) return false;
    info.sampleRate = s->sampleRate();
    info.channels = s->channels();
    info.frames = s->lengthFrames();
    info.seconds = info.sampleRate > 0.0 ? double(info.frames) / info.sampleRate : 0.0;
    return true;
}

std::shared_ptr<AudioBuffer> loadAudioFile(const std::string& utf8Path, double targetSampleRate, std::string& error) {
    std::unique_ptr<AudioSource> s = openAudioSource(utf8Path, 0, targetSampleRate, error);
    if (!s) return nullptr;
    if (s->channels() > 2) {
        s = openAudioSource(utf8Path, 2, targetSampleRate, error);
        if (!s) return nullptr;
    }
    auto buf = std::make_shared<AudioBuffer>();
    buf->channels = s->channels();
    buf->sampleRate = s->sampleRate();
    const int ch = buf->channels;
    const int64_t hint = std::max<int64_t>(s->lengthFrames(), 0);
    for (int c = 0; c < ch; ++c) buf->data[c].reserve(size_t(hint) + 1024);
    std::vector<float> chunk(size_t(8192) * size_t(ch));
    for (;;) {
        const int64_t got = s->read(chunk.data(), 8192);
        if (got <= 0) break;
        for (int c = 0; c < ch; ++c) {
            const size_t base = buf->data[c].size();
            buf->data[c].resize(base + size_t(got));
            for (int64_t i = 0; i < got; ++i) buf->data[c][base + size_t(i)] = chunk[size_t(i) * size_t(ch) + size_t(c)];
        }
        buf->frames += got;
    }
    return buf;
}

// ------------------------------------------------------------------------------------------------
bool WavWriter::open(const std::string& utf8Path, int sampleRate, int channels, int bitDepth, std::string& error) {
    close();
    file_ = _wfopen(widen(utf8Path).c_str(), L"wb");
    if (!file_) {
        error = "Cannot create file: " + utf8Path;
        return false;
    }
    std::setvbuf(file_, nullptr, _IOFBF, 1 << 16);
    sampleRate_ = sampleRate;
    channels_ = channels;
    bits_ = (bitDepth == 16 || bitDepth == 32) ? bitDepth : 24;
    frames_ = 0;
    lastHeaderAt_ = 0;
    writeHeader();
    return true;
}

void WavWriter::writeHeader() {
    const uint32_t bytesPerFrame = uint32_t(channels_ * bits_ / 8);
    const uint64_t dataBytes64 = uint64_t(frames_) * bytesPerFrame;
    const uint32_t dataBytes = dataBytes64 > 0xFFFFFF00ull ? 0xFFFFFF00u : uint32_t(dataBytes64);
    unsigned char h[44];
    auto put32 = [&](int at, uint32_t v) {
        h[at] = v & 0xFF;
        h[at + 1] = (v >> 8) & 0xFF;
        h[at + 2] = (v >> 16) & 0xFF;
        h[at + 3] = (v >> 24) & 0xFF;
    };
    auto put16 = [&](int at, uint16_t v) {
        h[at] = v & 0xFF;
        h[at + 1] = (v >> 8) & 0xFF;
    };
    std::memcpy(h, "RIFF", 4);
    put32(4, 36 + dataBytes);
    std::memcpy(h + 8, "WAVEfmt ", 8);
    put32(16, 16);
    put16(20, bits_ == 32 ? 3 : 1);  // IEEE float or PCM
    put16(22, uint16_t(channels_));
    put32(24, uint32_t(sampleRate_));
    put32(28, uint32_t(sampleRate_) * bytesPerFrame);
    put16(32, uint16_t(bytesPerFrame));
    put16(34, uint16_t(bits_));
    std::memcpy(h + 36, "data", 4);
    put32(40, dataBytes);
    const long at = std::ftell(file_);
    std::fseek(file_, 0, SEEK_SET);
    std::fwrite(h, 1, 44, file_);
    if (at > 44) std::fseek(file_, at, SEEK_SET);
}

bool WavWriter::write(const float* x, int64_t frames) {
    if (!file_ || frames <= 0) return file_ != nullptr;
    const size_t samples = size_t(frames) * size_t(channels_);
    size_t wrote = 0;
    if (bits_ == 32) {
        wrote = std::fwrite(x, sizeof(float), samples, file_);
    } else {
        scratch_.resize(samples * size_t(bits_ / 8));
        unsigned char* o = scratch_.data();
        if (bits_ == 24) {
            for (size_t i = 0; i < samples; ++i) {
                const float c = x[i] < -1.0f ? -1.0f : (x[i] > 1.0f ? 1.0f : x[i]);
                const int32_t v = int32_t(std::lrintf(c * 8388607.0f));
                *o++ = (unsigned char)(v & 0xFF);
                *o++ = (unsigned char)((v >> 8) & 0xFF);
                *o++ = (unsigned char)((v >> 16) & 0xFF);
            }
        } else {
            for (size_t i = 0; i < samples; ++i) {
                // triangular dither decorrelates the 16-bit quantisation error from the signal
                rng_ = rng_ * 1664525u + 1013904223u;
                const float r1 = float(rng_ >> 8) * (1.0f / 16777216.0f);
                rng_ = rng_ * 1664525u + 1013904223u;
                const float r2 = float(rng_ >> 8) * (1.0f / 16777216.0f);
                float c = x[i] * 32767.0f + (r1 - r2);
                c = c < -32768.0f ? -32768.0f : (c > 32767.0f ? 32767.0f : c);
                const int16_t v = int16_t(std::lrintf(c));
                *o++ = (unsigned char)(v & 0xFF);
                *o++ = (unsigned char)((v >> 8) & 0xFF);
            }
        }
        wrote = std::fwrite(scratch_.data(), size_t(bits_ / 8), samples, file_);
    }
    frames_ += frames;
    if (frames_ - lastHeaderAt_ > int64_t(sampleRate_) * 10) {  // keep the header valid during long takes
        writeHeader();
        std::fflush(file_);
        lastHeaderAt_ = frames_;
    }
    return wrote == samples;
}

void WavWriter::close() {
    if (!file_) return;
    writeHeader();
    std::fclose(file_);
    file_ = nullptr;
}

// ------------------------------------------------------------------------------------------------
bool encodeMp3(const std::string& inputPath, const std::string& mp3Path, int kbps, std::atomic<float>* progress,
               const std::atomic<bool>* cancel, std::string& error) {
    AudioFileInfo info;
    if (!probeAudioFile(inputPath, info, error)) return false;
    const int sr = info.sampleRate >= 46000.0 ? 48000 : 44100;
    std::unique_ptr<AudioSource> src = openAudioSource(inputPath, 2, double(sr), error);
    if (!src) return false;
    if (!ensureMediaFoundation()) {
        error = "Media Foundation is not available";
        return false;
    }
    static const int allowed[] = {96, 128, 160, 192, 224, 256, 320};
    int rate = 192;
    for (int a : allowed)
        if (std::abs(a - kbps) < std::abs(rate - kbps)) rate = a;

    IMFSinkWriter* writer = nullptr;
    IMFMediaType *outType = nullptr, *inType = nullptr;
    DWORD stream = 0;
    bool ok = false;
    do {
        if (FAILED(MFCreateSinkWriterFromURL(widen(mp3Path).c_str(), nullptr, nullptr, &writer))) {
            error = "Cannot create the MP3 file";
            break;
        }
        MFCreateMediaType(&outType);
        outType->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Audio);
        outType->SetGUID(MF_MT_SUBTYPE, MFAudioFormat_MP3);
        outType->SetUINT32(MF_MT_AUDIO_NUM_CHANNELS, 2);
        outType->SetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, UINT32(sr));
        outType->SetUINT32(MF_MT_AUDIO_AVG_BYTES_PER_SECOND, UINT32(rate * 125));
        if (FAILED(writer->AddStream(outType, &stream))) {
            error = "The Windows MP3 encoder rejected the output format";
            break;
        }
        MFCreateMediaType(&inType);
        inType->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Audio);
        inType->SetGUID(MF_MT_SUBTYPE, MFAudioFormat_PCM);
        inType->SetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, 16);
        inType->SetUINT32(MF_MT_AUDIO_NUM_CHANNELS, 2);
        inType->SetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, UINT32(sr));
        inType->SetUINT32(MF_MT_AUDIO_BLOCK_ALIGNMENT, 4);
        inType->SetUINT32(MF_MT_AUDIO_AVG_BYTES_PER_SECOND, UINT32(sr * 4));
        inType->SetUINT32(MF_MT_ALL_SAMPLES_INDEPENDENT, TRUE);
        if (FAILED(writer->SetInputMediaType(stream, inType, nullptr))) {
            error = "The Windows MP3 encoder is not available on this system";
            break;
        }
        if (FAILED(writer->BeginWriting())) {
            error = "Cannot start MP3 encoding";
            break;
        }
        const int64_t total = std::max<int64_t>(1, src->lengthFrames());
        const int chunk = 4096;
        std::vector<float> pcm(size_t(chunk) * 2);
        int64_t pos = 0;
        bool failed = false;
        for (;;) {
            if (cancel && cancel->load()) {
                error = "Cancelled";
                failed = true;
                break;
            }
            const int64_t got = src->read(pcm.data(), chunk);
            if (got <= 0) break;
            IMFMediaBuffer* buffer = nullptr;
            IMFSample* sample = nullptr;
            const DWORD bytes = DWORD(got * 4);
            if (FAILED(MFCreateMemoryBuffer(bytes, &buffer))) {
                failed = true;
                break;
            }
            BYTE* data = nullptr;
            buffer->Lock(&data, nullptr, nullptr);
            int16_t* o = reinterpret_cast<int16_t*>(data);
            for (int64_t i = 0; i < got * 2; ++i) {
                const float c = pcm[size_t(i)] < -1.0f ? -1.0f : (pcm[size_t(i)] > 1.0f ? 1.0f : pcm[size_t(i)]);
                o[i] = int16_t(std::lrintf(c * 32767.0f));
            }
            buffer->Unlock();
            buffer->SetCurrentLength(bytes);
            MFCreateSample(&sample);
            sample->AddBuffer(buffer);
            sample->SetSampleTime(LONGLONG(double(pos) / sr * 1.0e7));
            sample->SetSampleDuration(LONGLONG(double(got) / sr * 1.0e7));
            const HRESULT hr = writer->WriteSample(stream, sample);
            safeRelease(sample);
            safeRelease(buffer);
            if (FAILED(hr)) {
                error = "MP3 encoding failed while writing";
                failed = true;
                break;
            }
            pos += got;
            if (progress) progress->store(std::min(0.99f, float(double(pos) / double(total))));
        }
        const HRESULT fin = writer->Finalize();
        if (failed) break;
        if (FAILED(fin)) {
            error = "MP3 encoding could not be finalised";
            break;
        }
        ok = true;
    } while (false);
    safeRelease(inType);
    safeRelease(outType);
    safeRelease(writer);
    if (!ok) DeleteFileW(widen(mp3Path).c_str());
    if (ok && progress) progress->store(1.0f);
    return ok;
}

}  // namespace bybobylab
