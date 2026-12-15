// Byboby-lab - JNI bridge for com.bybobylab.audio.jni.BybobyLabNative.
//
// The bridge is deliberately thin: primitives and JSON strings in, primitives and JSON strings out.
// No Java object is ever touched from the audio thread; Java polls meters and state.
#include <jni.h>

#include <memory>
#include <mutex>
#include <string>

#include "engine/Engine.h"
#include "io/AudioFile.h"
#include "plugins/PluginHost.h"

using bybobylab::Engine;

namespace {

std::mutex g_engineMutex;
std::unique_ptr<Engine> g_engine;

Engine& engine() {
    std::lock_guard<std::mutex> lk(g_engineMutex);
    if (!g_engine) g_engine.reset(new Engine());
    return *g_engine;
}

// Strings cross the boundary as UTF-16 so that every Windows path and device name survives intact.
std::string toUtf8(JNIEnv* env, jstring s) {
    if (!s) return std::string();
    const jsize len = env->GetStringLength(s);
    const jchar* chars = env->GetStringChars(s, nullptr);
    if (!chars) return std::string();
    const std::wstring wide(reinterpret_cast<const wchar_t*>(chars), size_t(len));
    env->ReleaseStringChars(s, chars);
    return bybobylab::narrow(wide);
}

jstring toJava(JNIEnv* env, const std::string& utf8) {
    const std::wstring wide = bybobylab::widen(utf8);
    return env->NewString(reinterpret_cast<const jchar*>(wide.data()), jsize(wide.size()));
}

std::string errorJson(const char* what) {
    std::string msg = what ? what : "unknown native error";
    for (char& c : msg)
        if (c == '"' || c == '\\' || static_cast<unsigned char>(c) < 0x20) c = ' ';
    return std::string("{\"ok\":false,\"error\":\"") + msg + "\"}";
}

}  // namespace

#define SN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_bybobylab_audio_jni_BybobyLabNative_##name

// Runs `body` and converts any C++ exception into an error result instead of crashing the JVM.
#define GUARD_STRING(body)                                \
    try {                                                 \
        return toJava(env, (body));                       \
    } catch (const std::exception& e) {                   \
        return toJava(env, errorJson(e.what()));          \
    } catch (...) {                                       \
        return toJava(env, errorJson(nullptr));           \
    }
#define GUARD_VOID(body) \
    try {                \
        body;            \
    } catch (...) {      \
    }

// ---- description and devices ----
SN(jstring, describe)(JNIEnv* env, jclass) { GUARD_STRING(engine().describeJson()) }
SN(jstring, listDevices)(JNIEnv* env, jclass) { GUARD_STRING(engine().listDevicesJson()) }
SN(jstring, openDevice)(JNIEnv* env, jclass, jstring config) { GUARD_STRING(engine().openDevice(toUtf8(env, config))) }
SN(void, closeDevice)(JNIEnv*, jclass) { GUARD_VOID(engine().closeDevice()) }
SN(jstring, status)(JNIEnv* env, jclass) { GUARD_STRING(engine().statusJson()) }
SN(jboolean, showAsioControlPanel)(JNIEnv*, jclass) {
    try {
        return engine().showAsioControlPanel() ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        return JNI_FALSE;
    }
}

// ---- global controls ----
SN(void, setInputChannel)(JNIEnv*, jclass, jint ch) { GUARD_VOID(engine().setInputChannel(ch)) }
SN(void, setOutputChannels)(JNIEnv*, jclass, jint l, jint r) { GUARD_VOID(engine().setOutputChannels(l, r)) }
SN(void, setInputGainDb)(JNIEnv*, jclass, jfloat db) { GUARD_VOID(engine().setInputGainDb(db)) }
SN(void, setOutputGainDb)(JNIEnv*, jclass, jfloat db) { GUARD_VOID(engine().setOutputGainDb(db)) }
SN(void, setGuitarVolumeDb)(JNIEnv*, jclass, jfloat db) { GUARD_VOID(engine().setGuitarVolumeDb(db)) }
SN(void, setMonitoring)(JNIEnv*, jclass, jboolean on) { GUARD_VOID(engine().setMonitoring(on == JNI_TRUE)) }
SN(void, setTempo)(JNIEnv*, jclass, jfloat bpm) { GUARD_VOID(engine().setTempo(bpm)) }
SN(void, setMetronome)(JNIEnv*, jclass, jboolean on, jint beats, jfloat db) { GUARD_VOID(engine().setMetronome(on == JNI_TRUE, beats, db)) }

