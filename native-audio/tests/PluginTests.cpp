// Byboby-lab - tests of VST3 plugin hosting (plugins/PluginHost).
//
// Without a plugin these check the parts that need none: a plugin pedal whose plugin is missing passes the
// signal through, and offline / session rigs never run plugins. To run a real plugin through the engine:
//   set BYBOBYLAB_TEST_PLUGIN=C:\Program Files\Common Files\VST3\Some.vst3
//   native-audio\build\bybobylab_tests.exe plugin
// BYBOBYLAB_TEST_PLUGIN_WINDOW=<seconds> also opens the plugin's own window for that long.
#include <windows.h>

#include <chrono>
#include <cstdlib>
#include <cstring>
#include <thread>

#include "TestFramework.h"
#include "TestUtil.h"
#include "engine/Engine.h"
#include "json.hpp"
#include "plugins/PluginHost.h"

using namespace bybobylab;
using namespace bybobylab::test;
using nlohmann::json;

namespace {

const double kRate = 48000.0;

std::string rigWithPlugin(const std::string& instance, bool enabled = true) {
    return json({{"slots", json::array({{{"type", "plugin"}, {"instance", instance}, {"enabled", enabled}, {"post", false}}})},
                 {"amp", {{"enabled", false}}},
                 {"cab", {{"enabled", false}}}})
        .dump();
}

/// Plays `input` (mono) through the engine and returns the left output.
std::vector<float> play(Engine& engine, const std::vector<float>& input, int block = 256) {
    std::vector<float> out, buf(size_t(block) * 2);
    for (size_t at = 0; at + size_t(block) <= input.size(); at += size_t(block)) {
        engine.audioCallback(input.data() + at, 1, buf.data(), 2, block);
        for (int i = 0; i < block; ++i) out.push_back(buf[size_t(i) * 2]);
    }
    return out;
}

/// BYBOBYLAB_TEST_PLUGIN_CRASHINFO: on an access violation, print where it happened and the call stack
/// (module + offset per frame) before the process dies.
LONG CALLBACK crashInfo(EXCEPTION_POINTERS* e) {
    if (e->ExceptionRecord->ExceptionCode != EXCEPTION_ACCESS_VIOLATION) return EXCEPTION_CONTINUE_SEARCH;
    auto where = [](DWORD64 address) {
        HMODULE m = nullptr;
        char name[MAX_PATH] = "?";
        if (GetModuleHandleExA(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT, reinterpret_cast<LPCSTR>(address), &m)) {
            GetModuleFileNameA(m, name, MAX_PATH);
            const char* base = std::strrchr(name, '\\');
            return std::string(base ? base + 1 : name) + "+0x" + [](DWORD64 v) { char b[32]; std::snprintf(b, sizeof b, "%llx", (unsigned long long)v); return std::string(b); }(address - DWORD64(m));
        }
        char b[32];
        std::snprintf(b, sizeof b, "0x%llx", (unsigned long long)address);
        return std::string(b);
    };
    const ULONG_PTR* info = e->ExceptionRecord->ExceptionInformation;
    std::fprintf(stderr, "[crash] access violation at %s: %s address 0x%llx\n", where(DWORD64(e->ExceptionRecord->ExceptionAddress)).c_str(),
                 info[0] == 0 ? "reading" : info[0] == 1 ? "writing" : "executing", (unsigned long long)info[1]);
    CONTEXT ctx = *e->ContextRecord;
    std::fprintf(stderr, "[crash] rax %llx rbx %llx rcx %llx rdx %llx r8 %llx r9 %llx\n", ctx.Rax, ctx.Rbx, ctx.Rcx, ctx.Rdx, ctx.R8, ctx.R9);
    for (int frame = 0; frame < 24 && ctx.Rip; ++frame) {
        std::fprintf(stderr, "[crash]   #%d %s\n", frame, where(ctx.Rip).c_str());
        DWORD64 imageBase = 0;
        PRUNTIME_FUNCTION fn = RtlLookupFunctionEntry(ctx.Rip, &imageBase, nullptr);
        if (!fn) {
            ctx.Rip = *reinterpret_cast<DWORD64*>(ctx.Rsp);
            ctx.Rsp += 8;
            continue;
        }
        void* handlerData = nullptr;
        DWORD64 establisher = 0;
        RtlVirtualUnwind(UNW_FLAG_NHANDLER, imageBase, ctx.Rip, fn, &ctx, &handlerData, &establisher, nullptr);
    }
    std::fflush(stderr);
    return EXCEPTION_CONTINUE_SEARCH;
}

double ms(std::chrono::steady_clock::time_point since) {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - since).count();
}

}  // namespace

