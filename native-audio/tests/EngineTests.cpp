// Byboby-lab - engine-level tests. The engine is driven by calling its audio callback directly, so no
// audio hardware is needed. One optional test opens the real default output device silently; enable
// it with the environment variable BYBOBYLAB_TEST_DEVICES=1.
#include <chrono>
#include <cstdlib>
#include <filesystem>
#include <thread>

#include "TestFramework.h"
#include "TestUtil.h"
#include "engine/Engine.h"
#include "io/AudioFile.h"
#include "json.hpp"

using namespace bybobylab;
using namespace bybobylab::test;
using nlohmann::json;

namespace {

const double kSr = 48000.0;

std::string tempDir() {
    static const std::string dir = [] {
        const auto p = std::filesystem::temp_directory_path() / ("bybobylab_native_tests_" + std::to_string(std::rand()));
        std::filesystem::create_directories(p);
        return p.u8string();
    }();
    return dir;
}
std::string tempFile(const std::string& name) { return (std::filesystem::u8path(tempDir()) / std::filesystem::u8path(name)).u8string(); }

void writeWav(const std::string& path, const std::vector<float>& mono, int sampleRate = 48000, int bits = 32, int channels = 1) {
    WavWriter w;
    std::string error;
    CHECK_MSG(w.open(path, sampleRate, channels, bits, error), error);
    if (channels == 1) {
        w.write(mono.data(), int64_t(mono.size()));
    } else {
        std::vector<float> inter(mono.size() * 2);
        for (size_t i = 0; i < mono.size(); ++i) inter[i * 2] = inter[i * 2 + 1] = mono[i];
        w.write(inter.data(), int64_t(mono.size()));
    }
    w.close();
}

void sleepMs(int ms) { std::this_thread::sleep_for(std::chrono::milliseconds(ms)); }

/// Drives the engine like a device would: mono input in, stereo output out, in fixed blocks.
struct Driver {
    Engine& engine;
    int block = 480;
    int64_t inputPos = 0;
    std::vector<float> outL, outR;
    std::function<float(int64_t)> input = [](int64_t) { return 0.0f; };
    int pauseEveryBlocks = 4;  // give the decoder / writer threads time, as a real device would

    explicit Driver(Engine& e) : engine(e) {}

    void run(double seconds) {
        std::vector<float> in(static_cast<size_t>(block)), out(static_cast<size_t>(block) * 2);
        const int blocks = int(seconds * kSr / block + 0.5);
        for (int b = 0; b < blocks; ++b) {
            for (int i = 0; i < block; ++i) in[size_t(i)] = input(inputPos + i);
            engine.audioCallback(in.data(), 1, out.data(), 2, block);
            inputPos += block;
            for (int i = 0; i < block; ++i) {
                outL.push_back(out[size_t(i) * 2]);
                outR.push_back(out[size_t(i) * 2 + 1]);
            }
            if (pauseEveryBlocks > 0 && b % pauseEveryBlocks == pauseEveryBlocks - 1) sleepMs(2);
        }
    }
    void clear() {
        outL.clear();
        outR.clear();
    }
};

const char* kCleanRig = R"({"slots":[],"amp":{"enabled":false},"cab":{"enabled":false}})";
const char* kHeavyRig = R"({"slots":[{"type":"fuzz","params":{"fuzz":9}}],
                            "amp":{"enabled":true,"model":6,"params":[8,5,5,6,5,5,0,3]},
                            "cab":{"enabled":true,"model":6}})";

}  // namespace

BYBOBYLAB_TEST(wav_roundtrip_all_bit_depths) {
    const std::vector<float> src = sine(440.0, 0.5f, 0.5, kSr);
    for (int bits : {16, 24, 32}) {
        const std::string path = tempFile("roundtrip" + std::to_string(bits) + ".wav");
        writeWav(path, src, 48000, bits);
        std::string error;
        auto buf = loadAudioFile(path, 0.0, error);
        CHECK_MSG(buf != nullptr, error);
        if (!buf) continue;
        CHECK(buf->frames == int64_t(src.size()));
        CHECK(buf->channels == 1 && buf->sampleRate == 48000.0);
        float err = 0.0f;
        for (size_t i = 0; i < src.size(); ++i) err = std::max(err, std::fabs(buf->data[0][i] - src[i]));
        CHECK_MSG(err < (bits == 16 ? 1.0e-4f : 1.0e-6f), std::to_string(bits) + "-bit error " + std::to_string(err));
    }
}

BYBOBYLAB_TEST(decoder_resamples_and_remixes) {
    const std::string path = tempFile("sr44.wav");
    writeWav(path, sine(1000.0, 0.5f, 1.0, 44100.0), 44100, 24);
    std::string error;
    auto src = openAudioSource(path, 2, 48000.0, error);
    CHECK_MSG(src != nullptr, error);
    if (!src) return;
    CHECK(src->channels() == 2 && src->sampleRate() == 48000.0);
    CHECK_NEAR(double(src->lengthFrames()), 48000.0, 4.0);
    std::vector<float> inter(48000 * 2);
    const int64_t got = src->read(inter.data(), 48000);
    CHECK(got > 47000);
    std::vector<float> left;
    for (int64_t i = 8000; i < 8000 + 16384 && i < got; ++i) left.push_back(inter[size_t(i) * 2]);
    CHECK_NEAR(dominantFrequency(left, 48000.0), 1000.0, 5.0);
    CHECK(src->seek(24000));
    CHECK(src->read(inter.data(), 100) == 100);

    std::string missing;
    CHECK(openAudioSource(tempFile("does-not-exist.wav"), 0, 0.0, missing) == nullptr);
    CHECK(!missing.empty());
}

