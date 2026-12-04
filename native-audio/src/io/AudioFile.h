// Byboby-lab - audio file decoding, WAV writing and MP3 encoding.
//
// Decoding: WAV / AIFF / FLAC / MP3 / OGG Vorbis are decoded by miniaudio's built-in decoders.
// Everything else Windows can read (AAC, M4A, WMA, ...) goes through a Media Foundation source reader.
// Encoding: WAV is written directly; MP3 uses the Media Foundation MP3 encoder that ships with Windows.
#pragma once

#include <atomic>
#include <cstdint>
#include <cstdio>
#include <memory>
#include <string>
#include <vector>

namespace bybobylab {

std::wstring widen(const std::string& utf8);
std::string narrow(const std::wstring& wide);
/// Text that Windows or a driver hands over as plain `char` (the "A" APIs such as DirectSoundEnumerateA,
/// ASIO channel names and error messages) is in the system ANSI code page, not UTF-8 - "Intel(R)" arrives
/// with the single byte 0xAE. Returns valid UTF-8 (plain ASCII included) unchanged, converts anything else
/// from the ANSI code page.
std::string systemTextToUtf8(const char* text);

/// A seekable stream of interleaved 32-bit float frames.
class AudioSource {
public:
    virtual ~AudioSource() = default;
    virtual int channels() const = 0;
    virtual double sampleRate() const = 0;
    /// Total length in frames, or 0 when unknown.
    virtual int64_t lengthFrames() const = 0;
    /// Reads up to `frames` frames; returns the number read (0 at end of stream).
    virtual int64_t read(float* interleaved, int64_t frames) = 0;
    virtual bool seek(int64_t frame) = 0;
};

/// Opens a file for decoding. channels / sampleRate of 0 keep the file's native layout;
/// any other value converts (channel mixing and resampling) on the fly.
std::unique_ptr<AudioSource> openAudioSource(const std::string& utf8Path, int channels, double sampleRate, std::string& error);

struct AudioFileInfo {
    double sampleRate = 0.0;
    int channels = 0;
    int64_t frames = 0;
    double seconds = 0.0;
};
bool probeAudioFile(const std::string& utf8Path, AudioFileInfo& info, std::string& error);

/// Fully decoded audio held in memory (1 or 2 channels, planar).
struct AudioBuffer {
    int channels = 0;
    double sampleRate = 0.0;
    int64_t frames = 0;
    std::vector<float> data[2];
};
std::shared_ptr<AudioBuffer> loadAudioFile(const std::string& utf8Path, double targetSampleRate, std::string& error);

/// Streaming WAV writer (PCM 16 / 24 bit or 32-bit float). The header is rewritten on close and
/// refreshed periodically, so an interrupted recording stays readable up to the last refresh.
class WavWriter {
public:
    ~WavWriter() { close(); }
    bool open(const std::string& utf8Path, int sampleRate, int channels, int bitDepth, std::string& error);
    bool write(const float* interleaved, int64_t frames);
    void close();
    bool isOpen() const { return file_ != nullptr; }
    int64_t framesWritten() const { return frames_; }

private:
    void writeHeader();
    std::FILE* file_ = nullptr;
    int sampleRate_ = 48000, channels_ = 2, bits_ = 24;
    int64_t frames_ = 0, lastHeaderAt_ = 0;
    std::vector<unsigned char> scratch_;
    uint32_t rng_ = 0x12345678u;
};

/// Encodes any decodable file to MP3 (stereo, 44.1 or 48 kHz). progress (0..1) and cancel may be null.
bool encodeMp3(const std::string& inputPath, const std::string& mp3Path, int kbps, std::atomic<float>* progress,
               const std::atomic<bool>* cancel, std::string& error);

}  // namespace bybobylab