SN(jint, readMeters)(JNIEnv* env, jclass, jfloatArray out) {
    if (!out) return 0;
    float values[Engine::kMeterCount];
    const jsize len = env->GetArrayLength(out);
    int n = 0;
    try {
        n = engine().readMeters(values, int(len));
    } catch (...) {
        return 0;
    }
    env->SetFloatArrayRegion(out, 0, n, values);
    return n;
}

SN(jint, spectrum)(JNIEnv* env, jclass, jint source, jfloatArray out) {
    if (!out) return 0;
    const jsize len = std::min<jsize>(env->GetArrayLength(out), 512);
    float values[512];
    try {
        engine().spectrum(source, values, int(len));
    } catch (...) {
        return 0;
    }
    env->SetFloatArrayRegion(out, 0, len, values);
    return len;
}

// ---- guitar rig ----
SN(jstring, setRig)(JNIEnv* env, jclass, jstring json) { GUARD_STRING(engine().setRig(toUtf8(env, json))) }
SN(void, setSlotParam)(JNIEnv*, jclass, jint slot, jint param, jfloat v) { GUARD_VOID(engine().setSlotParam(slot, param, v)) }
SN(void, setSlotEnabled)(JNIEnv*, jclass, jint slot, jboolean on) { GUARD_VOID(engine().setSlotEnabled(slot, on == JNI_TRUE)) }
SN(void, setAmpEnabled)(JNIEnv*, jclass, jboolean on) { GUARD_VOID(engine().setAmpEnabled(on == JNI_TRUE)) }
SN(void, setAmpModel)(JNIEnv*, jclass, jint model) { GUARD_VOID(engine().setAmpModel(model)) }
SN(void, setAmpParam)(JNIEnv*, jclass, jint param, jfloat v) { GUARD_VOID(engine().setAmpParam(param, v)) }
SN(jstring, setCabinet)(JNIEnv* env, jclass, jstring json) { GUARD_STRING(engine().setCabinet(toUtf8(env, json))) }

// ---- music ----
SN(jstring, musicOpen)(JNIEnv* env, jclass, jstring path, jboolean autoPlay, jdouble start) {
    try {
        std::string error;
        bybobylab::AudioFileInfo info;
        if (!engine().music().open(toUtf8(env, path), autoPlay == JNI_TRUE, start, error, &info)) return toJava(env, errorJson(error.c_str()));
        return toJava(env, "{\"ok\":true,\"seconds\":" + std::to_string(info.seconds) + ",\"channels\":" + std::to_string(info.channels) + "}");
    } catch (const std::exception& e) {
        return toJava(env, errorJson(e.what()));
    } catch (...) {
        return toJava(env, errorJson(nullptr));
    }
}
SN(void, musicQueueNext)(JNIEnv* env, jclass, jstring path) { GUARD_VOID(engine().music().queueNext(toUtf8(env, path))) }
SN(void, musicPlay)(JNIEnv*, jclass) { GUARD_VOID(engine().music().play()) }
SN(void, musicPause)(JNIEnv*, jclass) { GUARD_VOID(engine().music().pause()) }
SN(void, musicStop)(JNIEnv*, jclass) { GUARD_VOID(engine().music().stop()) }
SN(void, musicClose)(JNIEnv*, jclass) { GUARD_VOID(engine().music().close()) }
SN(void, musicSeek)(JNIEnv*, jclass, jdouble seconds) { GUARD_VOID(engine().music().seek(seconds)) }
SN(void, musicSetVolume)(JNIEnv*, jclass, jfloat linear) { GUARD_VOID(engine().music().setVolume(linear)) }
SN(void, musicSetSpeed)(JNIEnv*, jclass, jfloat rate, jboolean preserve) { GUARD_VOID(engine().music().setSpeed(rate, preserve == JNI_TRUE)) }
SN(void, musicSetLoop)(JNIEnv*, jclass, jboolean on, jdouble a, jdouble b) { GUARD_VOID(engine().music().setLoop(on == JNI_TRUE, a, b)) }
SN(void, musicSetEq)(JNIEnv* env, jclass, jboolean enabled, jfloat preampDb, jfloatArray gains) {
    float g[bybobylab::MusicPlayer::kEqBands] = {0};
    if (gains) env->GetFloatArrayRegion(gains, 0, std::min<jsize>(env->GetArrayLength(gains), bybobylab::MusicPlayer::kEqBands), g);
    GUARD_VOID(engine().music().setEq(enabled == JNI_TRUE, preampDb, g))
}
SN(void, musicState)(JNIEnv* env, jclass, jdoubleArray out) {
    if (!out || env->GetArrayLength(out) < 6) return;
    try {
        bybobylab::MusicPlayer& m = engine().music();
        const jdouble v[6] = {double(m.state()), m.positionSeconds(), m.durationSeconds(), double(m.trackSerial()), double(m.underruns()),
                              m.hasQueuedNext() ? 1.0 : 0.0};
        env->SetDoubleArrayRegion(out, 0, 6, v);
    } catch (...) {
    }
}