BYBOBYLAB_TEST(aiff_files_decode) {
    // minimal 16-bit mono AIFF written by hand (big-endian, 80-bit extended sample rate)
    const std::string path = tempFile("tone.aiff");
    const std::vector<float> src = sine(440.0, 0.5f, 0.25, 44100.0);
    std::vector<unsigned char> f;
    auto be32 = [&](uint32_t v) { for (int s = 24; s >= 0; s -= 8) f.push_back((unsigned char)(v >> s)); };
    auto be16 = [&](uint16_t v) { f.push_back((unsigned char)(v >> 8)); f.push_back((unsigned char)v); };
    auto tag = [&](const char* t) { f.insert(f.end(), t, t + 4); };
    const uint32_t frames = uint32_t(src.size()), dataBytes = frames * 2;
    tag("FORM"); be32(4 + 8 + 18 + 8 + 8 + dataBytes); tag("AIFF");
    tag("COMM"); be32(18); be16(1); be32(frames); be16(16);
    const unsigned char rate44100[10] = {0x40, 0x0E, 0xAC, 0x44, 0, 0, 0, 0, 0, 0};
    f.insert(f.end(), rate44100, rate44100 + 10);
    tag("SSND"); be32(8 + dataBytes); be32(0); be32(0);
    for (float v : src) be16(uint16_t(int16_t(std::lrintf(v * 32767.0f))));
    FILE* fp = _wfopen(widen(path).c_str(), L"wb");
    CHECK(fp != nullptr);
    if (!fp) return;
    std::fwrite(f.data(), 1, f.size(), fp);
    std::fclose(fp);

    std::string error;
    auto buf = loadAudioFile(path, 0.0, error);
    CHECK_MSG(buf != nullptr, "AIFF: " + error);
    if (!buf) return;
    CHECK(buf->sampleRate == 44100.0 && buf->frames == int64_t(frames));
    float err = 0.0f;
    for (size_t i = 0; i < src.size(); ++i) err = std::max(err, std::fabs(buf->data[0][i] - src[i]));
    CHECK(err < 1.0e-3f);
}

BYBOBYLAB_TEST(mp3_export_produces_a_playable_file) {
    const std::string wav = tempFile("for_mp3.wav"), mp3 = tempFile("out.mp3");
    writeWav(wav, sine(440.0, 0.4f, 2.0, kSr), 48000, 24, 2);
    Engine engine;
    const json r = json::parse(engine.exportMp3(wav, mp3, 192));
    CHECK_MSG(r.value("ok", false), r.value("error", std::string()));
    if (!r.value("ok", false)) return;
    std::string error;
    AudioFileInfo info;
    CHECK_MSG(probeAudioFile(mp3, info, error), error);
    CHECK_MSG(info.seconds > 1.9 && info.seconds < 2.2, "mp3 length " + std::to_string(info.seconds));
    auto buf = loadAudioFile(mp3, 48000.0, error);
    CHECK(buf != nullptr);
    if (buf && buf->frames > 60000) {
        std::vector<float> seg(buf->data[0].begin() + 24000, buf->data[0].begin() + 24000 + 16384);
        CHECK_NEAR(dominantFrequency(seg, 48000.0), 440.0, 4.0);
    }
    CHECK(std::filesystem::file_size(std::filesystem::u8path(mp3)) < std::filesystem::file_size(std::filesystem::u8path(wav)) / 4);
}

BYBOBYLAB_TEST(waveform_peaks) {
    const std::string path = tempFile("peaks.wav");
    std::vector<float> src(48000, 0.0f);
    for (size_t i = 24000; i < 48000; ++i) src[i] = (i % 2) ? 0.8f : -0.6f;
    writeWav(path, src);
    Engine engine;
    std::string error;
    const std::vector<float> peaks = engine.computePeaks(path, 100, error);
    CHECK(peaks.size() == 200);
    if (peaks.size() != 200) return;
    CHECK_NEAR(peaks[20 * 2 + 1], 0.0, 1.0e-6);
    CHECK_NEAR(peaks[80 * 2], -0.6, 1.0e-3);
    CHECK_NEAR(peaks[80 * 2 + 1], 0.8, 1.0e-3);
    const json probe = json::parse(engine.probeJson(path));
    CHECK(probe.value("ok", false));
    CHECK_NEAR(probe.value("seconds", 0.0), 1.0, 1.0e-3);
}

BYBOBYLAB_TEST(description_lists_everything) {
    Engine engine;
    const json d = json::parse(engine.describeJson());
    CHECK(d["effects"].size() == 17);
    CHECK(d["amp"]["models"].size() == 8);
    CHECK(d["amp"]["params"].size() == 8);
    CHECK(d["cabinet"]["models"].size() >= 8);
    CHECK(d["eqFrequencies"].size() == 10);
    CHECK(d["meters"]["count"] == 128);
}

BYBOBYLAB_TEST(guitar_signal_reaches_output_and_monitoring_mutes_it) {
    Engine engine;
    engine.prepareOffline(kSr);
    CHECK(engine.setRig(kCleanRig).empty());
    Driver d(engine);
    d.input = [](int64_t i) { return 0.25f * std::sin(2.0f * kPiF * 440.0f * float(i) / float(kSr)); };
    d.run(0.5);
    CHECK_NEAR(peak(d.outL, 12000, 8000), 0.25, 0.01);
    float meters[Engine::kMeterCount];
    engine.readMeters(meters, Engine::kMeterCount);
    CHECK_NEAR(meters[Engine::kInputPeak], 0.25, 0.01);
    CHECK(meters[Engine::kMasterL] > 0.2f);
    CHECK(meters[Engine::kInputClip] == 0.0f);

    engine.setInputGainDb(6.0f);
    d.clear();
    d.run(0.5);
    CHECK_NEAR(peak(d.outL, 12000, 8000), 0.5, 0.02);

    engine.setMonitoring(false);
    d.clear();
    d.run(0.5);
    CHECK(peak(d.outL, 12000, 8000) < 1.0e-4f);
    engine.readMeters(meters, Engine::kMeterCount);
    CHECK(meters[Engine::kGuitarL] > 0.2f);  // still processed and metered, just not sent to the output

    // clipping input is flagged
    d.input = [](int64_t) { return 1.0f; };
    d.run(0.05);
    engine.readMeters(meters, Engine::kMeterCount);
    CHECK(meters[Engine::kInputClip] == 1.0f);
}

BYBOBYLAB_TEST(rig_changes_while_running_are_safe) {
    Engine engine;
    engine.prepareOffline(kSr);
    Driver d(engine);
    d.pauseEveryBlocks = 0;
    d.input = [](int64_t i) { return 0.2f * std::sin(2.0f * kPiF * 196.0f * float(i) / float(kSr)); };
    for (int round = 0; round < 12; ++round) {
        CHECK(engine.setRig(round % 2 ? kHeavyRig : kCleanRig).empty());
        engine.setSlotParam(0, 0, float(round % 10));
        engine.setAmpModel(round % 8);
        engine.setAmpParam(Amp::kGain, float(round % 10));
        CHECK(engine.setCabinet(json({{"enabled", true}, {"model", round % 9}, {"micPosition", 0.1 * (round % 10)}}).dump()).empty());
        d.run(0.1);
        float meters[Engine::kMeterCount];
        engine.readMeters(meters, Engine::kMeterCount);  // also frees retired rigs
    }
    CHECK(allFinite(d.outL) && allFinite(d.outR));
    CHECK(peak(d.outL) <= 1.0f);
    CHECK(rms(d.outL, d.outL.size() - 4800, 4800) > 1.0e-3f);
    CHECK(!engine.setRig("{not json").empty());
    CHECK(!engine.setRig(R"({"slots":[{"type":"unknown"}]})").empty());
}