BYBOBYLAB_TEST(plugin_pedal_without_its_plugin_passes_the_signal_through) {
    Engine engine;
    engine.prepareOffline(kRate);
    const std::string warning = engine.setRig(rigWithPlugin("no-such-instance"));
    CHECK_MSG(warning.find("passes the signal through") != std::string::npos, warning);
    const std::vector<float> in = sine(440.0, 0.25f, 0.5, kRate);
    const std::vector<float> out = play(engine, in);
    CHECK(allFinite(out));
    CHECK_NEAR(peak(out, 12000), 0.25, 0.01);
    // the slot exists: its activity is metered like any pedal's
    float meters[Engine::kMeterCount];
    engine.readMeters(meters, Engine::kMeterCount);
    CHECK(meters[Engine::kSlotActivity] > 0.2f);
}

BYBOBYLAB_TEST(plugin_hosting_reports_what_it_has) {
    const json status = json::parse(pluginStatusJson());
    CHECK(status["compiled"].get<bool>() == pluginHostingCompiled());
    CHECK(status["instances"].is_array());
    CHECK(pluginGetState("no-such-instance").empty());
    CHECK(!pluginShowEditor("no-such-instance").empty());
    std::string error;
    CHECK(createPluginEffect("no-such-instance", error) == nullptr);
    CHECK(!error.empty());
    const json load = json::parse(pluginLoad("x", "C:\\no\\such\\plugin.vst3", "", "", kRate, 512));
    CHECK(load["ok"].get<bool>() == false);
    CHECK(!load.value("error", std::string()).empty());
}

