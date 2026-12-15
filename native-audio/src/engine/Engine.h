// Byboby-lab - the audio engine.
//
// Signal paths (all independent until the master bus):
//
//   Guitar :  device input -> input gain -> [DI tap] -> rig (pedals -> amp -> cab -> pedals) -> [processed tap] -> guitar volume --+
//   Music  :  file -> decoder thread -> ring -> speed -> 10-band EQ -> volume ------------------------------------------------------+--> master gain -> safety limiter -> device output
//   Session:  clips -> per-track rig -> gain/pan/mute/solo -> sum -------------------------------------------------------------------+
//   Click  :  metronome / count-in (follows the drums' beats while they play) ----------------------------------------------------+
//   Drums  :  synthesized practice kit (DrumMachine) ------------------------------------------------------------------------------+
//   Looper :  rig output (before guitar volume) -> loop memory -> looper level -----------------------------------------------------+
//   Tuner  :  reads the last ~130 ms of the guitar input (after input gain) on the caller's thread; its mute silences only the
//             live guitar in the output
//
// The music and session paths never pass through the guitar rig. The recorder only ever sees the two
// guitar taps, so a backing track is never printed into a take.
//
// Threads: the device callback (real time), control threads (calls below), the music decoder thread and
// the recorder's writer thread. Control -> audio communication is lock-free: atomics for parameters,
// pointer exchange for rigs / sessions, a single-producer queue for transport commands.
#pragma once

#include <atomic>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "../core/Dsp.h"
#include "../core/Realtime.h"
#include "../dsp/Rig.h"
#include "../io/AudioBackend.h"
#include "../dsp/PitchDetector.h"
#include "DrumMachine.h"
#include "Looper.h"
#include "MusicPlayer.h"
#include "Recorder.h"
#include "Session.h"

namespace bybobylab {

/// Zero-latency brick-wall protection on the master bus.
struct SafetyLimiter {
    float env = 0.0f, release = 0.0005f, threshold = 0.891f;  // -1 dBFS
    float minGain = 1.0f;
    void prepare(double sampleRate) { release = 1.0f - std::exp(-1.0f / (0.08f * float(sampleRate))); }
    inline void process(float& l, float& r) {
        const float pk = std::max(std::fabs(l), std::fabs(r));
        env = pk > env ? pk : env + release * (pk - env);
        const float g = env > threshold ? threshold / env : 1.0f;
        if (g < minGain) minGain = g;
        l = clampv(l * g, -1.0f, 1.0f);
        r = clampv(r * g, -1.0f, 1.0f);
    }
};

class Engine final : public AudioCallback {
public:
    static constexpr int kMaxBlock = 2048;
    static constexpr int kMeterCount = 128;
    // meter slots
    enum Meter {
        kInputPeak, kInputRms, kInputClip, kRawInputPeak, kGuitarL, kGuitarR, kMusicL, kMusicR, kSessionL, kSessionR,
        kMasterL, kMasterR, kMasterClip, kLimiterDb, kCpuLoad, kDropouts, kAmpActivity, kDrums, kLooper,
        kSlotActivity = 32,  // 32 values
        kTrackPeaks = 64     // 64 values
    };

    Engine();
    ~Engine() override;

    // ---- description of everything the engine offers (effects, amps, cabinets, EQ bands, meter layout) ----
    std::string describeJson() const;

    // ---- devices ----
    std::string listDevicesJson();
    std::string openDevice(const std::string& configJson);
    void closeDevice();
    std::string statusJson();
    bool showAsioControlPanel();

    /// Configures the engine for a sample rate without a device (tests and offline use). Call audioCallback() manually.
    void prepareOffline(double sampleRate);

    // ---- AudioCallback ----
    void audioCallback(const float* input, int inputChannels, float* output, int outputChannels, int frames) override;
    void streamLost(const std::string& reason) override;

    // ---- global controls ----
    void setInputChannel(int channel) { inputChannel_.store(std::max(0, channel)); }
    void setOutputChannels(int left, int right) {
        outLeft_.store(std::max(0, left));
        outRight_.store(std::max(0, right));
    }
    void setInputGainDb(float db) { inputGain_.store(dbToLin(clampv(db, -60.0f, 36.0f))); }
    void setOutputGainDb(float db) { outputGain_.store(db <= -79.0f ? 0.0f : dbToLin(clampv(db, -80.0f, 12.0f))); }
    void setGuitarVolumeDb(float db) { guitarVolume_.store(db <= -79.0f ? 0.0f : dbToLin(clampv(db, -80.0f, 12.0f))); }
    void setMonitoring(bool on) { monitoring_.store(on); }
    void setTempo(float bpm) { bpm_.store(clampv(bpm, 30.0f, 300.0f)); }
    void setMetronome(bool on, int beatsPerBar, float volumeDb);
    int readMeters(float* out, int max);
    /// Log-spaced spectrum in dB. source: 0 = music path, 1 = master output.
    int spectrum(int source, float* out, int bands);