BYBOBYLAB_TEST(music_never_passes_through_the_guitar_rig) {
    const std::string path = tempFile("backing.wav");
    const std::vector<float> song = sine(330.0, 0.3f, 3.0, kSr);
    writeWav(path, song, 48000, 32, 2);

    Engine engine;
    engine.prepareOffline(kSr);
    CHECK(engine.setRig(kHeavyRig).empty());  // an extreme rig: anything routed through it would be mangled
    std::string error;
    CHECK_MSG(engine.music().open(path, false, 0.0, error, nullptr), error);
    sleepMs(150);
    Driver d(engine);
    d.run(0.1);  // lets the rig settle with a silent guitar input
    d.clear();
    engine.music().play();
    d.run(1.0);
    // after the 6 ms start ramp the output must be the file, sample for sample
    float err = 0.0f;
    for (size_t i = 600; i < 40000; ++i) err = std::max(err, std::fabs(d.outL[i] - song[i]));
    CHECK_MSG(err < 2.0e-4f, "music differs from the file by " + std::to_string(err));
    CHECK(engine.music().state() == MusicPlayer::Playing);
    CHECK_NEAR(engine.music().positionSeconds(), 1.0, 0.02);
}

BYBOBYLAB_TEST(backing_track_and_guitar_are_independent) {
    const std::string path = tempFile("backing2.wav");
    writeWav(path, sine(262.0, 0.2f, 3.0, kSr), 48000, 32, 2);
    auto guitar = [](int64_t i) { return 0.1f * std::sin(2.0f * kPiF * 110.0f * float(i) / float(kSr)); };
    const char* rig = R"({"slots":[{"type":"overdrive"}],"amp":{"enabled":true,"model":3},"cab":{"enabled":true,"model":4}})";

    auto capture = [&](bool withMusic, bool withGuitar) {
        Engine engine;
        engine.prepareOffline(kSr);
        engine.setRig(rig);
        std::string error;
        if (withMusic) engine.music().open(path, false, 0.0, error, nullptr);
        sleepMs(150);
        Driver d(engine);
        if (withGuitar) d.input = guitar;
        if (withMusic) engine.music().play();
        d.run(1.0);
        return d.outL;
    };
    const std::vector<float> both = capture(true, true), music = capture(true, false), gtr = capture(false, true);
    float err = 0.0f;
    for (size_t i = 1000; i < 40000; ++i) err = std::max(err, std::fabs(both[i] - (music[i] + gtr[i])));
    CHECK_MSG(err < 2.0e-3f, "mix is not the plain sum of the two paths: " + std::to_string(err));
    CHECK(rms(gtr, 20000, 10000) > 0.01f && rms(music, 20000, 10000) > 0.05f);

    // independent level controls
    Engine engine;
    engine.prepareOffline(kSr);
    engine.setRig(kCleanRig);
    std::string error;
    engine.music().open(path, true, 0.0, error, nullptr);
    engine.music().setVolume(0.5f);
    engine.setGuitarVolumeDb(-6.0f);
    sleepMs(150);
    Driver d(engine);
    d.input = guitar;
    d.run(1.0);
    std::vector<float> seg(d.outL.begin() + 16000, d.outL.begin() + 16000 + 16384);
    CHECK_NEAR(magnitudeAt(seg, 262.0, kSr), 0.1, 0.01);    // 0.2 * 0.5
    CHECK_NEAR(magnitudeAt(seg, 110.0, kSr), 0.05, 0.006);  // 0.1 * -6 dB
}

BYBOBYLAB_TEST(music_transport_seek_loop_end_and_gapless) {
    const std::string a = tempFile("a.wav"), b = tempFile("b.wav");
    writeWav(a, sine(440.0, 0.3f, 1.0, kSr), 48000, 24, 2);
    writeWav(b, sine(880.0, 0.3f, 1.0, kSr), 48000, 24, 2);
    Engine engine;
    engine.prepareOffline(kSr);
    engine.setRig(kCleanRig);
    MusicPlayer& m = engine.music();
    std::string error;
    AudioFileInfo info;
    CHECK(m.open(a, true, 0.0, error, &info));
    CHECK_NEAR(info.seconds, 1.0, 0.01);
    const int serial = m.trackSerial();
    m.queueNext(b);
    sleepMs(150);
    CHECK(m.hasQueuedNext());
    Driver d(engine);
    d.run(1.5);
    // gapless: no silence at the join, and the second file is playing
    CHECK(m.trackSerial() == serial + 2 || m.trackSerial() == serial + 1);
    CHECK(m.state() == MusicPlayer::Playing);
    CHECK_NEAR(m.positionSeconds(), 0.5, 0.03);
    CHECK_MSG(peak(d.outL, 47000, 2000) > 0.2f, "gap at the track boundary");
    std::vector<float> tail(d.outL.begin() + 52000, d.outL.begin() + 52000 + 8192);
    CHECK_NEAR(dominantFrequency(tail, kSr), 880.0, 12.0);

    m.seek(0.9);
    d.clear();
    d.run(0.5);
    CHECK(m.state() == MusicPlayer::Ended);
    CHECK(peak(d.outL, d.outL.size() - 4800, 4800) < 1.0e-4f);

    // loop region
    CHECK(m.open(a, false, 0.0, error, nullptr));
    m.setLoop(true, 0.2, 0.4);
    m.seek(0.2);
    sleepMs(150);
    m.play();
    d.clear();
    d.run(1.2);
    CHECK(m.state() == MusicPlayer::Playing);
    CHECK_MSG(m.positionSeconds() >= 0.19 && m.positionSeconds() <= 0.41, "loop position " + std::to_string(m.positionSeconds()));
    m.setLoop(false, 0.0, 0.0);

    m.pause();
    d.run(0.1);
    CHECK(m.state() == MusicPlayer::Paused);
    CHECK(peak(d.outL, d.outL.size() - 2400, 2400) < 1.0e-4f);
    m.stop();
    d.run(0.1);
    CHECK(m.state() == MusicPlayer::Stopped);
    CHECK_NEAR(m.positionSeconds(), 0.0, 0.02);
    CHECK(!m.open(tempFile("nope.mp3"), true, 0.0, error, nullptr));
}

