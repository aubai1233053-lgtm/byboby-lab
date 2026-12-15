#include "Engine.h"

#include <windows.h>

#include <chrono>
#include <thread>

#include "../core/Fft.h"

namespace bybobylab {

using nlohmann::json;

namespace {

int64_t ticksNow() {
    LARGE_INTEGER t;
    QueryPerformanceCounter(&t);
    return t.QuadPart;
}

json paramsToJson(const std::vector<ParamDesc>& params) {
    json arr = json::array();
    for (const ParamDesc& p : params) {
        json j = {{"id", p.id}, {"name", p.name}, {"min", p.min}, {"max", p.max}, {"def", p.def}, {"unit", p.unit}, {"skew", p.skew}};
        j["kind"] = p.kind == ParamKind::Toggle ? "toggle" : (p.kind == ParamKind::Choice ? "choice" : "knob");
        j["choices"] = p.choices;
        arr.push_back(j);
    }
    return arr;
}

json deviceToJson(const BackendDevice& d) {
    return {{"backend", d.backend},
            {"id", d.id},
            {"name", d.name},
            {"isInput", d.isInput},
            {"isOutput", d.isOutput},
            {"isDefaultInput", d.isDefaultInput},
            {"isDefaultOutput", d.isDefaultOutput},
            {"available", d.available},
            {"status", d.status},
            {"inputChannels", d.inputChannels},
            {"outputChannels", d.outputChannels},
            {"inputChannelNames", d.inputChannelNames},
            {"outputChannelNames", d.outputChannelNames},
            {"sampleRates", d.sampleRates},
            {"defaultSampleRate", d.defaultSampleRate},
            {"minBuffer", d.minBuffer},
            {"maxBuffer", d.maxBuffer},
            {"preferredBuffer", d.preferredBuffer},
            {"bufferSizes", d.bufferSizes}};
}

std::string fail(const std::string& message) { return json({{"ok", false}, {"error", message}}).dump(); }

}  // namespace

// ------------------------------------------------------------------------------------------------
Engine::Engine() {
    for (auto* v : {&gIn_, &gIn0_, &gIn2_, &gL_, &gR_, &mL_, &mR_, &sL_, &sR_, &click_, &dL_, &dR_, &lL_, &lR_}) v->assign(size_t(kMaxBlock), 0.0f);
    inputRecent_.assign(kInputRecent, 0.0f);
    masterRecent_.assign(MusicPlayer::kSpectrumSize, 0.0f);
    for (auto& m : meters_) m.store(0.0f);
    LARGE_INTEGER f;
    QueryPerformanceFrequency(&f);
    ticksPerSecond_ = double(f.QuadPart);
    prepare(48000.0);
}

Engine::~Engine() {
    closeDevice();
    ready_.store(false);
    delete pendingRig_.exchange(nullptr);
    delete pendingSession_.exchange(nullptr);
    delete rig_;
    delete session_;
    delete pendingLoopMemory_.exchange(nullptr);
    delete looper_.adopt(nullptr);
    retired_.drain();
}

ProcessContext Engine::context() const {
    ProcessContext c;
    c.sampleRate = sr_;
    c.maxBlock = kMaxBlock;
    c.bpm = &bpm_;
    return c;
}

ProcessContext Engine::liveRigContext() const {
    ProcessContext c = context();
    c.plugins = true;  // only the live guitar rig runs hosted plugins
    return c;
}

/// Rebuilds everything that depends on the sample rate. Only called while no audio callback is processing.
void Engine::prepare(double sampleRate) {
    std::lock_guard<std::mutex> state(stateMutex_);
    const double ratio = sampleRate / sr_;
    sr_ = sampleRate;
    delete pendingRig_.exchange(nullptr);
    delete pendingSession_.exchange(nullptr);
    delete rig_;
    delete session_;
    rig_ = liveRig_ = nullptr;
    session_ = liveSession_ = nullptr;
    retired_.drain();

    std::string ignored;
    if (!rigJson_.empty()) {
        const json j = json::parse(rigJson_, nullptr, false);
        if (!j.is_discarded()) rig_ = liveRig_ = Rig::build(j, liveRigContext(), &retired_, ignored).release();
    }
    if (!sessionJson_.empty()) {
        const json j = json::parse(sessionJson_, nullptr, false);
        if (!j.is_discarded()) session_ = liveSession_ = SessionData::build(j, context(), &retired_, cache_, ignored).release();
    }
    sessionLengthPub_.store(session_ ? session_->lengthFrames() : 0);
    pos_ = int64_t(double(pos_) * ratio);
    loopStart_.store(int64_t(double(loopStart_.load()) * ratio));
    loopEnd_.store(int64_t(double(loopEnd_.load()) * ratio));
    posPub_.store(pos_);

    music_.prepare(sampleRate);
    drums_.prepare(sampleRate);
    if (LoopMemory* p = pendingLoopMemory_.exchange(nullptr)) delete looper_.adopt(p);
    if (looper_.memory() && looper_.memory()->sampleRate != sampleRate) {
        LoopMemory* fresh = nullptr;
        try {
            fresh = new LoopMemory(sampleRate, Looper::kMaxSeconds);
        } catch (...) {
            fresh = nullptr;  // looperEnable() reports the problem when the looper is next used
        }
        delete looper_.adopt(fresh);
    }
    liveLoopMemory_ = looper_.memory();
    looper_.prepare(sampleRate);
    limiter_.prepare(sampleRate);
    limiter_.env = 0.0f;
    clickDecay_ = std::exp(-1.0f / (0.014f * float(sampleRate)));
    clickEnv_ = 0.0f;
    recState_ = RecIdle;
    recStatePub_.store(RecIdle);
    latencyState_ = 0;
    rigFade_ = 0.0f;
    inGain_ = inputGain_.load();
    outGain_ = outputGain_.load();
    gtrVol_ = guitarVolume_.load();
    lastCallbackTicks_ = 0;
    cpuSmooth_ = 0.0f;
}

void Engine::prepareOffline(double sampleRate) {
    std::lock_guard<std::mutex> lk(configMutex_);
    ready_.store(false);
    prepare(sampleRate);
    ready_.store(true, std::memory_order_release);
}

// ------------------------------------------------------------------------------------------------
// description
std::string Engine::describeJson() const {
    json root;
    root["version"] = "1.0.0";
    root["asioCompiled"] = asioSupportCompiled();
    root["maxSlots"] = Rig::kMaxSlots;
    root["maxTracks"] = SessionData::kMaxTracks;
    json effects = json::array();
    for (const EffectDesc& d : effectCatalog())
        effects.push_back({{"type", d.type}, {"name", d.name}, {"category", d.category}, {"color", d.color}, {"summary", d.summary},
                           {"params", paramsToJson(d.params)}});
    root["effects"] = effects;
    json models = json::array();
    for (const AmpModelDesc& m : Amp::models()) models.push_back({{"id", m.id}, {"name", m.name}, {"category", m.category}, {"summary", m.summary}});
    root["amp"] = {{"models", models}, {"params", paramsToJson(Amp::paramDescs())}};
    json cabs = json::array();
    for (const CabModelDesc& c : cabinetModels()) cabs.push_back({{"id", c.id}, {"name", c.name}, {"speakers", c.speakers}, {"summary", c.summary}});
    root["cabinet"] = {{"models", cabs}, {"microphones", microphoneTypes()}};
    json eq = json::array();
    for (float f : MusicPlayer::kEqFrequencies) eq.push_back(f);
    root["eqFrequencies"] = eq;
    json drums = json::array();
    for (const DrumPattern& p : drumPatterns())
        drums.push_back({{"id", p.id}, {"name", p.name}, {"summary", p.summary}, {"beatsPerBar", p.beatsPerBar}, {"stepsPerBeat", p.stepsPerBeat}});
    root["drums"] = drums;
    root["looperSeconds"] = Looper::kMaxSeconds;
    root["meters"] = {{"count", kMeterCount}, {"inputPeak", kInputPeak}, {"inputRms", kInputRms}, {"inputClip", kInputClip},
                      {"rawInputPeak", kRawInputPeak}, {"guitarL", kGuitarL}, {"guitarR", kGuitarR}, {"musicL", kMusicL},
                      {"musicR", kMusicR}, {"sessionL", kSessionL}, {"sessionR", kSessionR}, {"masterL", kMasterL},
                      {"masterR", kMasterR}, {"masterClip", kMasterClip}, {"limiterDb", kLimiterDb}, {"cpuLoad", kCpuLoad},
                      {"dropouts", kDropouts}, {"ampActivity", kAmpActivity}, {"drums", kDrums}, {"looper", kLooper}, {"slotActivity", kSlotActivity}, {"trackPeaks", kTrackPeaks}};
    return root.dump();
}

// ------------------------------------------------------------------------------------------------
// devices
AudioBackend* Engine::backendFor(const std::string& id) {
    if (id == "asio") {
        if (!asio_) asio_ = createAsioBackend();
        return asio_.get();
    }
    if (id == "dsound") {
        if (!dsound_) dsound_ = createDirectSoundBackend();
        return dsound_.get();
    }
    if (id == "wasapi") {
        if (!wasapi_) wasapi_ = createWasapiBackend();
        return wasapi_.get();
    }
    return nullptr;
}

std::string Engine::listDevicesJson() {
    std::lock_guard<std::mutex> lk(configMutex_);
    json backends = json::array();
    static const char* ids[3] = {"asio", "wasapi", "dsound"};
    static const char* names[3] = {"ASIO", "WASAPI", "DirectSound"};
    for (int i = 0; i < 3; ++i) {
        json b = {{"id", ids[i]}, {"name", names[i]}};
        AudioBackend* backend = backendFor(ids[i]);
        json devices = json::array();
        std::string error;
        if (!backend) {
            b["available"] = false;
            b["error"] = "This build of Byboby-lab does not include ASIO support (ASIO SDK was not present at build time)";
        } else {
            for (const BackendDevice& d : backend->enumerate(error)) devices.push_back(deviceToJson(d));
            b["available"] = error.empty();
            b["error"] = error;
        }
        b["devices"] = devices;
        backends.push_back(b);
    }
    return json({{"backends", backends}, {"asioCompiled", asioSupportCompiled()}}).dump();
}

std::string Engine::openDevice(const std::string& configJson) {
    const json j = json::parse(configJson, nullptr, false);
    if (!j.is_object()) return fail("Invalid device configuration");
    DeviceConfig cfg;
    cfg.backend = j.value("backend", std::string("wasapi"));
    cfg.inputId = j.value("inputId", std::string());
    cfg.outputId = j.value("outputId", std::string());
    cfg.exclusive = j.value("exclusive", false);
    cfg.sharedOutput = j.value("sharedOutput", false);
    cfg.sampleRate = j.value("sampleRate", 0);
    cfg.bufferFrames = j.value("bufferFrames", 0);

    closeDevice();
    std::lock_guard<std::mutex> lk(configMutex_);
    AudioBackend* backend = backendFor(cfg.backend);
    if (!backend) return fail(cfg.backend == "asio" ? "This build of Byboby-lab does not include ASIO support" : "Unknown audio backend: " + cfg.backend);

    ready_.store(false);
    lost_.store(false);
    OpenedStream opened;
    std::string error;
    if (!backend->open(cfg, this, opened, error)) return fail(error.empty() ? "The audio device could not be opened" : error);
    if (opened.outputChannels <= 0) {
        backend->close();
        return fail("The audio device reports no output channels");
    }
    if (!(opened.sampleRate >= 8000.0 && opened.sampleRate <= 768000.0)) {
        backend->close();
        return fail("The audio driver reports an invalid sample rate (" + std::to_string(opened.sampleRate) + " Hz)");
    }
    // The stream is running but the callback only writes silence until ready_ is set.
    {
        std::lock_guard<std::mutex> state(stateMutex_);  // statusJson() reads these from other threads
        active_ = backend;
        opened_ = opened;
        deviceConfig_ = cfg;
        lostReason_.clear();
    }
    prepare(opened.sampleRate);
    callbacks_.store(0);
    for (auto& m : meters_) m.store(0.0f);
    ready_.store(true, std::memory_order_release);
    return json({{"ok", true}}).dump();
}

void Engine::closeDevice() {
    std::lock_guard<std::mutex> lk(configMutex_);
    if (!active_) return;
    ready_.store(false);
    active_->close();  // joins the audio thread: nothing below can race with the callback
    {
        std::lock_guard<std::mutex> state(stateMutex_);
        active_ = nullptr;
    }
    if (recorder_.isOpen()) recorder_.stop();  // keep whatever was captured
    recState_ = RecIdle;
    recStatePub_.store(RecIdle);
    playing_ = false;
    playingPub_.store(false);
    lost_.store(false);
}

void Engine::streamLost(const std::string& reason) {
    lost_.store(true);
    if (stateMutex_.try_lock()) {
        lostReason_ = reason;
        stateMutex_.unlock();
    }
}

bool Engine::showAsioControlPanel() {
    std::lock_guard<std::mutex> lk(configMutex_);
    return active_ && active_->showControlPanel();
}

std::string Engine::statusJson() {
    json s;
    std::lock_guard<std::mutex> state(stateMutex_);
    const bool open = active_ != nullptr && active_->isOpen();
    s["state"] = !open ? "stopped" : (lost_.load() ? "lost" : "running");
    s["backend"] = deviceConfig_.backend;
    s["exclusive"] = deviceConfig_.exclusive;
    s["sharedOutput"] = deviceConfig_.sharedOutput;
    s["inputId"] = deviceConfig_.inputId;
    s["outputId"] = deviceConfig_.outputId;
    s["asioCompiled"] = asioSupportCompiled();
    s["lostReason"] = lostReason_;
    s["callbackCount"] = callbacks_.load();
    s["cpuLoad"] = meters_[kCpuLoad].load();
    s["dropouts"] = int(meters_[kDropouts].load());
    if (open) {
        const double bufferMs = 1000.0 * double(opened_.bufferFrames) / std::max(1.0, opened_.sampleRate);
        s["inputName"] = opened_.inputName;
        s["outputName"] = opened_.outputName;
        s["sampleRate"] = opened_.sampleRate;
        s["bufferFrames"] = opened_.bufferFrames;
        s["bufferMs"] = bufferMs;
        s["inputChannels"] = opened_.inputChannels;
        s["outputChannels"] = opened_.outputChannels;
        s["inputChannelNames"] = opened_.inputChannelNames;
        s["outputChannelNames"] = opened_.outputChannelNames;
        s["inputLatencyMs"] = opened_.inputLatencyMs;
        s["outputLatencyMs"] = opened_.outputLatencyMs;
        s["latencyReported"] = opened_.inputLatencyMs >= 0.0 || opened_.outputLatencyMs >= 0.0;
        s["note"] = opened_.note;
    }
    return s.dump();
}

// ------------------------------------------------------------------------------------------------
// controls
void Engine::setMetronome(bool on, int beatsPerBar, float volumeDb) {
    beatsPerBar_.store(clampv(beatsPerBar, 1, 16));
    metroGain_.store(dbToLin(clampv(volumeDb, -40.0f, 6.0f)));
    metroOn_.store(on);
}

void Engine::post(const Command& c) {
    std::lock_guard<std::mutex> lk(postMutex_);
    commands_.push(c);
}

void Engine::housekeeping() { retired_.drain(); }

int Engine::readMeters(float* out, int max) {
    const int n = std::min(max, int(kMeterCount));
    for (int i = 0; i < n; ++i) out[i] = 0.0f;
    auto take = [&](int idx) {
        if (idx < n) out[idx] = meters_[idx].exchange(0.0f, std::memory_order_relaxed);
    };
    for (int idx : {int(kInputPeak), int(kInputClip), int(kRawInputPeak), int(kGuitarL), int(kGuitarR), int(kSessionL), int(kSessionR),
                    int(kMasterL), int(kMasterR), int(kMasterClip), int(kDrums), int(kLooper)})
        take(idx);
    for (int idx : {int(kInputRms), int(kLimiterDb), int(kCpuLoad), int(kDropouts)})
        if (idx < n) out[idx] = meters_[idx].load(std::memory_order_relaxed);
    if (kMusicL < n) out[kMusicL] = music_.peakL.exchange(0.0f, std::memory_order_relaxed);
    if (kMusicR < n) out[kMusicR] = music_.peakR.exchange(0.0f, std::memory_order_relaxed);

    if (stateMutex_.try_lock()) {
        if (liveRig_) {
            if (kAmpActivity < n) out[kAmpActivity] = liveRig_->ampActivity.exchange(0.0f, std::memory_order_relaxed);
            for (int i = 0; i < liveRig_->slotCount() && kSlotActivity + i < n && i < 32; ++i)
                out[kSlotActivity + i] = liveRig_->slot(i).activity.exchange(0.0f, std::memory_order_relaxed);
        }
        if (liveSession_) {
            for (int i = 0; i < liveSession_->trackCount() && kTrackPeaks + i < n; ++i)
                out[kTrackPeaks + i] = liveSession_->track(i).peak.exchange(0.0f, std::memory_order_relaxed);
        }
        housekeeping();
        stateMutex_.unlock();
    }
    return n;
}

int Engine::spectrum(int source, float* out, int bands) {
    constexpr int N = 2048;
    static thread_local Fft fft(N);
    static thread_local std::vector<float> re(N), im(N);
    if (source == 0) {
        music_.copyRecent(re.data(), N);
    } else {
        const uint32_t w = masterRecentPos_.load(std::memory_order_relaxed);
        for (int i = 0; i < N; ++i) re[size_t(i)] = masterRecent_[(w - uint32_t(N) + uint32_t(i)) & (MusicPlayer::kSpectrumSize - 1)];
    }
    for (int i = 0; i < N; ++i) {
        re[size_t(i)] *= 0.5f - 0.5f * std::cos(kTwoPiF * float(i) / float(N - 1));
        im[size_t(i)] = 0.0f;
    }
    fft.forward(re.data(), im.data());
    const double lo = 30.0, hi = std::min(18000.0, sr_ * 0.45);
    for (int b = 0; b < bands; ++b) {
        const double f0 = lo * std::pow(hi / lo, double(b) / bands), f1 = lo * std::pow(hi / lo, double(b + 1) / bands);
        int k0 = int(f0 * N / sr_), k1 = int(f1 * N / sr_);
        k0 = clampv(k0, 1, N / 2 - 1);
        k1 = clampv(std::max(k1, k0 + 1), 2, N / 2);
        float peak = 0.0f;
        for (int k = k0; k < k1; ++k) peak = std::max(peak, re[size_t(k)] * re[size_t(k)] + im[size_t(k)] * im[size_t(k)]);
        out[b] = clampv(10.0f * std::log10(peak / float(N / 4) / float(N / 4) + 1.0e-12f), -100.0f, 6.0f);
    }
    return bands;
}

// ------------------------------------------------------------------------------------------------
// guitar rig
std::string Engine::setRig(const std::string& rigJson) {
    const json j = json::parse(rigJson, nullptr, false);
    if (j.is_discarded()) return "The rig description is not valid JSON";
    std::lock_guard<std::mutex> lk(configMutex_);
    std::string warning;
    std::unique_ptr<Rig> rig = Rig::build(j, liveRigContext(), &retired_, warning);
    if (!rig) return warning.empty() ? "The rig could not be built" : warning;
    rigJson_ = rigJson;
    std::lock_guard<std::mutex> state(stateMutex_);
    Rig* fresh = rig.release();
    if (ready_.load()) {
        delete pendingRig_.exchange(fresh);  // a rig the audio thread never picked up is still ours
    } else {
        delete rig_;
        rig_ = fresh;
    }
    liveRig_ = fresh;
    return warning;
}

void Engine::setSlotParam(int slot, int param, float value) {
    std::lock_guard<std::mutex> state(stateMutex_);
    if (liveRig_) liveRig_->setSlotParam(slot, param, value);
}
void Engine::setSlotEnabled(int slot, bool on) {
    std::lock_guard<std::mutex> state(stateMutex_);
    if (liveRig_) liveRig_->setSlotEnabled(slot, on);
}
void Engine::setAmpEnabled(bool on) {
    std::lock_guard<std::mutex> state(stateMutex_);
    if (liveRig_) liveRig_->ampEnabled.store(on);
}
void Engine::setAmpModel(int model) {
    std::lock_guard<std::mutex> state(stateMutex_);
    if (liveRig_) liveRig_->amp.model.store(clampv(model, 0, Amp::kNumModels - 1));
}
void Engine::setAmpParam(int param, float value) {
    std::lock_guard<std::mutex> state(stateMutex_);
    if (!liveRig_ || param < 0 || param >= Amp::kNumParams || !std::isfinite(value)) return;
    const ParamDesc& d = Amp::paramDescs()[size_t(param)];
    liveRig_->amp.params[param].store(clampv(value, d.min, d.max));
}
std::string Engine::setCabinet(const std::string& cabJson) {
    const json j = json::parse(cabJson, nullptr, false);
    if (!j.is_object()) return "The cabinet description is not valid JSON";
    std::lock_guard<std::mutex> lk(configMutex_);  // liveRig_ cannot be replaced or destroyed while this is held
    return liveRig_ ? liveRig_->setCabinet(j) : std::string("No rig is loaded");
}

// ------------------------------------------------------------------------------------------------
// session
std::string Engine::loadSession(const std::string& sessionJson) {
    const json j = json::parse(sessionJson, nullptr, false);
    if (!j.is_object()) return fail("The session description is not valid JSON");
    std::lock_guard<std::mutex> lk(configMutex_);
    std::string warnings;
    std::unique_ptr<SessionData> built = SessionData::build(j, context(), &retired_, cache_, warnings);
    if (!built) return fail(warnings.empty() ? "The session could not be built" : warnings);
    sessionJson_ = sessionJson;
    const int64_t length = built->lengthFrames();
    {
        std::lock_guard<std::mutex> state(stateMutex_);
        SessionData* fresh = built.release();
        if (ready_.load()) {
            delete pendingSession_.exchange(fresh);
        } else {
            delete session_;
            session_ = fresh;
        }
        liveSession_ = fresh;
    }
    sessionLengthPub_.store(length);
    return json({{"ok", true}, {"warnings", warnings}, {"lengthSeconds", double(length) / sr_}}).dump();
}

void Engine::sessionPlay() { post({CmdPlay, 0, 0, 0, 0}); }
void Engine::sessionStop() { post({CmdStop, 0, 0, 0, 0}); }
void Engine::sessionSeek(double seconds) {
    const int64_t frame = std::max<int64_t>(0, int64_t(seconds * sr_));
    post({CmdSeek, frame, 0, 0, 0});
    if (!ready_.load() || callbacks_.load() == 0) posPub_.store(frame);
}
void Engine::sessionSetLoop(bool on, double startSeconds, double endSeconds) {
    loopStart_.store(std::max<int64_t>(0, int64_t(startSeconds * sr_)));
    loopEnd_.store(std::max<int64_t>(0, int64_t(endSeconds * sr_)));
    loopOn_.store(on && endSeconds > startSeconds + 0.02);
}
void Engine::sessionSetTrackMix(int track, float gain, float pan, bool mute, bool solo) {
    std::lock_guard<std::mutex> state(stateMutex_);
    if (!liveSession_ || track < 0 || track >= liveSession_->trackCount()) return;
    SessionData::Track& t = liveSession_->track(track);
    t.gain.store(clampv(gain, 0.0f, 4.0f));
    t.pan.store(clampv(pan, -1.0f, 1.0f));
    t.mute.store(mute);
    t.solo.store(solo);
}
void Engine::sessionState(double* out) {
    out[0] = playingPub_.load() ? 1.0 : 0.0;
    out[1] = double(posPub_.load()) / sr_;
    out[2] = double(recStatePub_.load());
    out[3] = double(countInPub_.load()) / sr_;
    out[4] = double(recorder_.isOpen() ? recorder_.framesCaptured() : 0) / sr_;
    out[5] = double(sessionLengthPub_.load()) / sr_;
}

// ------------------------------------------------------------------------------------------------
// recording
std::string Engine::recordStart(const std::string& configJson) {
    const json j = json::parse(configJson, nullptr, false);
    if (!j.is_object()) return fail("Invalid recording configuration");
    std::lock_guard<std::mutex> lk(configMutex_);
    if (!ready_.load()) return fail("The audio engine is not running. Open an audio device first.");
    if (lost_.load()) return fail("The audio device is disconnected.");
    RecordConfig rc;
    rc.diPath = j.value("diPath", std::string());
    rc.processedPath = j.value("processedPath", std::string());
    rc.bitDepth = j.value("bitDepth", 24);
    rc.diStereo = j.value("diStereo", false) && opened_.inputChannels >= 2;
    rc.sampleRate = int(sr_ + 0.5);
    if (!rc.diPath.empty() && active_ && opened_.inputChannels == 0)
        return fail("No input device is open. Select the interface input in the audio settings before recording.");
    std::string error;
    if (!recorder_.start(rc, error)) return fail(error);
    recDiStereo_ = rc.diStereo;
    int64_t ignored;
    while (wraps_.pop(ignored)) {}
    firstCapturePub_.store(-1);

    const double beatFrames = sr_ * 60.0 / double(bpm_.load());
    const int64_t countIn = int64_t(std::max(0, j.value("countInBeats", 0)) * beatFrames);
    const double punchIn = j.value("punchIn", -1.0), punchOut = j.value("punchOut", -1.0);
    const bool withTransport = j.value("withTransport", true);
    recStopsTransport_ = withTransport;
    post({CmdRecArm, countIn, punchIn >= 0.0 ? int64_t(punchIn * sr_) : -1, punchOut > 0.0 ? int64_t(punchOut * sr_) : -1,
          withTransport ? 1 : 0});
    return json({{"ok", true}, {"diStereo", rc.diStereo}, {"sampleRate", rc.sampleRate}}).dump();
}

std::string Engine::recordStop() {
    std::lock_guard<std::mutex> lk(configMutex_);
    if (!recorder_.isOpen()) return fail("No recording is in progress");
    post({CmdRecDisarm, 0, 0, 0, recStopsTransport_ ? 1 : 0});
    // wait for the audio thread to stop feeding the recorder (it publishes its state once per callback)
    const uint64_t startCallbacks = callbacks_.load();
    for (int i = 0; i < 100; ++i) {
        if (recStatePub_.load() == RecIdle && callbacks_.load() != startCallbacks) break;
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }
    if (recStatePub_.load() != RecIdle) {  // the stream is not running any more: nobody else touches this state
        recState_ = RecIdle;
        recStatePub_.store(RecIdle);
    }
    const RecordResult r = recorder_.stop();
    json wraps = json::array();
    int64_t w;
    while (wraps_.pop(w)) wraps.push_back(double(w) / sr_);
    const bool reported = opened_.inputLatencyMs >= 0.0 && opened_.outputLatencyMs >= 0.0;
    const double latency = reported ? (opened_.inputLatencyMs + opened_.outputLatencyMs) / 1000.0
                                    : 2.0 * double(opened_.bufferFrames) / std::max(1.0, sr_);
    const int64_t first = firstCapturePub_.load();
    return json({{"ok", r.ok},
                 {"error", r.error},
                 {"diPath", r.diPath},
                 {"processedPath", r.processedPath},
                 {"frames", r.frames},
                 {"sampleRate", sr_},
                 {"seconds", double(r.frames) / sr_},
                 {"startSeconds", double(std::max<int64_t>(0, first)) / sr_},
                 {"latencySeconds", latency},
                 {"latencyReported", reported},
                 {"wraps", wraps},
                 {"droppedFrames", r.droppedFrames}})
        .dump();
}

void Engine::tunerRead(double* out) {
    std::lock_guard<std::mutex> lk(tunerMutex_);
    out[0] = 0.0;
    out[1] = 0.0;
    out[2] = -120.0;
    const double sr = sr_;
    const int n = std::min(PitchDetector::windowFor(sr), int(kInputRecent) - 4096);
    const uint32_t w = inputRecentPos_.load(std::memory_order_acquire);
    // no fresh input (device stopped): do not keep showing the last note
    tunerStale_ = w == tunerLastPos_ ? tunerStale_ + 1 : 0;
    tunerLastPos_ = w;
    if (tunerStale_ >= 6) return;
    tunerScratch_.resize(size_t(n));
    for (int i = 0; i < n; ++i) tunerScratch_[size_t(i)] = inputRecent_[(w - uint32_t(n) + uint32_t(i)) & (kInputRecent - 1)];
    const PitchResult r = pitch_.analyze(tunerScratch_.data(), n, sr);
    out[0] = r.hz;
    out[1] = r.clarity;
    out[2] = r.levelDb;
}

void Engine::drumsSet(bool on, int pattern, float volumeDb, bool fills) {
    drums_.pattern.store(clampv(pattern, 0, int(drumPatterns().size()) - 1));
    drums_.gain.store(volumeDb <= -79.0f ? 0.0f : dbToLin(clampv(volumeDb, -80.0f, 12.0f)));
    drums_.fills.store(fills);
    drums_.on.store(on);
}

void Engine::drumsState(double* out) {
    const auto& list = drumPatterns();
    const int p = clampv(drums_.patternPub.load(), 0, int(list.size()) - 1);
    out[0] = drums_.runningPub.load() ? 1.0 : 0.0;
    out[1] = double(p);
    out[2] = double(drums_.barPub.load());
    out[3] = double(drums_.beatPub.load());
    out[4] = double(list[size_t(p)].beatsPerBar);
    out[5] = double(list[size_t(p)].stepsPerBeat);
}

std::string Engine::looperEnable() {
    std::lock_guard<std::mutex> lk(configMutex_);
    if (liveLoopMemory_ && liveLoopMemory_->sampleRate == sr_) return "";
    LoopMemory* fresh = nullptr;
    try {
        fresh = new LoopMemory(sr_, Looper::kMaxSeconds);
    } catch (...) {
        const int mb = int(sr_ * Looper::kMaxSeconds * 4.0 * sizeof(float) / 1.0e6);
        return "Not enough memory for the looper (it needs about " + std::to_string(mb) + " MB)";
    }
    std::lock_guard<std::mutex> state(stateMutex_);
    if (ready_.load()) delete pendingLoopMemory_.exchange(fresh);
    else delete looper_.adopt(fresh);
    liveLoopMemory_ = fresh;
    return "";
}

void Engine::looperCommand(int command) { post({CmdLooper, int64_t(command), 0, 0, 0}); }

void Engine::looperState(double* out) {
    bool has;
    {
        std::lock_guard<std::mutex> state(stateMutex_);
        has = liveLoopMemory_ != nullptr;
    }
    out[0] = has ? double(looper_.statePub.load()) : -1.0;
    out[1] = double(looper_.positionPub.load()) / sr_;
    out[2] = double(looper_.lengthPub.load()) / sr_;
    out[3] = double(looper_.undoPub.load());
    out[4] = double(looper_.waitingPub.load());
    out[5] = double(looper_.recordedPub.load()) / sr_;
    out[6] = has ? Looper::kMaxSeconds : 0.0;
    out[7] = looper_.busyPub.load() ? 1.0 : 0.0;
}

void Engine::startLatencyTest() {
    latencyResult_.store(-1.0);
    post({CmdLatencyTest, 0, 0, 0, 0});
}

// ------------------------------------------------------------------------------------------------
// audio thread
void Engine::handleCommands() {
    Command c;
    while (commands_.pop(c)) {
        switch (c.type) {
            case CmdPlay:
                if (recState_ != RecCountIn) playing_ = true;
                break;
            case CmdStop:
                playing_ = false;
                break;
            case CmdSeek:
                pos_ = std::max<int64_t>(0, c.a);
                break;
            case CmdRecArm:
                recWithTransport_ = (c.flag & 1) != 0;
                countInTotal_ = countInLeft_ = c.a;
                punchIn_ = c.b;
                punchOut_ = c.c;
                firstCapture_ = -1;
                if (countInLeft_ > 0) {
                    recState_ = RecCountIn;
                    if (recWithTransport_) playing_ = false;  // the transport starts when the count-in ends
                } else {
                    recState_ = RecActive;
                    if (recWithTransport_) playing_ = true;
                }
                break;
            case CmdRecDisarm:
                if (c.flag & 1) playing_ = false;  // a take recorded with the transport stops it again
                recState_ = RecIdle;
                break;
            case CmdLooper:
                looper_.command(int(c.a));
                break;
            case CmdLatencyTest:
                latencyState_ = 1;
                latencyCounter_ = 0;
                latencyFloor_ = 0.0f;
                break;
            default: break;
        }
    }
}

void Engine::renderClick(float* dst, int n, int64_t clock, bool force, const DrumMachine::Events* drums) {
    std::memset(dst, 0, size_t(n) * sizeof(float));
    const bool on = force || metroOn_.load(std::memory_order_relaxed);
    if (!on && clickEnv_ < 1.0e-4f) return;
    int triggerAt[8], triggerAccent[8], triggers = 0;
    if (on && drums) {  // while the drums play, the click follows their beats
        for (int b = 0; b < drums->beats && triggers < 8; ++b, ++triggers) {
            triggerAt[triggers] = drums->beatAt[b];
            triggerAccent[triggers] = drums->beatAccent[b] ? 1 : 0;
        }
    } else if (on) {
        const double beat = sr_ * 60.0 / double(bpm_.load(std::memory_order_relaxed));
        const int perBar = beatsPerBar_.load(std::memory_order_relaxed);
        int64_t k = int64_t(std::ceil(double(clock) / beat));
        while (triggers < 8) {
            const int64_t frame = int64_t(std::ceil(double(k) * beat));
            if (frame >= clock + n) break;
            if (frame >= clock) {
                triggerAt[triggers] = int(frame - clock);
                triggerAccent[triggers] = (k % perBar) == 0;
                ++triggers;
            }
            ++k;
        }
    }
    const float gain = metroGain_.load(std::memory_order_relaxed);
    int next = 0;
    for (int i = 0; i < n; ++i) {
        if (next < triggers && triggerAt[next] == i) {
            clickEnv_ = 1.0f;
            clickPhase_ = 0.0f;
            clickInc_ = kTwoPiF * (triggerAccent[next] ? 1568.0f : 1046.5f) / float(sr_);
            ++next;
        }
        if (clickEnv_ > 1.0e-4f) {
            dst[i] = std::sin(clickPhase_) * clickEnv_ * gain;
            clickPhase_ += clickInc_;
            clickEnv_ *= clickDecay_;
        }
    }
}

void Engine::audioCallback(const float* input, int inCh, float* output, int outCh, int frames) {
    const ScopedNoDenormals noDenormals;
    if (!ready_.load(std::memory_order_acquire) || outCh <= 0) {
        std::memset(output, 0, size_t(frames) * size_t(std::max(0, outCh)) * sizeof(float));
        return;
    }
    const int64_t t0 = ticksNow();
    const double blockSeconds = double(frames) / sr_;
    // Drop-out detection. Drivers may call in bursts, so the spacing of callbacks says little. What a
    // drop-out really does is lose audio time for good: the stream falls behind the wall clock and never
    // catches up. So compare the two clocks: per half second, the smallest lead of wall time over audio
    // time delivered; if that minimum has grown by more than 3 ms since the previous half second, time was lost.
    if (lastCallbackTicks_ == 0) {
        clockStartTicks_ = t0;
        audioSeconds_ = windowStartAudio_ = 0.0;
        windowMinLag_ = prevWindowMinLag_ = 1.0e9;
    }
    const double lag = double(t0 - clockStartTicks_) / ticksPerSecond_ - audioSeconds_;
    windowMinLag_ = std::min(windowMinLag_, lag);
    audioSeconds_ += blockSeconds;
    if (audioSeconds_ - windowStartAudio_ >= 0.5) {
        if (prevWindowMinLag_ < 1.0e8 && windowMinLag_ > prevWindowMinLag_ + 0.003 && audioSeconds_ > 1.5)
            meters_[kDropouts].store(meters_[kDropouts].load(std::memory_order_relaxed) + 1.0f, std::memory_order_relaxed);
        prevWindowMinLag_ = windowMinLag_;
        windowMinLag_ = 1.0e9;
        windowStartAudio_ = audioSeconds_;
    }
    lastCallbackTicks_ = t0;
    callbacks_.fetch_add(1, std::memory_order_relaxed);

    handleCommands();

    int done = 0;
    while (done < frames) {
        int64_t n = std::min(frames - done, int(kMaxBlock));
        const bool loop = loopOn_.load(std::memory_order_relaxed);
        const int64_t loopStart = loopStart_.load(std::memory_order_relaxed), loopEnd = loopEnd_.load(std::memory_order_relaxed);
        // split the block wherever something has to happen on an exact frame
        if (recState_ == RecCountIn && countInLeft_ > 0) n = std::min(n, countInLeft_);
        if (playing_) {
            if (loop && loopEnd > loopStart && pos_ < loopEnd) n = std::min(n, loopEnd - pos_);
            if (recState_ == RecActive) {
                if (punchIn_ >= 0 && pos_ < punchIn_) n = std::min(n, punchIn_ - pos_);
                if (punchOut_ >= 0 && pos_ < punchOut_) n = std::min(n, punchOut_ - pos_);
            }
        }
        processChunk(input ? input + size_t(done) * size_t(inCh) : nullptr, input ? inCh : 0, output + size_t(done) * size_t(outCh), outCh, int(n));
        done += int(n);

        if (recState_ == RecCountIn) {
            countInLeft_ -= n;
            if (countInLeft_ <= 0) {
                recState_ = RecActive;
                if (recWithTransport_) playing_ = true;
            }
        }
        if (playing_) {
            if (loop && loopEnd > loopStart && pos_ >= loopEnd) {
                pos_ = loopStart;
                if (recState_ == RecActive) wraps_.push(recorder_.framesCaptured());  // each pass becomes its own take
            } else if (recState_ == RecIdle && !loop && pos_ > (session_ ? session_->lengthFrames() : 0) + int64_t(sr_ * 1.5)) {
                playing_ = false;  // ran past the end of the material
            }
        }
    }

    playingPub_.store(playing_, std::memory_order_relaxed);
    posPub_.store(pos_, std::memory_order_relaxed);
    recStatePub_.store(recState_, std::memory_order_relaxed);
    countInPub_.store(recState_ == RecCountIn ? countInLeft_ : 0, std::memory_order_relaxed);
    firstCapturePub_.store(firstCapture_, std::memory_order_relaxed);
    meters_[kLimiterDb].store(linToDb(limiter_.minGain), std::memory_order_relaxed);
    limiter_.minGain = 1.0f;

    const float load = float(double(ticksNow() - t0) / ticksPerSecond_ / blockSeconds);
    cpuSmooth_ = load > cpuSmooth_ ? load : cpuSmooth_ * 0.97f + load * 0.03f;
    meters_[kCpuLoad].store(cpuSmooth_, std::memory_order_relaxed);
}

void Engine::processChunk(const float* in, int inCh, float* out, int outCh, int n) {
    auto bump = [this](int idx, float v) {
        if (v > meters_[idx].load(std::memory_order_relaxed)) meters_[idx].store(v, std::memory_order_relaxed);
    };

    // ---- 1. guitar input ----
    const int ch = inCh > 0 ? std::min(inputChannel_.load(std::memory_order_relaxed), inCh - 1) : 0;
    const float gainTarget = inputGain_.load(std::memory_order_relaxed);
    float rawPeak = 0.0f, peak = 0.0f;
    double squares = 0.0;
    uint32_t recentIn = inputRecentPos_.load(std::memory_order_relaxed);
    for (int i = 0; i < n; ++i) {
        float raw = inCh > 0 ? in[size_t(i) * size_t(inCh) + size_t(ch)] : 0.0f;
        if (!std::isfinite(raw)) raw = 0.0f;
        rawPeak = std::max(rawPeak, std::fabs(raw));
        inGain_ += 0.002f * (gainTarget - inGain_);
        const float x = raw * inGain_;
        gIn_[size_t(i)] = x;
        inputRecent_[(recentIn++) & (kInputRecent - 1)] = x;
        peak = std::max(peak, std::fabs(x));
        squares += double(x) * x;
        if (recDiStereo_ && inCh > 1) {
            gIn0_[size_t(i)] = in[size_t(i) * size_t(inCh)] * inGain_;
            gIn2_[size_t(i)] = in[size_t(i) * size_t(inCh) + 1] * inGain_;
        }
    }
    inputRecentPos_.store(recentIn, std::memory_order_release);
    bump(kRawInputPeak, rawPeak);
    bump(kInputPeak, peak);
    meters_[kInputRms].store(float(std::sqrt(squares / std::max(1, n))), std::memory_order_relaxed);
    if (rawPeak >= 0.999f || peak >= 0.999f) meters_[kInputClip].store(1.0f, std::memory_order_relaxed);

    // ---- 2. rig ----
    if (Rig* fresh = pendingRig_.exchange(nullptr, std::memory_order_acq_rel)) {
        if (rig_) retired_.retire(rig_);
        rig_ = fresh;
        rigFade_ = 0.0f;  // short fade-in hides the discontinuity of the swap
    }
    std::memcpy(gL_.data(), gIn_.data(), size_t(n) * sizeof(float));
    std::memcpy(gR_.data(), gIn_.data(), size_t(n) * sizeof(float));
    if (rig_) rig_->process(gL_.data(), gR_.data(), n);
    const float fadeStep = float(1.0 / (0.006 * sr_));
    for (int i = 0; i < n; ++i) {
        rigFade_ = std::min(1.0f, rigFade_ + fadeStep);
        gL_[size_t(i)] *= rigFade_;
        gR_[size_t(i)] *= rigFade_;
    }
    sanitize(gL_.data(), n);
    sanitize(gR_.data(), n);

    // ---- 3. recorder taps: dry input and processed signal, both independent of the monitor level ----
    if (recState_ == RecActive && recorder_.isOpen()) {
        const bool punching = recWithTransport_ && (punchIn_ >= 0 || punchOut_ >= 0);
        const bool inside = !punching || (pos_ >= std::max<int64_t>(punchIn_, 0) && (punchOut_ < 0 || pos_ < punchOut_));
        if (inside) {
            if (firstCapture_ < 0) firstCapture_ = recWithTransport_ ? pos_ : 0;
            const bool stereo = recDiStereo_ && inCh > 1;
            recorder_.pushDi(stereo ? gIn0_.data() : gIn_.data(), stereo ? gIn2_.data() : nullptr, n);
            recorder_.pushProcessed(gL_.data(), gR_.data(), n);
        }
    }

    // ---- 3b. practice drums and looper (the looper records the rig output before the guitar volume) ----
    const double bpm = double(bpm_.load(std::memory_order_relaxed));
    DrumMachine::Events drumEvents;
    drums_.render(dL_.data(), dR_.data(), n, bpm, drumEvents);
    if (LoopMemory* fresh = pendingLoopMemory_.exchange(nullptr, std::memory_order_acq_rel)) {
        if (LoopMemory* old = looper_.adopt(fresh)) retired_.retire(old);
    }
    Looper::Sync sync;
    sync.active = drumEvents.running && looper_.syncEnabled.load(std::memory_order_relaxed);
    sync.barFrames = drumEvents.barFrames;
    sync.barStart = drumEvents.barStart;
    looper_.process(gL_.data(), gR_.data(), lL_.data(), lR_.data(), n, sync);
    bump(kDrums, std::max(peakOf(dL_.data(), n), peakOf(dR_.data(), n)));
    bump(kLooper, std::max(peakOf(lL_.data(), n), peakOf(lR_.data(), n)));

    const float volumeTarget = guitarVolume_.load(std::memory_order_relaxed);
    const float monitorTarget = monitoring_.load(std::memory_order_relaxed) && !tunerMute_.load(std::memory_order_relaxed) ? 1.0f : 0.0f;
    float gl = 0.0f, gr = 0.0f;
    for (int i = 0; i < n; ++i) {
        gtrVol_ += 0.002f * (volumeTarget - gtrVol_);
        gL_[size_t(i)] *= gtrVol_;
        gR_[size_t(i)] *= gtrVol_;
        gl = std::max(gl, std::fabs(gL_[size_t(i)]));
        gr = std::max(gr, std::fabs(gR_[size_t(i)]));
    }
    bump(kGuitarL, gl);
    bump(kGuitarR, gr);

    // ---- 4. music ----
    music_.process(mL_.data(), mR_.data(), n);

    // ---- 5. session ----
    if (SessionData* fresh = pendingSession_.exchange(nullptr, std::memory_order_acq_rel)) {
        if (session_) {
            fresh->adoptMixState(*session_);
            retired_.retire(session_);
        }
        session_ = fresh;
    }
    std::memset(sL_.data(), 0, size_t(n) * sizeof(float));
    std::memset(sR_.data(), 0, size_t(n) * sizeof(float));
    if (playing_ && session_) session_->render(pos_, sL_.data(), sR_.data(), n);
    bump(kSessionL, peakOf(sL_.data(), n));
    bump(kSessionR, peakOf(sR_.data(), n));

    // ---- 6. metronome / count-in ----
    const bool countIn = recState_ == RecCountIn;
    const int64_t clock = countIn ? countInTotal_ - countInLeft_ : (playing_ ? pos_ : freeClock_);
    renderClick(click_.data(), n, clock, countIn, drumEvents.running && !countIn ? &drumEvents : nullptr);
    if (playing_) pos_ += n;
    freeClock_ += n;

    // ---- 7. master bus ----
    const float outTarget = outputGain_.load(std::memory_order_relaxed);
    const int left = std::min(outLeft_.load(std::memory_order_relaxed), outCh - 1);
    const int right = std::min(outRight_.load(std::memory_order_relaxed), outCh - 1);
    float ml = 0.0f, mr = 0.0f;
    uint32_t recent = masterRecentPos_.load(std::memory_order_relaxed);
    for (int i = 0; i < n; ++i) {
        monitor_ += 0.004f * (monitorTarget - monitor_);
        outGain_ += 0.002f * (outTarget - outGain_);
        const size_t s = size_t(i);
        float l = (gL_[s] * monitor_ + mL_[s] + sL_[s] + dL_[s] + lL_[s] + click_[s]) * outGain_;
        float r = (gR_[s] * monitor_ + mR_[s] + sR_[s] + dR_[s] + lR_[s] + click_[s]) * outGain_;

        if (latencyState_ != 0) {
            // loopback measurement: everything else is muted so that only the test burst can come back
            l = r = 0.0f;
            const float raw = inCh > 0 ? std::fabs(in[size_t(i) * size_t(inCh) + size_t(ch)]) : 0.0f;
            if (latencyState_ == 1) {
                latencyFloor_ = std::max(latencyFloor_, raw);
                if (++latencyCounter_ >= int64_t(sr_ * 0.3)) {
                    latencyState_ = 2;
                    latencyCounter_ = 0;
                }
            } else {
                if (latencyCounter_ < 64) l = r = (latencyCounter_ & 8) ? -0.6f : 0.6f;
                if (latencyCounter_ > 0 && raw > std::max(0.02f, latencyFloor_ * 6.0f)) {
                    latencyResult_.store(1000.0 * double(latencyCounter_) / sr_);
                    latencyState_ = 0;
                } else if (++latencyCounter_ > int64_t(sr_ * 1.5)) {
                    latencyResult_.store(-2.0);
                    latencyState_ = 0;
                }
            }
        } else {
            if (std::fabs(l) > 1.0f || std::fabs(r) > 1.0f) meters_[kMasterClip].store(1.0f, std::memory_order_relaxed);
            limiter_.process(l, r);
        }
        ml = std::max(ml, std::fabs(l));
        mr = std::max(mr, std::fabs(r));
        masterRecent_[(recent++) & (MusicPlayer::kSpectrumSize - 1)] = 0.5f * (l + r);

        float* frame = out + size_t(i) * size_t(outCh);
        for (int c = 0; c < outCh; ++c) frame[c] = 0.0f;
        if (left == right) {
            frame[left] = 0.5f * (l + r);
        } else {
            frame[left] = l;
            frame[right] = r;
        }
    }
    masterRecentPos_.store(recent, std::memory_order_relaxed);
    bump(kMasterL, ml);
    bump(kMasterR, mr);
}

}  // namespace bybobylab