    // ---- guitar rig ----
    std::string setRig(const std::string& rigJson);
    void setSlotParam(int slot, int param, float value);
    void setSlotEnabled(int slot, bool on);
    void setAmpEnabled(bool on);
    void setAmpModel(int model);
    void setAmpParam(int param, float value);
    std::string setCabinet(const std::string& cabJson);

    // ---- music ----
    MusicPlayer& music() { return music_; }

    // ---- session transport ----
    std::string loadSession(const std::string& sessionJson);
    void sessionPlay();
    void sessionStop();
    void sessionSeek(double seconds);
    void sessionSetLoop(bool on, double startSeconds, double endSeconds);
    void sessionSetTrackMix(int track, float gain, float pan, bool mute, bool solo);
    /// out[0] playing, [1] position s, [2] record state (0 idle, 1 count-in, 2 recording), [3] count-in remaining s,
    /// [4] recorded s, [5] session length s
    void sessionState(double* out);

    // ---- recording ----
    std::string recordStart(const std::string& configJson);
    std::string recordStop();

    // ---- tuner ----
    /// Analyses the most recent guitar input (after the input gain) on the caller's thread.
    /// out[0] frequency in Hz (0 = no pitch), [1] clarity 0..1, [2] level in dBFS.
    void tunerRead(double* out);
    /// While on, the live guitar is silent in the output (recordings and the looper still receive it).
    void setTunerMute(bool on) { tunerMute_.store(on); }

    // ---- practice drums ----
    void drumsSet(bool on, int pattern, float volumeDb, bool fills);
    /// out[0] running, [1] pattern, [2] bar (0-based since start), [3] beat in bar, [4] beats per bar, [5] steps per beat
    void drumsState(double* out);

    // ---- looper ----
    /// Allocates the loop memory (blocking, about 46 MB at 48 kHz). Returns "" or an error.
    std::string looperEnable();
    /// One of Looper::Command.
    void looperCommand(int command);
    void looperSetLevelDb(float db) { looper_.level.store(db <= -79.0f ? 0.0f : dbToLin(clampv(db, -80.0f, 12.0f))); }
    void looperSetSync(bool on) { looper_.syncEnabled.store(on); }
    /// out[0] state (Looper::State, -1 = no memory yet), [1] position s, [2] length s, [3] undo state,
    /// [4] waiting (Looper::Waiting), [5] recorded s, [6] capacity s, [7] undo being applied
    void looperState(double* out);

    // ---- loopback latency measurement (requires a cable from an output to the selected input) ----
    void startLatencyTest();
    /// Milliseconds, -1 while running, -2 if no signal came back, -3 if never started.
    double latencyTestResultMs() const { return latencyResult_.load(); }

    // ---- offline work (safe to call while the device is running) ----
    std::string renderSession(const std::string& sessionJson, const std::string& outPath, int sampleRate, int bitDepth,
                              double startSeconds, double endSeconds);
    std::string reamp(const std::string& inputPath, const std::string& rigJson, const std::string& outPath, int bitDepth);
    std::string exportMp3(const std::string& inputPath, const std::string& mp3Path, int kbps);
    std::vector<float> computePeaks(const std::string& path, int buckets, std::string& error);
    std::string probeJson(const std::string& path);
    float offlineProgress() const { return offlineProgress_.load(); }
    void cancelOffline() { offlineCancel_.store(true); }

    double sampleRate() const { return sr_; }

private:
    enum CommandType { CmdPlay, CmdStop, CmdSeek, CmdRecArm, CmdRecDisarm, CmdLatencyTest, CmdLooper };
    struct Command {
        int type;
        int64_t a, b, c;
        int flag;
    };
    enum RecState { RecIdle = 0, RecCountIn = 1, RecActive = 2 };

    void prepare(double sampleRate);
    void processChunk(const float* in, int inCh, float* out, int outCh, int n);
    void handleCommands();
    void renderClick(float* dst, int n, int64_t clock, bool force, const DrumMachine::Events* drums);
    void post(const Command& c);
    void housekeeping();
    AudioBackend* backendFor(const std::string& id);
    ProcessContext context() const;
    ProcessContext liveRigContext() const;