BYBOBYLAB_TEST(music_equalizer_changes_playback) {
    const std::string path = tempFile("eqtone.wav");
    writeWav(path, sine(1000.0, 0.1f, 3.0, kSr), 48000, 24, 2);
    auto level = [&](bool enabled, float gainAt1k) {
        Engine engine;
        engine.prepareOffline(kSr);
        engine.setRig(kCleanRig);
        float gains[10] = {0};
        gains[5] = gainAt1k;
        engine.music().setEq(enabled, 0.0f, gains);
        std::string error;
        engine.music().open(path, true, 0.0, error, nullptr);
        sleepMs(150);
        Driver d(engine);
        d.run(1.0);
        return linToDb(rms(d.outL, 24000, 16000) / (0.1f / std::sqrt(2.0f)));
    };
    CHECK_NEAR(level(false, 12.0f), 0.0, 0.1);
    CHECK_NEAR(level(true, 12.0f), 12.0, 0.4);
    CHECK_NEAR(level(true, -12.0f), -12.0, 0.4);
    CHECK_NEAR(level(true, 0.0f), 0.0, 0.1);
}

BYBOBYLAB_TEST(practice_speed_keeps_pitch_or_follows_it) {
    const std::string path = tempFile("speed.wav");
    writeWav(path, sine(440.0, 0.3f, 4.0, kSr), 48000, 24, 2);
    auto run = [&](float rate, bool preserve, double& position) {
        Engine engine;
        engine.prepareOffline(kSr);
        engine.setRig(kCleanRig);
        engine.music().setSpeed(rate, preserve);
        std::string error;
        engine.music().open(path, true, 0.0, error, nullptr);
        sleepMs(150);
        Driver d(engine);
        d.run(2.0);
        position = engine.music().positionSeconds();
        std::vector<float> seg(d.outL.begin() + 40000, d.outL.begin() + 40000 + 32768);
        CHECK(rms(seg) > 0.1f);
        return dominantFrequency(seg, kSr);
    };
    double pos = 0.0;
    CHECK_NEAR(run(0.5f, true, pos), 440.0, 4.0);  // half speed, same pitch
    CHECK_NEAR(pos, 1.0, 0.1);
    CHECK_NEAR(run(1.25f, true, pos), 440.0, 4.0);
    CHECK_NEAR(pos, 2.5, 0.15);
    CHECK_NEAR(run(0.5f, false, pos), 220.0, 3.0);  // varispeed: pitch follows
    CHECK_NEAR(pos, 1.0, 0.1);
}

BYBOBYLAB_TEST(session_mixes_tracks_with_gain_pan_mute_solo) {
    const std::string a = tempFile("trackA.wav"), b = tempFile("trackB.wav");
    writeWav(a, sine(200.0, 0.2f, 2.0, kSr));
    writeWav(b, sine(1000.0, 0.2f, 2.0, kSr));
    Engine engine;
    engine.prepareOffline(kSr);
    engine.setRig(kCleanRig);
    const json session = {{"tracks", {{{"gain", 1.0}, {"pan", -1.0}, {"clips", {{{"file", a}, {"start", 0.0}}}}},
                                      {{"gain", 0.5}, {"pan", 1.0}, {"clips", {{{"file", b}, {"start", 0.5}, {"offset", 0.25}, {"length", 0.5}}}}}}}};
    const json loaded = json::parse(engine.loadSession(session.dump()));
    CHECK_MSG(loaded.value("ok", false), loaded.dump());
    CHECK_NEAR(loaded.value("lengthSeconds", 0.0), 2.0, 0.01);

    Driver d(engine);
    d.pauseEveryBlocks = 0;
    engine.sessionPlay();
    d.run(1.5);
    double st[6];
    engine.sessionState(st);
    CHECK(st[0] == 1.0);
    CHECK_NEAR(st[1], 1.5, 0.02);
    // track A hard left, at unity * sqrt(2) pan law; nothing of it on the right
    std::vector<float> l1(d.outL.begin() + 4800, d.outL.begin() + 4800 + 8192), r1(d.outR.begin() + 4800, d.outR.begin() + 4800 + 8192);
    CHECK_NEAR(magnitudeAt(l1, 200.0, kSr), 0.2 * 1.4142, 0.01);
    CHECK(magnitudeAt(r1, 200.0, kSr) < 0.002f);
    // track B only between 0.5 s and 1.0 s, hard right at half gain
    std::vector<float> r2(d.outR.begin() + 28800, d.outR.begin() + 28800 + 8192);
    CHECK_NEAR(magnitudeAt(r2, 1000.0, kSr), 0.2 * 0.5 * 1.4142, 0.01);
    CHECK(peak(d.outR, 1000, 20000) < 1.0e-3f);    // before the clip starts
    CHECK(peak(d.outR, 50000, 15000) < 1.0e-3f);   // after it ends

    float meters[Engine::kMeterCount];
    engine.readMeters(meters, Engine::kMeterCount);
    CHECK(meters[Engine::kTrackPeaks] > 0.2f);

    engine.sessionSeek(0.6);
    engine.sessionSetTrackMix(0, 1.0f, -1.0f, true, false);  // mute A
    d.clear();
    d.run(0.3);
    CHECK(peak(d.outL, 9600, 4000) < 1.0e-3f);
    engine.sessionSetTrackMix(0, 1.0f, 0.0f, false, true);  // solo A (centre)
    d.clear();
    d.run(0.2);
    std::vector<float> rs(d.outR.begin() + 1000, d.outR.begin() + 1000 + 8192);
    CHECK(magnitudeAt(rs, 1000.0, kSr) < 0.01f);
    CHECK(magnitudeAt(rs, 200.0, kSr) > 0.15f);

    engine.sessionStop();
    d.run(0.05);
    engine.sessionState(st);
    CHECK(st[0] == 0.0);

    // a missing file is reported but does not make the session unusable
    const json broken = {{"tracks", {{{"clips", {{{"file", tempFile("missing.wav")}}}}}}}};
    const json r = json::parse(engine.loadSession(broken.dump()));
    CHECK(r.value("ok", false));
    CHECK(!r.value("warnings", std::string()).empty());
}