BYBOBYLAB_TEST(plugin_runs_inside_the_rig) {
    const char* path = std::getenv("BYBOBYLAB_TEST_PLUGIN");
    if (!path || !*path) {
        std::printf("    skipped (set BYBOBYLAB_TEST_PLUGIN to a .vst3 file to run a real plugin through the engine)\n");
        return;
    }
    CHECK_MSG(pluginHostingCompiled(), "this build has no VST3 hosting");
    if (!pluginHostingCompiled()) return;

    if (std::getenv("BYBOBYLAB_TEST_PLUGIN_CRASHINFO")) AddVectoredExceptionHandler(1, &crashInfo);
    auto t0 = std::chrono::steady_clock::now();
    if (std::getenv("BYBOBYLAB_TEST_PLUGIN_NOSCAN")) {
        // load straight away, as the application does at start-up (no scan in the same process)
        const json direct = json::parse(pluginLoad("direct", path, "", "", kRate, Engine::kMaxBlock));
        std::printf("    load without a scan: %s (%.0f ms)\n", direct.dump().c_str(), ms(t0));
        CHECK_MSG(direct["ok"].get<bool>(), direct.dump());
        pluginUnload("direct");
        return;
    }
    const json scan = json::parse(pluginScanJson(json::array({path}).dump()));
    std::printf("    scan: %d plugins, %d failed, %.0f ms\n", int(scan["plugins"].size()), int(scan["failed"].size()), ms(t0));
    for (const json& p : scan["plugins"])
        std::printf("      %s | %s | %s | %s\n", p["name"].get<std::string>().c_str(), p["vendor"].get<std::string>().c_str(),
                    p["subCategories"].get<std::string>().c_str(), p["path"].get<std::string>().c_str());
    for (const json& f : scan["failed"]) std::printf("      failed: %s - %s\n", f["path"].get<std::string>().c_str(), f["error"].get<std::string>().c_str());
    std::string classId;
    for (const json& p : scan["plugins"])
        if (p["path"] == path) classId = p["classId"];
    CHECK_MSG(!classId.empty(), "the scan did not list the plugin");

    Engine engine;
    engine.prepareOffline(kRate);
    t0 = std::chrono::steady_clock::now();
    const json loaded = json::parse(pluginLoad("test-slot", path, classId, "", kRate, Engine::kMaxBlock));
    std::printf("    load: %s (%.0f ms)\n", loaded.dump().c_str(), ms(t0));
    CHECK_MSG(loaded["ok"].get<bool>(), loaded.dump());
    if (!loaded["ok"].get<bool>()) return;

    CHECK(engine.setRig(rigWithPlugin("test-slot")).empty());
    const std::vector<float> in = guitarLike(3.0, kRate);
    t0 = std::chrono::steady_clock::now();
    const std::vector<float> out = play(engine, in);
    const double took = ms(t0);
    std::printf("    3 s of guitar in %.0f ms (%.1f %% of real time); in rms %.1f dB, out rms %.1f dB, out peak %.1f dB\n", took, took / 30.0,
                20 * std::log10(rms(in, 48000) + 1e-9), 20 * std::log10(rms(out, 48000) + 1e-9), 20 * std::log10(peak(out, 48000) + 1e-9));
    CHECK(allFinite(out));
    CHECK_MSG(rms(out, 48000) > 1.0e-4f, "the plugin produced silence");

    // its state survives a reload into a new instance
    const std::string state = pluginGetState("test-slot");
    std::printf("    state: %zu base64 characters\n", state.size());
    CHECK(!state.empty());
    CHECK_MSG(pluginSetState("test-slot", state).empty(), "the plugin refused its own state");
    const json again = json::parse(pluginLoad("test-slot", path, classId, state, kRate, Engine::kMaxBlock));
    CHECK_MSG(again["ok"].get<bool>() && again.value("warning", std::string()).empty(), again.dump());
    CHECK(engine.setRig(rigWithPlugin("test-slot")).empty());
    const std::vector<float> out2 = play(engine, in);
    CHECK(allFinite(out2));
    CHECK_NEAR(20 * std::log10(rms(out2, 48000) + 1e-9), 20 * std::log10(rms(out, 48000) + 1e-9), 3.0);

    // another sample rate: the instance follows the rig's
    engine.prepareOffline(44100.0);
    const std::vector<float> out3 = play(engine, sine(220.0, 0.2f, 1.0, 44100.0));
    CHECK(allFinite(out3));
    CHECK_MSG(rms(out3, 22050) > 1.0e-4f, "silent after the sample-rate change");
    engine.prepareOffline(kRate);

    const json status = json::parse(pluginStatusJson());
    bool listed = false;
    for (const json& i : status["instances"])
        if (i["id"] == "test-slot") listed = i["active"].get<bool>();
    CHECK(listed);

    if (const char* window = std::getenv("BYBOBYLAB_TEST_PLUGIN_WINDOW")) {
        const std::string error = pluginShowEditor("test-slot");
        CHECK_MSG(error.empty(), error);
        std::printf("    window open for %s s\n", window);
        std::this_thread::sleep_for(std::chrono::seconds(std::atoi(window)));
        pluginHideEditor("test-slot");
    }

    // unloaded: the slot passes the signal through
    pluginUnload("test-slot");
    const std::vector<float> dry = sine(440.0, 0.25f, 0.5, kRate);
    const std::vector<float> through = play(engine, dry);
    CHECK_NEAR(peak(through, 12000), 0.25, 0.01);
    CHECK(engine.setRig(rigWithPlugin("test-slot")).find("passes the signal through") != std::string::npos);
}