// ---- session ----
SN(jstring, sessionLoad)(JNIEnv* env, jclass, jstring json) { GUARD_STRING(engine().loadSession(toUtf8(env, json))) }
SN(void, sessionPlay)(JNIEnv*, jclass) { GUARD_VOID(engine().sessionPlay()) }
SN(void, sessionStop)(JNIEnv*, jclass) { GUARD_VOID(engine().sessionStop()) }
SN(void, sessionSeek)(JNIEnv*, jclass, jdouble seconds) { GUARD_VOID(engine().sessionSeek(seconds)) }
SN(void, sessionSetLoop)(JNIEnv*, jclass, jboolean on, jdouble a, jdouble b) { GUARD_VOID(engine().sessionSetLoop(on == JNI_TRUE, a, b)) }
SN(void, sessionSetTrackMix)(JNIEnv*, jclass, jint track, jfloat gain, jfloat pan, jboolean mute, jboolean solo) {
    GUARD_VOID(engine().sessionSetTrackMix(track, gain, pan, mute == JNI_TRUE, solo == JNI_TRUE))
}
SN(void, sessionState)(JNIEnv* env, jclass, jdoubleArray out) {
    if (!out || env->GetArrayLength(out) < 6) return;
    try {
        jdouble v[6];
        engine().sessionState(v);
        env->SetDoubleArrayRegion(out, 0, 6, v);
    } catch (...) {
    }
}

// ---- recording ----
SN(jstring, recordStart)(JNIEnv* env, jclass, jstring json) { GUARD_STRING(engine().recordStart(toUtf8(env, json))) }
SN(jstring, recordStop)(JNIEnv* env, jclass) { GUARD_STRING(engine().recordStop()) }

// ---- tuner, drums, looper ----
SN(void, tunerRead)(JNIEnv* env, jclass, jdoubleArray out) {
    if (!out || env->GetArrayLength(out) < 3) return;
    try {
        jdouble v[3];
        engine().tunerRead(v);
        env->SetDoubleArrayRegion(out, 0, 3, v);
    } catch (...) {
    }
}
SN(void, setTunerMute)(JNIEnv*, jclass, jboolean on) { GUARD_VOID(engine().setTunerMute(on == JNI_TRUE)) }
SN(void, drumsSet)(JNIEnv*, jclass, jboolean on, jint pattern, jfloat db, jboolean fills) {
    GUARD_VOID(engine().drumsSet(on == JNI_TRUE, pattern, db, fills == JNI_TRUE))
}
SN(void, drumsState)(JNIEnv* env, jclass, jdoubleArray out) {
    if (!out || env->GetArrayLength(out) < 6) return;
    try {
        jdouble v[6];
        engine().drumsState(v);
        env->SetDoubleArrayRegion(out, 0, 6, v);
    } catch (...) {
    }
}
SN(jstring, looperEnable)(JNIEnv* env, jclass) { GUARD_STRING(engine().looperEnable()) }
SN(void, looperCommand)(JNIEnv*, jclass, jint command) { GUARD_VOID(engine().looperCommand(command)) }
SN(void, looperSetLevelDb)(JNIEnv*, jclass, jfloat db) { GUARD_VOID(engine().looperSetLevelDb(db)) }
SN(void, looperSetSync)(JNIEnv*, jclass, jboolean on) { GUARD_VOID(engine().looperSetSync(on == JNI_TRUE)) }
SN(void, looperState)(JNIEnv* env, jclass, jdoubleArray out) {
    if (!out || env->GetArrayLength(out) < 8) return;
    try {
        jdouble v[8];
        engine().looperState(v);
        env->SetDoubleArrayRegion(out, 0, 8, v);
    } catch (...) {
    }
}