BYBOBYLAB_TEST(recording_captures_di_and_processed_but_never_the_backing) {
    const std::string backing = tempFile("rec_backing.wav"), di = tempFile("take_di.wav"), wet = tempFile("take_wet.wav");
    writeWav(backing, sine(1000.0, 0.3f, 4.0, kSr));
    Engine engine;
    engine.prepareOffline(kSr);
    engine.setRig(R"({"slots":[{"type":"distortion"}],"amp":{"enabled":true,"model":3},"cab":{"enabled":true,"model":4}})");
    engine.setInputGainDb(6.0f);
    engine.setGuitarVolumeDb(-20.0f);  // monitor level must not change what is recorded
    const json session = {{"tracks", {{{"clips", {{{"file", backing}, {"start", 0.0}}}}}}}};
    CHECK(json::parse(engine.loadSession(session.dump())).value("ok", false));
    std::string error;
    CHECK(engine.music().open(backing, true, 0.0, error, nullptr));  // the music player is running as well

    Driver d(engine);
    d.input = [](int64_t i) { return 0.1f * std::sin(2.0f * kPiF * 147.0f * float(i) / float(kSr)); };
    d.run(0.2);
    const json started = json::parse(engine.recordStart(json({{"diPath", di}, {"processedPath", wet}, {"bitDepth", 32}, {"withTransport", true}}).dump()));
    CHECK_MSG(started.value("ok", false), started.dump());
    d.run(1.0);
    double st[6];
    engine.sessionState(st);
    CHECK(st[0] == 1.0 && st[2] == 2.0);
    CHECK_NEAR(st[4], 1.0, 0.03);
    const json result = json::parse(engine.recordStop());
    CHECK_MSG(result.value("ok", false), result.dump());
    CHECK_NEAR(result.value("seconds", 0.0), 1.0, 0.03);
    CHECK_NEAR(result.value("startSeconds", -1.0), 0.0, 1.0e-6);
    CHECK(result.value("droppedFrames", -1) == 0);
    d.run(0.05);
    engine.sessionState(st);
    CHECK(st[0] == 0.0 && st[2] == 0.0);

    auto diBuf = loadAudioFile(di, 0.0, error), wetBuf = loadAudioFile(wet, 0.0, error);
    CHECK(diBuf && wetBuf);
    if (!diBuf || !wetBuf) return;
    CHECK(diBuf->channels == 1 && wetBuf->channels == 2);
    CHECK(diBuf->frames == wetBuf->frames && diBuf->frames > 46000);
    std::vector<float> dseg(diBuf->data[0].begin() + 8000, diBuf->data[0].begin() + 8000 + 16384);
    std::vector<float> wseg(wetBuf->data[0].begin() + 8000, wetBuf->data[0].begin() + 8000 + 16384);
    CHECK_NEAR(magnitudeAt(dseg, 147.0, kSr), 0.2, 0.005);            // input * +6 dB, clean
    CHECK(magnitudeAt(dseg, 441.0, kSr) < 0.001f);                    // no distortion in the DI
    CHECK(magnitudeAt(wseg, 441.0, kSr) > 0.005f);                    // the processed take is distorted
    CHECK(rms(wseg) > 0.02f);                                         // and not attenuated by the -20 dB monitor level
    CHECK_MSG(magnitudeAt(dseg, 1000.0, kSr) < 1.0e-4f && magnitudeAt(wseg, 1000.0, kSr) < 2.0e-3f, "backing track leaked into the take");
}

BYBOBYLAB_TEST(count_in_delays_transport_and_capture) {
    const std::string di = tempFile("countin_di.wav");
    Engine engine;
    engine.prepareOffline(kSr);
    engine.setRig(kCleanRig);
    engine.setTempo(120.0f);
    engine.setMetronome(false, 4, 0.0f);
    Driver d(engine);
    d.pauseEveryBlocks = 8;
    d.run(0.05);
    CHECK(json::parse(engine.recordStart(json({{"diPath", di}, {"bitDepth", 24}, {"countInBeats", 4}}).dump())).value("ok", false));
    d.clear();
    d.run(1.0);  // 4 beats at 120 bpm = 2 s of count-in
    double st[6];
    engine.sessionState(st);
    CHECK(st[2] == 1.0 && st[0] == 0.0);
    CHECK_NEAR(st[3], 1.0, 0.03);
    CHECK(st[4] == 0.0);
    // clicks are audible during the count-in even though the metronome is off: two per second at 120 bpm
    std::vector<size_t> clicks;
    for (size_t i = 0; i < d.outL.size(); ++i)
        if (std::fabs(d.outL[i]) > 0.05f && (clicks.empty() || i - clicks.back() > 9600)) clicks.push_back(i);
    CHECK_MSG(clicks.size() == 2, "count-in clicks heard: " + std::to_string(clicks.size()));
    if (clicks.size() == 2) CHECK_NEAR(double(clicks[1] - clicks[0]), 24000.0, 4.0);
    d.run(1.5);
    engine.sessionState(st);
    CHECK(st[2] == 2.0 && st[0] == 1.0);
    CHECK_NEAR(st[1], 0.5, 0.02);
    CHECK_NEAR(st[4], 0.5, 0.02);
    const json result = json::parse(engine.recordStop());
    CHECK_NEAR(result.value("seconds", 0.0), 0.5, 0.02);
}

BYBOBYLAB_TEST(loop_recording_reports_takes_and_punch_limits_capture) {
    Engine engine;
    engine.prepareOffline(kSr);
    engine.setRig(kCleanRig);
    Driver d(engine);
    d.pauseEveryBlocks = 8;

    // loop between 1.0 s and 1.5 s, recording three passes
    engine.sessionSetLoop(true, 1.0, 1.5);
    engine.sessionSeek(1.0);
    d.run(0.02);
    const std::string loopDi = tempFile("loop_di.wav");
    CHECK(json::parse(engine.recordStart(json({{"diPath", loopDi}}).dump())).value("ok", false));
    d.run(1.7);
    json result = json::parse(engine.recordStop());
    CHECK_NEAR(result.value("startSeconds", 0.0), 1.0, 1.0e-3);
    CHECK_MSG(result["wraps"].size() == 3, result["wraps"].dump());
    if (result["wraps"].size() >= 2) {
        CHECK_NEAR(result["wraps"][0].get<double>(), 0.5, 1.0e-3);
        CHECK_NEAR(result["wraps"][1].get<double>(), 1.0, 1.0e-3);
    }
    engine.sessionSetLoop(false, 0.0, 0.0);

    // punch in at 0.5 s, out at 0.8 s
    engine.sessionSeek(0.0);
    d.run(0.02);
    const std::string punchDi = tempFile("punch_di.wav");
    CHECK(json::parse(engine.recordStart(json({{"diPath", punchDi}, {"punchIn", 0.5}, {"punchOut", 0.8}}).dump())).value("ok", false));
    d.run(1.2);
    result = json::parse(engine.recordStop());
    CHECK_NEAR(result.value("seconds", 0.0), 0.3, 1.0e-3);
    CHECK_NEAR(result.value("startSeconds", 0.0), 0.5, 1.0e-3);

    CHECK(!json::parse(engine.recordStop()).value("ok", true));  // nothing running
    CHECK(!json::parse(engine.recordStart("{}")).value("ok", true));  // no target
}