    // ---- configuration (control threads) ----
    std::mutex configMutex_;  // serialises heavy operations: device open/close, rig/session builds, recording
    std::mutex stateMutex_;   // guards the live pointers below; held only briefly
    std::unique_ptr<AudioBackend> asio_, wasapi_, dsound_;
    AudioBackend* active_ = nullptr;
    DeviceConfig deviceConfig_;
    OpenedStream opened_;
    std::string lostReason_;
    std::atomic<bool> lost_{false};
    std::string rigJson_, sessionJson_;
    bool recStopsTransport_ = false;
    Rig* liveRig_ = nullptr;
    SessionData* liveSession_ = nullptr;
    AudioCache cache_;
    RetireQueue retired_;
    SpscQueue<Command> commands_{256};

    // ---- shared atomics ----
    std::atomic<bool> ready_{false};
    std::atomic<int> inputChannel_{0}, outLeft_{0}, outRight_{1};
    std::atomic<float> inputGain_{1.0f}, outputGain_{1.0f}, guitarVolume_{1.0f}, bpm_{120.0f};
    std::atomic<bool> monitoring_{true};
    std::atomic<bool> metroOn_{false};
    std::atomic<int> beatsPerBar_{4};
    std::atomic<float> metroGain_{0.5f};
    std::atomic<Rig*> pendingRig_{nullptr};
    std::atomic<SessionData*> pendingSession_{nullptr};
    std::atomic<bool> loopOn_{false};
    std::atomic<int64_t> loopStart_{0}, loopEnd_{0};
    std::atomic<bool> playingPub_{false};
    std::atomic<int64_t> posPub_{0}, sessionLengthPub_{0};
    std::atomic<int> recStatePub_{RecIdle};
    std::atomic<int64_t> countInPub_{0}, firstCapturePub_{-1};
    std::atomic<float> meters_[32];
    std::atomic<double> latencyResult_{-3.0};
    std::atomic<uint64_t> callbacks_{0};
    std::atomic<float> offlineProgress_{0.0f};
    std::atomic<bool> offlineCancel_{false};
    SpscQueue<int64_t> wraps_{256};

    // ---- audio thread state ----
    double sr_ = 48000.0;
    Rig* rig_ = nullptr;
    SessionData* session_ = nullptr;
    MusicPlayer music_;
    Recorder recorder_;
    bool recDiStereo_ = false;
    bool playing_ = false;
    int64_t pos_ = 0;
    int recState_ = RecIdle;
    bool recWithTransport_ = false;
    int64_t countInLeft_ = 0, countInTotal_ = 0, punchIn_ = -1, punchOut_ = -1, firstCapture_ = -1;
    int64_t freeClock_ = 0;
    float inGain_ = 1.0f, outGain_ = 1.0f, gtrVol_ = 1.0f, monitor_ = 1.0f, rigFade_ = 1.0f;
    SafetyLimiter limiter_;
    float clickEnv_ = 0.0f, clickPhase_ = 0.0f, clickInc_ = 0.0f, clickDecay_ = 0.999f;
    int latencyState_ = 0;
    int64_t latencyCounter_ = 0;
    float latencyFloor_ = 0.0f;
    int64_t lastCallbackTicks_ = 0, clockStartTicks_ = 0;
    double audioSeconds_ = 0.0, windowStartAudio_ = 0.0, windowMinLag_ = 1.0e9, prevWindowMinLag_ = 1.0e9;
    double ticksPerSecond_ = 1.0;
    float cpuSmooth_ = 0.0f;
    std::vector<float> gIn_, gIn0_, gIn2_, gL_, gR_, mL_, mR_, sL_, sR_, click_;
    std::mutex offlineMutex_;
    std::vector<float> masterRecent_;
    std::atomic<uint32_t> masterRecentPos_{0};

    // ---- tuner, drums, looper ----
    static constexpr uint32_t kInputRecent = 32768;  // power of two, > PitchDetector::windowFor(192 kHz)
    std::vector<float> inputRecent_;
    std::atomic<uint32_t> inputRecentPos_{0};
    std::atomic<bool> tunerMute_{false};
    std::mutex tunerMutex_;
    PitchDetector pitch_;
    std::vector<float> tunerScratch_;
    uint32_t tunerLastPos_ = 0;
    int tunerStale_ = 0;
    DrumMachine drums_;
    Looper looper_;
    std::atomic<LoopMemory*> pendingLoopMemory_{nullptr};
    LoopMemory* liveLoopMemory_ = nullptr;  // control side: the memory the looper has or is about to get
    std::mutex postMutex_;                  // commands_ has one consumer but several producer threads
    std::vector<float> dL_, dR_, lL_, lR_;
};

}  // namespace bybobylab