// ---- latency measurement ----
SN(void, startLatencyTest)(JNIEnv*, jclass) { GUARD_VOID(engine().startLatencyTest()) }
SN(jdouble, latencyTestResult)(JNIEnv*, jclass) {
    try {
        return engine().latencyTestResultMs();
    } catch (...) {
        return -2.0;
    }
}

// ---- offline ----
SN(jstring, renderSession)(JNIEnv* env, jclass, jstring session, jstring out, jint sampleRate, jint bitDepth, jdouble start, jdouble end) {
    GUARD_STRING(engine().renderSession(toUtf8(env, session), toUtf8(env, out), sampleRate, bitDepth, start, end))
}
SN(jstring, reamp)(JNIEnv* env, jclass, jstring input, jstring rig, jstring out, jint bitDepth) {
    GUARD_STRING(engine().reamp(toUtf8(env, input), toUtf8(env, rig), toUtf8(env, out), bitDepth))
}
SN(jstring, exportMp3)(JNIEnv* env, jclass, jstring input, jstring out, jint kbps) {
    GUARD_STRING(engine().exportMp3(toUtf8(env, input), toUtf8(env, out), kbps))
}
SN(jfloatArray, computePeaks)(JNIEnv* env, jclass, jstring path, jint buckets) {
    try {
        std::string error;
        const std::vector<float> peaks = engine().computePeaks(toUtf8(env, path), buckets, error);
        jfloatArray arr = env->NewFloatArray(jsize(peaks.size()));
        if (arr && !peaks.empty()) env->SetFloatArrayRegion(arr, 0, jsize(peaks.size()), peaks.data());
        return arr;
    } catch (...) {
        return env->NewFloatArray(0);
    }
}
SN(jstring, probe)(JNIEnv* env, jclass, jstring path) { GUARD_STRING(engine().probeJson(toUtf8(env, path))) }
SN(jfloat, offlineProgress)(JNIEnv*, jclass) {
    try {
        return engine().offlineProgress();
    } catch (...) {
        return 0.0f;
    }
}
SN(void, cancelOffline)(JNIEnv*, jclass) { GUARD_VOID(engine().cancelOffline()) }

// ---- VST3 plugins (all blocking except the status) ----
SN(jboolean, pluginHostingCompiled)(JNIEnv*, jclass) { return bybobylab::pluginHostingCompiled() ? JNI_TRUE : JNI_FALSE; }
SN(jstring, pluginScan)(JNIEnv* env, jclass, jstring extraPathsJson) { GUARD_STRING(bybobylab::pluginScanJson(toUtf8(env, extraPathsJson))) }
SN(jstring, pluginLoad)(JNIEnv* env, jclass, jstring id, jstring path, jstring classId, jstring state) {
    GUARD_STRING(bybobylab::pluginLoad(toUtf8(env, id), toUtf8(env, path), toUtf8(env, classId), toUtf8(env, state), engine().sampleRate(), Engine::kMaxBlock))
}
SN(void, pluginUnload)(JNIEnv* env, jclass, jstring id) { GUARD_VOID(bybobylab::pluginUnload(toUtf8(env, id))) }
SN(jstring, pluginGetState)(JNIEnv* env, jclass, jstring id) { GUARD_STRING(bybobylab::pluginGetState(toUtf8(env, id))) }
SN(jstring, pluginSetState)(JNIEnv* env, jclass, jstring id, jstring state) { GUARD_STRING(bybobylab::pluginSetState(toUtf8(env, id), toUtf8(env, state))) }
SN(jstring, pluginShowEditor)(JNIEnv* env, jclass, jstring id) { GUARD_STRING(bybobylab::pluginShowEditor(toUtf8(env, id))) }
SN(void, pluginHideEditor)(JNIEnv* env, jclass, jstring id) { GUARD_VOID(bybobylab::pluginHideEditor(toUtf8(env, id))) }
SN(jstring, pluginStatus)(JNIEnv* env, jclass) { GUARD_STRING(bybobylab::pluginStatusJson()) }

SN(void, shutdown)(JNIEnv*, jclass) {
    {
        std::lock_guard<std::mutex> lk(g_engineMutex);
        g_engine.reset();  // closes the device; the rig lets go of its plugins
    }
    try {
        bybobylab::pluginShutdown();  // plugins are closed on their own thread, after the audio has stopped
    } catch (...) {
    }
}