BYBOBYLAB_TEST(metronome_follows_tempo) {
    Engine engine;
    engine.prepareOffline(kSr);
    engine.setRig(kCleanRig);
    engine.setTempo(150.0f);
    engine.setMetronome(true, 4, 0.0f);
    Driver d(engine);
    d.pauseEveryBlocks = 0;
    d.run(2.0);
    std::vector<size_t> onsets;
    for (size_t i = 1; i < d.outL.size(); ++i)
        if (std::fabs(d.outL[i]) > 0.02f && (onsets.empty() || i - onsets.back() > 4800)) onsets.push_back(i);
    CHECK_MSG(onsets.size() == 5, "clicks in 2 s at 150 bpm: " + std::to_string(onsets.size()));
    if (onsets.size() >= 3) CHECK_NEAR(double(onsets[2] - onsets[1]), kSr * 60.0 / 150.0, 2.0);
    engine.setMetronome(false, 4, 0.0f);
    d.clear();
    d.run(1.0);
    CHECK(peak(d.outL, 4800, 40000) < 1.0e-4f);
}

BYBOBYLAB_TEST(master_output_is_limited_and_gain_controlled) {
    Engine engine;
    engine.prepareOffline(kSr);
    engine.setRig(kCleanRig);
    engine.setInputGainDb(24.0f);
    Driver d(engine);
    d.pauseEveryBlocks = 0;
    d.input = [](int64_t i) { return 0.9f * std::sin(2.0f * kPiF * 300.0f * float(i) / float(kSr)); };
    d.run(0.5);
    CHECK(peak(d.outL) <= 1.0f);
    CHECK(peak(d.outL, 12000, 8000) <= 0.9f);
    float meters[Engine::kMeterCount];
    engine.readMeters(meters, Engine::kMeterCount);
    CHECK(meters[Engine::kLimiterDb] < -6.0f);
    CHECK(meters[Engine::kMasterClip] == 1.0f);

    engine.setInputGainDb(0.0f);
    engine.setOutputGainDb(-80.0f);
    d.clear();
    d.run(0.5);
    CHECK(peak(d.outL, 12000, 8000) < 1.0e-4f);
    // output channel routing: swap left/right, then mono
    engine.setOutputGainDb(0.0f);
    engine.setOutputChannels(1, 1);
    d.clear();
    d.run(0.3);
    CHECK(peak(d.outL, 6000, 6000) < 1.0e-6f && peak(d.outR, 6000, 6000) > 0.5f);
}

BYBOBYLAB_TEST(loopback_latency_measurement) {
    Engine engine;
    engine.prepareOffline(kSr);
    engine.setRig(kCleanRig);
    // emulate a cable from output 1 back to input 1 with 7 ms of round-trip delay
    const int delay = 336, block = 128;
    std::vector<float> line(static_cast<size_t>(delay), 0.0f), in(static_cast<size_t>(block)), out(static_cast<size_t>(block) * 2);
    size_t w = 0;
    engine.startLatencyTest();
    CHECK(engine.latencyTestResultMs() == -1.0);
    for (int b = 0; b < 2000 && engine.latencyTestResultMs() == -1.0; ++b) {
        for (int i = 0; i < block; ++i) in[size_t(i)] = line[(w + size_t(i)) % line.size()];
        engine.audioCallback(in.data(), 1, out.data(), 2, block);
        for (int i = 0; i < block; ++i) line[(w + size_t(i)) % line.size()] = out[size_t(i) * 2];
        w = (w + size_t(block)) % line.size();
    }
    // a device delivers input and output of one callback together, so the modelled cable adds a whole number of blocks
    const double measured = engine.latencyTestResultMs();
    CHECK_MSG(measured > 6.5 && measured < 12.0, "measured " + std::to_string(measured) + " ms");

    engine.startLatencyTest();
    std::fill(in.begin(), in.end(), 0.0f);
    for (int b = 0; b < 1000 && engine.latencyTestResultMs() == -1.0; ++b) engine.audioCallback(in.data(), 1, out.data(), 2, block);
    CHECK(engine.latencyTestResultMs() == -2.0);  // no cable: reported as "no signal", never as a number
}

BYBOBYLAB_TEST(offline_render_and_reamp) {
    const std::string di = tempFile("reamp_di.wav"), mix = tempFile("mixdown.wav"), reamped = tempFile("reamped.wav");
    std::vector<float> g = guitarLike(2.0, kSr);
    writeWav(di, g, 48000, 24);
    Engine engine;
    const json session = {{"tracks", {{{"gain", 1.0}, {"clips", {{{"file", di}, {"start", 0.5}}}}}}}};
    json r = json::parse(engine.renderSession(session.dump(), mix, 44100, 16, 0.0, 0.0));
    CHECK_MSG(r.value("ok", false), r.dump());
    CHECK_NEAR(r.value("seconds", 0.0), 2.5, 0.01);
    CHECK(engine.offlineProgress() == 1.0f);
    std::string error;
    AudioFileInfo info;
    CHECK(probeAudioFile(mix, info, error));
    CHECK(info.sampleRate == 44100.0 && info.channels == 2);
    auto mixBuf = loadAudioFile(mix, 0.0, error);
    CHECK(mixBuf != nullptr);
    if (mixBuf) {
        CHECK(peak(mixBuf->data[0], 0, 20000) < 1.0e-3f);  // nothing before the clip starts at 0.5 s
        CHECK(rms(mixBuf->data[0], 30000, 20000) > 0.01f);
    }

    r = json::parse(engine.reamp(di, kHeavyRig, reamped, 24));
    CHECK_MSG(r.value("ok", false), r.dump());
    auto re = loadAudioFile(reamped, 0.0, error);
    CHECK(re != nullptr);
    if (re) {
        CHECK(re->channels == 2 && re->frames > int64_t(g.size()));
        CHECK(rms(re->data[0], 20000, 40000) > 0.02f);
        CHECK(allFinite(re->data[0]));
    }
    // a different rig gives a different result from the same DI
    const std::string reamped2 = tempFile("reamped2.wav");
    CHECK(json::parse(engine.reamp(di, R"({"slots":[],"amp":{"enabled":true,"model":0},"cab":{"enabled":true,"model":0}})", reamped2, 24)).value("ok", false));
    auto re2 = loadAudioFile(reamped2, 0.0, error);
    if (re && re2) {
        float diff = 0.0f;
        for (size_t i = 20000; i < 60000; ++i) diff = std::max(diff, std::fabs(re->data[0][i] - re2->data[0][i]));
        CHECK(diff > 0.02f);
    }
    CHECK(!json::parse(engine.reamp(tempFile("missing.wav"), kCleanRig, reamped, 24)).value("ok", true));
}

BYBOBYLAB_TEST(device_enumeration_is_well_formed) {
    Engine engine;
    const json d = json::parse(engine.listDevicesJson());
    CHECK(d["backends"].size() == 3);
    for (const json& b : d["backends"]) {
        std::printf("    backend %-12s %zu device(s)%s\n", b.value("name", "").c_str(), b["devices"].size(),
                    b.value("available", false) ? "" : "  (unavailable)");
        for (const json& dev : b["devices"])
            std::printf("      %s%s  in:%d out:%d  rates:%s  %s\n", dev.value("name", "").c_str(), dev.value("available", true) ? "" : " [unavailable]",
                        dev.value("inputChannels", 0), dev.value("outputChannels", 0), dev["sampleRates"].dump().c_str(),
                        dev.value("status", "").c_str());
    }
    const json s = json::parse(engine.statusJson());
    CHECK(s.value("state", "") == "stopped");
    CHECK(!json::parse(engine.openDevice(R"({"backend":"nope"})")).value("ok", true));
    CHECK(!json::parse(engine.openDevice(R"({"backend":"wasapi","outputId":"not-a-real-device-id"})")).value("ok", true));
}

BYBOBYLAB_TEST(real_output_device_opens_silently) {
    if (!std::getenv("BYBOBYLAB_TEST_DEVICES")) {
        std::printf("    skipped (set BYBOBYLAB_TEST_DEVICES=1 to open the default output device with the master gain at zero)\n");
        return;
    }
    Engine engine;
    engine.setOutputGainDb(-80.0f);
    engine.setRig(kCleanRig);
    // ASIO: open the first installed driver that initialises (silently, like the others)
    std::string asioConfig;
    const json devices = json::parse(engine.listDevicesJson());
    for (const json& b : devices["backends"])
        if (b.value("id", "") == "asio")
            for (const json& dev : b["devices"])
                if (asioConfig.empty() && dev.value("available", false))
                    asioConfig = json({{"backend", "asio"}, {"outputId", dev.value("id", "")}, {"inputId", dev.value("id", "")}}).dump();
    std::vector<std::string> configs = {R"({"backend":"wasapi","bufferFrames":256})", R"({"backend":"wasapi","exclusive":true,"sampleRate":48000,"bufferFrames":256})",
                                        R"({"backend":"dsound"})"};
    if (!asioConfig.empty()) configs.push_back(asioConfig);
    for (const std::string& cfgText : configs) {
        const char* cfg = cfgText.c_str();
        const json r = json::parse(engine.openDevice(cfg));
        CHECK_MSG(r.value("ok", false), std::string(cfg) + " -> " + r.dump());
        if (!r.value("ok", false)) continue;
        sleepMs(500);
        const json s = json::parse(engine.statusJson());
        std::printf("    %s\n", s.dump().c_str());
        CHECK(s.value("state", "") == "running");
        CHECK(s.value("callbackCount", 0) > 5);
        CHECK(s.value("sampleRate", 0.0) >= 44100.0);
        engine.closeDevice();
        CHECK(json::parse(engine.statusJson()).value("state", "") == "stopped");
    }
}

// Opens a named USB interface in and out (output silent, monitoring off) for a few seconds per backend and
// reports what arrives at its input. Run with BYBOBYLAB_TEST_INTERFACE=<part of the device name>, for example
//   set BYBOBYLAB_TEST_INTERFACE=Swissonic && bybobylab_tests real_interface
BYBOBYLAB_TEST(real_interface_input_opens) {
    const char* want = std::getenv("BYBOBYLAB_TEST_INTERFACE");
    if (!want || !*want) {
        std::printf("    skipped (set BYBOBYLAB_TEST_INTERFACE to part of the interface's name to open its input and output)\n");
        return;
    }
    Engine engine;
    engine.setOutputGainDb(-80.0f);
    engine.setMonitoring(false);
    engine.setRig(kCleanRig);
    const json devices = json::parse(engine.listDevicesJson());
    struct Try { std::string label, config; };
    std::vector<Try> tries;
    for (const json& b : devices["backends"]) {
        const std::string id = b.value("id", "");
        std::string in, out;
        for (const json& dev : b["devices"]) {
            if (dev.value("name", "").find(want) == std::string::npos || !dev.value("available", true)) continue;
            if (dev.value("inputChannels", 0) > 0 && in.empty()) in = dev.value("id", "");
            if (dev.value("outputChannels", 0) > 0 && out.empty()) out = dev.value("id", "");
        }
        if (in.empty() || out.empty()) continue;
        json base = {{"backend", id}, {"inputId", in}, {"outputId", out}};
        if (id == "wasapi") {
            json shared = base;
            tries.push_back({"WASAPI shared", shared.dump()});
            for (int rate : {48000, 44100}) {
                json ex = base;
                ex["exclusive"] = true;
                ex["sampleRate"] = rate;
                ex["bufferFrames"] = 128;
                tries.push_back({"WASAPI exclusive " + std::to_string(rate) + " / 128", ex.dump()});
            }
        } else {
            tries.push_back({b.value("name", id), base.dump()});
        }
    }
    CHECK_MSG(!tries.empty(), std::string("no backend offers both an input and an output named like \"") + want + "\"");
    for (const Try& t : tries) {
        const json r = json::parse(engine.openDevice(t.config));
        std::printf("    -- %s\n", t.label.c_str());
        if (!r.value("ok", false)) {
            std::printf("       could not open: %s\n", r.dump().c_str());
            continue;
        }
        float meters[Engine::kMeterCount];
        engine.readMeters(meters, Engine::kMeterCount);
        float peak = 0.0f, rawPeak = 0.0f, rms = 0.0f;
        double tuner[3] = {0, 0, 0};
        for (int i = 0; i < 30; ++i) {
            sleepMs(100);
            engine.readMeters(meters, Engine::kMeterCount);
            peak = std::max(peak, meters[Engine::kInputPeak]);
            rawPeak = std::max(rawPeak, meters[Engine::kRawInputPeak]);
            rms = std::max(rms, meters[Engine::kInputRms]);
            if (i >= 2) engine.tunerRead(tuner);
        }
        const json s = json::parse(engine.statusJson());
        const auto db = [](float v) { return v > 0.0f ? 20.0 * std::log10(double(v)) : -200.0; };
        std::printf("       running=%s  %s -> %s\n", s.value("state", "").c_str(), s.value("inputName", "").c_str(), s.value("outputName", "").c_str());
        std::printf("       rate %.0f Hz, buffer %d frames (%.2f ms), in %d ch, out %d ch, latency in %.2f / out %.2f ms, callbacks %d, dropouts %d\n",
                    s.value("sampleRate", 0.0), s.value("bufferFrames", 0), s.value("bufferMs", 0.0), s.value("inputChannels", 0),
                    s.value("outputChannels", 0), s.value("inputLatencyMs", -1.0), s.value("outputLatencyMs", -1.0),
                    s.value("callbackCount", 0), s.value("dropouts", 0));
        std::printf("       input over 3 s: peak %.1f dBFS (raw %.1f), loudest RMS %.1f dBFS; tuner: %.2f Hz, clarity %.2f, level %.1f dB\n",
                    db(peak), db(rawPeak), db(rms), tuner[0], tuner[1], tuner[2]);
        if (!s.value("note", "").empty()) std::printf("       note: %s\n", s.value("note", "").c_str());
        CHECK(s.value("state", "") == "running");
        CHECK(s.value("callbackCount", 0) > 5);
        CHECK(s.value("inputChannels", 0) >= 1);
        engine.closeDevice();
    }
}


// Listens to a named interface for BYBOBYLAB_TEST_LISTEN seconds (WASAPI exclusive 48 kHz, output silent),
// switching the guitar input between socket 1 and 2 every second, and prints the input level and the
// tuner's reading for each second. For checking a real guitar:
//   set BYBOBYLAB_TEST_INTERFACE=Swissonic && set BYBOBYLAB_TEST_LISTEN=20 && bybobylab_tests real_interface_listen
BYBOBYLAB_TEST(real_interface_listen) {
    const char* want = std::getenv("BYBOBYLAB_TEST_INTERFACE");
    const char* listen = std::getenv("BYBOBYLAB_TEST_LISTEN");
    if (!want || !*want || !listen) {
        std::printf("    skipped (set BYBOBYLAB_TEST_INTERFACE and BYBOBYLAB_TEST_LISTEN=<seconds>)\n");
        return;
    }
    const int seconds = std::max(2, std::atoi(listen));
    Engine engine;
    engine.setOutputGainDb(-80.0f);
    engine.setMonitoring(false);
    engine.setRig(kCleanRig);
    const json devices = json::parse(engine.listDevicesJson());
    std::string in, out;
    for (const json& b : devices["backends"]) {
        if (b.value("id", "") != "wasapi") continue;
        for (const json& dev : b["devices"]) {
            if (dev.value("name", "").find(want) == std::string::npos) continue;
            if (dev.value("inputChannels", 0) > 0 && in.empty()) in = dev.value("id", "");
            if (dev.value("outputChannels", 0) > 0 && out.empty()) out = dev.value("id", "");
        }
    }
    CHECK(!in.empty() && !out.empty());
    if (in.empty() || out.empty()) return;
    const json cfg = {{"backend", "wasapi"}, {"inputId", in}, {"outputId", out}, {"exclusive", true}, {"sampleRate", 48000}, {"bufferFrames", 128}};
    const json r = json::parse(engine.openDevice(cfg.dump()));
    CHECK_MSG(r.value("ok", false), r.dump());
    if (!r.value("ok", false)) return;
    const auto db = [](double v) { return v > 0.0 ? 20.0 * std::log10(v) : -200.0; };
    static const char* kNames[12] = {"C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"};
    float meters[Engine::kMeterCount];
    float best[2] = {0.0f, 0.0f};
    int pitched[2] = {0, 0};
    std::printf("    listening for %d s - socket 1 on even seconds, socket 2 on odd seconds\n", seconds);
    for (int sec = 0; sec < seconds; ++sec) {
        const int ch = sec % 2;
        engine.setInputChannel(ch);
        sleepMs(150);
        engine.readMeters(meters, Engine::kMeterCount);  // drop what was metered on the other socket
        float peak = 0.0f, rms = 0.0f;
        std::string notes;
        for (int step = 0; step < 17; ++step) {
            sleepMs(50);
            engine.readMeters(meters, Engine::kMeterCount);
            peak = std::max(peak, meters[Engine::kRawInputPeak]);
            rms = std::max(rms, meters[Engine::kInputRms]);
            if (step % 4 == 3) {
                double t[3] = {0, 0, 0};
                engine.tunerRead(t);
                char buf[64];
                if (t[0] > 0.0) {
                    const double midi = 69.0 + 12.0 * std::log2(t[0] / 440.0);
                    const int m = int(std::lround(midi));
                    std::snprintf(buf, sizeof buf, "  %s%d %.2f Hz %+.0f c (%.2f)", kNames[((m % 12) + 12) % 12], m / 12 - 1, t[0],
                                  100.0 * (midi - m), t[1]);
                    ++pitched[ch];
                } else {
                    std::snprintf(buf, sizeof buf, "  -");
                }
                notes += buf;
            }
        }
        best[ch] = std::max(best[ch], peak);
        std::printf("    %2d s  socket %d  peak %6.1f dBFS  rms %6.1f |%s\n", sec + 1, ch + 1, db(peak), db(rms), notes.c_str());
    }
    const json s = json::parse(engine.statusJson());
    std::printf("    socket 1: loudest peak %.1f dBFS, %d pitched readings; socket 2: loudest peak %.1f dBFS, %d pitched readings; dropouts %d\n",
                db(best[0]), pitched[0], db(best[1]), pitched[1], s.value("dropouts", 0));
    engine.closeDevice();
}
