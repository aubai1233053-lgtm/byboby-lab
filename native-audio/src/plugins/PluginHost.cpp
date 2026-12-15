#include "PluginHost.h"

namespace bybobylab {
namespace {
class PassThrough final : public Effect {
public:
    void prepare(const ProcessContext&) override {}
    void process(float*, float*, int) override {}
};
}  // namespace

std::unique_ptr<Effect> createPassThroughEffect() { return std::make_unique<PassThrough>(); }
}  // namespace bybobylab

#if !BYBOBYLAB_ENABLE_VST3
// ------------------------------------------------------------------------------------------------
// Built without the VST3 SDK.
namespace bybobylab {
namespace {
const char* kNotCompiled = "This build of Byboby-lab does not include VST3 plugin hosting";
}
bool pluginHostingCompiled() { return false; }
std::string pluginScanJson(const std::string&) { return std::string(R"({"plugins":[],"failed":[],"error":")") + kNotCompiled + "\"}"; }
std::string pluginLoad(const std::string&, const std::string&, const std::string&, const std::string&, double, int) {
    return std::string(R"({"ok":false,"error":")") + kNotCompiled + "\"}";
}
void pluginUnload(const std::string&) {}
std::string pluginGetState(const std::string&) { return std::string(); }
std::string pluginSetState(const std::string&, const std::string&) { return kNotCompiled; }
std::string pluginShowEditor(const std::string&) { return kNotCompiled; }
void pluginHideEditor(const std::string&) {}
std::string pluginStatusJson() { return R"({"compiled":false,"instances":[]})"; }
void pluginShutdown() {}
std::unique_ptr<Effect> createPluginEffect(const std::string&, std::string& error) {
    error = kNotCompiled;
    return nullptr;
}
}  // namespace bybobylab

#else
// ------------------------------------------------------------------------------------------------
// VST3 hosting.
#include <windows.h>
#include <objbase.h>  // CoInitializeEx (left out by WIN32_LEAN_AND_MEAN)

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cstring>
#include <functional>
#include <map>
#include <mutex>
#include <thread>
#include <vector>

#include "../core/Realtime.h"
#include "json.hpp"
#include "pluginterfaces/base/funknownimpl.h"
#include "pluginterfaces/gui/iplugview.h"
#include "pluginterfaces/gui/iplugviewcontentscalesupport.h"
#include "pluginterfaces/vst/ivstaudioprocessor.h"
#include "pluginterfaces/vst/ivstcomponent.h"
#include "pluginterfaces/vst/ivsteditcontroller.h"
#include "pluginterfaces/vst/ivstmessage.h"
#include "pluginterfaces/vst/ivstprocesscontext.h"
#include "public.sdk/source/common/memorystream.h"
#include "public.sdk/source/vst/hosting/eventlist.h"
#include "public.sdk/source/vst/hosting/hostclasses.h"
#include "public.sdk/source/vst/hosting/module.h"
#include "public.sdk/source/vst/hosting/parameterchanges.h"
#include "public.sdk/source/vst/utility/stringconvert.h"

namespace bybobylab {
namespace {

using nlohmann::json;
using namespace Steinberg;
using Module = VST3::Hosting::Module;
using ClassInfo = VST3::Hosting::ClassInfo;

// ------------------------------------------------------------------------------------------------
// helpers

std::wstring widen(const std::string& s) {
    if (s.empty()) return std::wstring();
    const int n = MultiByteToWideChar(CP_UTF8, 0, s.data(), int(s.size()), nullptr, 0);
    std::wstring w(size_t(std::max(0, n)), L'\0');
    if (n > 0) MultiByteToWideChar(CP_UTF8, 0, s.data(), int(s.size()), &w[0], n);
    return w;
}

/// With the environment variable BYBOBYLAB_PLUGIN_TRACE set, every step of loading a plugin is written to
/// stderr before it is taken - so when a plugin crashes the process, the last line names the call it died in.
void trace(const std::string& plugin, const char* step) {
    static const bool on = std::getenv("BYBOBYLAB_PLUGIN_TRACE") != nullptr;
    if (!on) return;
    std::fprintf(stderr, "[plugin %lu ms] %s: %s\n", static_cast<unsigned long>(GetTickCount() % 1000000), plugin.c_str(), step);
    std::fflush(stderr);
}

const char* kB64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

std::string base64Encode(const std::vector<uint8_t>& in) {
    std::string out;
    out.reserve((in.size() + 2) / 3 * 4);
    size_t i = 0;
    for (; i + 2 < in.size(); i += 3) {
        const uint32_t v = uint32_t(in[i]) << 16 | uint32_t(in[i + 1]) << 8 | in[i + 2];
        for (int s = 18; s >= 0; s -= 6) out.push_back(kB64[(v >> s) & 63]);
    }
    if (i < in.size()) {
        uint32_t v = uint32_t(in[i]) << 16;
        if (i + 1 < in.size()) v |= uint32_t(in[i + 1]) << 8;
        out.push_back(kB64[(v >> 18) & 63]);
        out.push_back(kB64[(v >> 12) & 63]);
        out.push_back(i + 1 < in.size() ? kB64[(v >> 6) & 63] : '=');
        out.push_back('=');
    }
    return out;
}

bool base64Decode(const std::string& in, std::vector<uint8_t>& out) {
    int map[256];
    std::fill(std::begin(map), std::end(map), -1);
    for (int i = 0; i < 64; ++i) map[uint8_t(kB64[i])] = i;
    out.clear();
    uint32_t acc = 0;
    int bits = 0;
    for (char c : in) {
        if (c == '=' || c == '\r' || c == '\n' || c == ' ') continue;
        const int v = map[uint8_t(c)];
        if (v < 0) return false;
        acc = (acc << 6) | uint32_t(v);
        bits += 6;
        if (bits >= 8) {
            bits -= 8;
            out.push_back(uint8_t((acc >> bits) & 0xFF));
        }
    }
    return true;
}

/// Byboby-lab's own state container: "BBP1", component state, editor state (each with a 32-bit length).
std::vector<uint8_t> packState(const std::vector<uint8_t>& component, const std::vector<uint8_t>& controller) {
    std::vector<uint8_t> out{'B', 'B', 'P', '1'};
    auto put = [&out](const std::vector<uint8_t>& part) {
        const uint32_t n = uint32_t(part.size());
        for (int i = 0; i < 4; ++i) out.push_back(uint8_t(n >> (8 * i)));
        out.insert(out.end(), part.begin(), part.end());
    };
    put(component);
    put(controller);
    return out;
}

bool unpackState(const std::vector<uint8_t>& in, std::vector<uint8_t>& component, std::vector<uint8_t>& controller) {
    if (in.size() < 12 || std::memcmp(in.data(), "BBP1", 4) != 0) return false;
    size_t pos = 4;
    auto take = [&](std::vector<uint8_t>& part) {
        if (pos + 4 > in.size()) return false;
        uint32_t n = 0;
        for (int i = 0; i < 4; ++i) n |= uint32_t(in[pos + size_t(i)]) << (8 * i);
        pos += 4;
        if (pos + n > in.size()) return false;
        part.assign(in.begin() + std::ptrdiff_t(pos), in.begin() + std::ptrdiff_t(pos + n));
        pos += n;
        return true;
    };
    return take(component) && take(controller);
}

std::vector<uint8_t> streamBytes(MemoryStream& s) {
    int64 end = 0;
    s.tell(&end);
    const char* data = s.getData();
    if (!data || end <= 0) return {};
    return std::vector<uint8_t>(reinterpret_cast<const uint8_t*>(data), reinterpret_cast<const uint8_t*>(data) + end);
}

// ------------------------------------------------------------------------------------------------
// the plugin thread

constexpr UINT kRunMessage = WM_APP + 1;
constexpr UINT kRestartMessage = WM_APP + 2;

void restartPending();  // defined below: restarts instances that asked for it from another thread

class PluginThread {
public:
    static PluginThread& get() {
        static PluginThread* thread = new PluginThread();  // never destroyed: a joinable std::thread in a static would abort at exit
        return *thread;
    }

    /// Runs fn on the plugin thread and waits for it.
    ///
    /// The work is *posted* to the thread's message window, not sent: code running inside a SendMessage
    /// from another thread is "input-synchronous", and Windows refuses outgoing COM calls there
    /// (RPC_E_CANTCALLOUT_ININPUTSYNCCALL), which plugins that talk to COM while they start would trip over.
    /// A posted message runs from the normal message loop - and from the loops of modal dialogs, which
    /// dispatch window messages too.
    void run(const std::function<void()>& fn) {
        if (GetCurrentThreadId() == id_) {
            fn();
            return;
        }
        Task task{&fn, CreateEventW(nullptr, TRUE, FALSE, nullptr)};
        if (!task.done || !PostMessageW(hwnd_, kRunMessage, 0, reinterpret_cast<LPARAM>(&task))) {
            if (task.done) CloseHandle(task.done);
            SendMessageW(hwnd_, kRunMessage, 1, reinterpret_cast<LPARAM>(&fn));  // last resort: the old way
            return;
        }
        // while waiting, still answer messages other threads *send* to this one (as SendMessage did), so a
        // plugin that sends to every top-level window cannot hang on a waiting caller
        while (MsgWaitForMultipleObjects(1, &task.done, FALSE, INFINITE, QS_SENDMESSAGE) == WAIT_OBJECT_0 + 1) {
            MSG m;
            PeekMessageW(&m, nullptr, 0, 0, PM_NOREMOVE);  // dispatches pending sent messages, removes nothing
        }
        CloseHandle(task.done);
    }

    /// Asks the plugin thread to look at pending restarts; callable from any thread, never blocks.
    void postRestart() { PostMessageW(hwnd_, kRestartMessage, 0, 0); }

    bool isCurrent() const { return GetCurrentThreadId() == id_; }

private:
    PluginThread() {
        std::mutex m;
        std::condition_variable cv;
        bool started = false;
        thread_ = std::thread([&] {
            CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);  // plugin editors use COM (drag and drop, dialogs)
            WNDCLASSW wc{};
            wc.lpfnWndProc = &PluginThread::proc;
            wc.hInstance = GetModuleHandleW(nullptr);
            wc.lpszClassName = L"BybobyLabPluginThread";
            RegisterClassW(&wc);
            HWND hwnd = CreateWindowExW(0, wc.lpszClassName, L"", 0, 0, 0, 0, 0, HWND_MESSAGE, nullptr, wc.hInstance, nullptr);
            {
                std::lock_guard<std::mutex> lk(m);
                hwnd_ = hwnd;
                id_ = GetCurrentThreadId();
                started = true;
            }
            cv.notify_all();
            MSG msg;
            while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
                TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }
            CoUninitialize();
        });
        std::unique_lock<std::mutex> lk(m);
        cv.wait(lk, [&] { return started; });
        thread_.detach();  // lives as long as the process
    }

    struct Task {
        const std::function<void()>* fn;
        HANDLE done;
    };

    static LRESULT CALLBACK proc(HWND hwnd, UINT msg, WPARAM w, LPARAM l) {
        if (msg == kRunMessage) {
            // w == 0: a posted Task (the caller waits for its event); w == 1: a sent function
            const Task* task = w == 0 ? reinterpret_cast<const Task*>(l) : nullptr;
            const std::function<void()>* fn = task ? task->fn : reinterpret_cast<const std::function<void()>*>(l);
            try {
                (*fn)();
            } catch (...) {
                // a plugin threw: the caller sees whatever state was reached
            }
            if (task) SetEvent(task->done);
            return 0;
        }
        if (msg == kRestartMessage) {
            restartPending();
            return 0;
        }
        return DefWindowProcW(hwnd, msg, w, l);
    }

    std::thread thread_;
    HWND hwnd_ = nullptr;
    DWORD id_ = 0;
};

// ------------------------------------------------------------------------------------------------
// host objects

class BybobyLabHostApplication final : public Vst::HostApplication {
public:
    tresult PLUGIN_API getName(Vst::String128 name) override {
        return Vst::StringConvert::convert("Byboby-lab", name) ? kResultTrue : kInternalError;
    }
};

IPtr<Vst::HostApplication>& hostApplication() {
    static IPtr<Vst::HostApplication> host;  // created on the plugin thread on first use
    if (!host) host = owned(static_cast<Vst::HostApplication*>(new BybobyLabHostApplication()));
    return host;
}

struct ParamEdit {
    Vst::ParamID id;
    double value;
};

class Instance;

class ComponentHandler final : public U::Implements<U::Directly<Vst::IComponentHandler, Vst::IComponentHandler2>> {
public:
    explicit ComponentHandler(Instance* owner) : owner_(owner) {}
    void detach() { owner_.store(nullptr); }

    tresult PLUGIN_API beginEdit(Vst::ParamID) override { return kResultOk; }
    tresult PLUGIN_API performEdit(Vst::ParamID id, Vst::ParamValue value) override;
    tresult PLUGIN_API endEdit(Vst::ParamID) override { return kResultOk; }
    tresult PLUGIN_API restartComponent(int32 flags) override;
    tresult PLUGIN_API setDirty(TBool state) override;
    tresult PLUGIN_API requestOpenEditor(FIDString) override;
    tresult PLUGIN_API startGroupEdit() override { return kResultOk; }
    tresult PLUGIN_API finishGroupEdit() override { return kResultOk; }

private:
    std::atomic<Instance*> owner_;
};

class PlugFrame final : public U::Implements<U::Directly<IPlugFrame>> {
public:
    explicit PlugFrame(Instance* owner) : owner_(owner) {}
    void detach() { owner_ = nullptr; }
    tresult PLUGIN_API resizeView(IPlugView* view, ViewRect* newSize) override;

private:
    Instance* owner_;
};

LRESULT CALLBACK editorProc(HWND hwnd, UINT msg, WPARAM w, LPARAM l);

// ------------------------------------------------------------------------------------------------
// one plugin instance

class Instance {
public:
    std::string id, path, classId, name, vendor;
    std::atomic<int64_t> changes{0};
    std::atomic<int> latency{0};
    std::atomic<bool> restartRequested{false};

    ~Instance() {
        // normally destroyed already; otherwise the plugin must still be closed on its own thread
        if (module_) PluginThread::get().run([this] { destroy(); });
    }

    // ---------------------------------------------------------------- plugin thread
    bool create(const Module::Ptr& module, const ClassInfo& info, std::string& error) {
        module_ = module;
        classId = info.ID().toString();
        name = info.name();
        vendor = info.vendor();
        const auto& factory = module->getFactory();
        trace(name, "createInstance(IComponent)");
        component_ = factory.createInstance<Vst::IComponent>(info.ID());
        if (!component_) {
            error = "The plugin could not be created";
            return false;
        }
        trace(name, "component initialize");
        if (component_->initialize(hostApplication()) != kResultOk) {
            component_ = nullptr;
            error = "The plugin did not start (initialize failed)";
            return false;
        }
        processor_ = U::cast<Vst::IAudioProcessor>(component_);
        if (!processor_) {
            error = "The plugin is not an audio processor";
            return false;
        }
        // the editor part: either the same object or a separate one
        controller_ = U::cast<Vst::IEditController>(component_);
        if (controller_) {
            singleComponent_ = true;
        } else {
            TUID cid;
            if (component_->getControllerClassId(cid) == kResultTrue) {
                trace(name, "createInstance(IEditController)");
                controller_ = factory.createInstance<Vst::IEditController>(VST3::UID::fromTUID(cid));
                trace(name, "controller initialize");
                if (controller_ && controller_->initialize(hostApplication()) != kResultOk) controller_ = nullptr;
            }
        }
        if (controller_) {
            handler_ = owned(new ComponentHandler(this));
            trace(name, "setComponentHandler");
            controller_->setComponentHandler(handler_);
            if (!singleComponent_) {
                componentCP_ = U::cast<Vst::IConnectionPoint>(component_);
                controllerCP_ = U::cast<Vst::IConnectionPoint>(controller_);
                if (componentCP_ && controllerCP_) {
                    trace(name, "connect component <-> controller");
                    componentCP_->connect(controllerCP_);
                    controllerCP_->connect(componentCP_);
                }
                // the editor starts from the processor's state
                IPtr<MemoryStream> s = owned(new MemoryStream());
                trace(name, "component getState");
                if (component_->getState(s) == kResultOk) {
                    s->seek(0, IBStream::kIBSeekSet, nullptr);
                    trace(name, "controller setComponentState");
                    controller_->setComponentState(s);
                }
            }
        }
        return true;
    }

    /// Stops audio and releases everything; the object stays valid as a silent pass-through.
    void destroy() {
        if (!module_) return;
        trace(name, "destroy: stop audio");
        stopAudio();
        hideEditor();
        if (componentActive_) {
            trace(name, "destroy: setProcessing(false) / setActive(false)");
            processor_->setProcessing(false);
            component_->setActive(false);
            componentActive_ = false;
        }
        if (componentCP_ && controllerCP_) {
            trace(name, "destroy: disconnect");
            componentCP_->disconnect(controllerCP_);
            controllerCP_->disconnect(componentCP_);
        }
        componentCP_ = controllerCP_ = nullptr;
        if (controller_) {
            trace(name, "destroy: controller terminate");
            controller_->setComponentHandler(nullptr);
            if (!singleComponent_) controller_->terminate();
        }
        if (handler_) handler_->detach();
        handler_ = nullptr;
        controller_ = nullptr;
        processor_ = nullptr;
        trace(name, "destroy: component terminate");
        if (component_) component_->terminate();
        component_ = nullptr;
        trace(name, "destroy: release the module");
        module_.reset();
        trace(name, "destroy: done");
    }

    /// (Re)configures processing for a sample rate and block size. Audio must be stopped.
    bool configure(double sampleRate, int maxBlock, std::string& error) {
        if (!processor_) {
            error = "The plugin is not loaded";
            return false;
        }
        struct Flag {
            bool& f;
            explicit Flag(bool& x) : f(x) { f = true; }
            ~Flag() { f = false; }
        } busyConfiguring(configuring_);
        if (componentActive_) {
            processor_->setProcessing(false);
            component_->setActive(false);
            componentActive_ = false;
        }
        trace(name, "getBusCount");
        const int32 nIn = component_->getBusCount(Vst::kAudio, Vst::kInput);
        const int32 nOut = component_->getBusCount(Vst::kAudio, Vst::kOutput);
        if (nOut < 1) {
            error = "The plugin has no audio output";
            return false;
        }
        // the guitar path is stereo; take stereo in / out if the plugin agrees, otherwise mono in / stereo
        // out, otherwise mono, otherwise whatever it uses by default
        std::vector<Vst::SpeakerArrangement> ins(size_t(std::max<int32>(nIn, 1)), Vst::SpeakerArr::kStereo), outs(size_t(nOut), Vst::SpeakerArr::kStereo);
        for (int32 i = 0; i < nIn; ++i) processor_->getBusArrangement(Vst::kInput, i, ins[size_t(i)]);
        for (int32 i = 0; i < nOut; ++i) processor_->getBusArrangement(Vst::kOutput, i, outs[size_t(i)]);
        auto attempt = [&](Vst::SpeakerArrangement in, Vst::SpeakerArrangement out) {
            if (nIn > 0) ins[0] = in;
            outs[0] = out;
            return processor_->setBusArrangements(nIn > 0 ? ins.data() : nullptr, nIn, outs.data(), nOut) == kResultTrue;
        };
        trace(name, "setBusArrangements");
        if (!attempt(Vst::SpeakerArr::kStereo, Vst::SpeakerArr::kStereo) && !attempt(Vst::SpeakerArr::kMono, Vst::SpeakerArr::kStereo))
            attempt(Vst::SpeakerArr::kMono, Vst::SpeakerArr::kMono);

        if (processor_->canProcessSampleSize(Vst::kSample32) != kResultTrue) {
            error = "The plugin cannot process 32-bit audio";
            return false;
        }
        Vst::ProcessSetup setup{Vst::kRealtime, Vst::kSample32, maxBlock, sampleRate};
        trace(name, "setupProcessing");
        if (processor_->setupProcessing(setup) != kResultOk) {
            error = "The plugin does not accept " + std::to_string(int(sampleRate)) + " Hz";
            return false;
        }

        // buffers: bus 0 carries the guitar, other buses get silence in and a scratch buffer out
        const size_t block = size_t(maxBlock);
        for (auto* v : {&inL_, &inR_, &outL_, &outR_, &silent_, &scratch_}) v->assign(block, 0.0f);
        inBuses_.assign(size_t(nIn), Vst::AudioBusBuffers());
        outBuses_.assign(size_t(nOut), Vst::AudioBusBuffers());
        inPtrs_.assign(size_t(nIn), {});
        outPtrs_.assign(size_t(nOut), {});
        inChannels_ = outChannels_ = 0;
        trace(name, "getBusInfo / activateBus");
        for (int dir = 0; dir < 2; ++dir) {
            const bool input = dir == 0;
            const int32 count = input ? nIn : nOut;
            for (int32 b = 0; b < count; ++b) {
                Vst::BusInfo info{};
                component_->getBusInfo(Vst::kAudio, input ? Vst::kInput : Vst::kOutput, b, info);
                const int32 ch = std::max<int32>(0, info.channelCount);
                component_->activateBus(Vst::kAudio, input ? Vst::kInput : Vst::kOutput, b, b == 0);
                std::vector<float*>& ptrs = (input ? inPtrs_ : outPtrs_)[size_t(b)];
                ptrs.assign(size_t(std::max<int32>(ch, 1)), input ? silent_.data() : scratch_.data());
                if (b == 0 && ch >= 1) {
                    ptrs[0] = input ? inL_.data() : outL_.data();
                    if (ch >= 2) ptrs[1] = input ? inR_.data() : outR_.data();
                    (input ? inChannels_ : outChannels_) = ch;
                }
                Vst::AudioBusBuffers& bus = (input ? inBuses_ : outBuses_)[size_t(b)];
                bus.numChannels = ch;
                bus.silenceFlags = 0;
                bus.channelBuffers32 = ptrs.data();
            }
        }
        if (outChannels_ < 1) {
            error = "The plugin's main output has no channels";
            return false;
        }

        timing_ = Vst::ProcessContext();
        timing_.sampleRate = sampleRate;
        data_ = Vst::ProcessData();
        data_.processMode = Vst::kRealtime;
        data_.symbolicSampleSize = Vst::kSample32;
        data_.numInputs = nIn;
        data_.numOutputs = nOut;
        data_.inputs = nIn > 0 ? inBuses_.data() : nullptr;
        data_.outputs = outBuses_.data();
        data_.inputParameterChanges = &inChanges_;
        data_.outputParameterChanges = &outChanges_;
        data_.inputEvents = &inEvents_;
        data_.outputEvents = &outEvents_;
        data_.processContext = &timing_;

        trace(name, "setActive(true)");
        if (component_->setActive(true) != kResultOk) {
            error = "The plugin could not be switched on (setActive failed)";
            return false;
        }
        componentActive_ = true;
        trace(name, "setProcessing(true)");
        processor_->setProcessing(true);  // kNotImplemented is fine
        trace(name, "getLatencySamples");
        latency.store(int(processor_->getLatencySamples()));
        preparedRate_.store(sampleRate);
        preparedBlock_.store(maxBlock);
        return true;
    }

    /// After the plugin asked for a restart (latency or processing changed). Plugin thread.
    void restart() {
        if (configuring_) return;  // asked from inside setActive / setupProcessing: the setup under way covers it
        restartRequested.store(false);
        if (!componentActive_) return;
        stopAudio();
        std::string ignored;
        if (configure(preparedRate_.load(), preparedBlock_.load(), ignored)) startAudio();
    }

    std::vector<uint8_t> saveState() {
        if (!component_) return {};
        IPtr<MemoryStream> a = owned(new MemoryStream()), b = owned(new MemoryStream());
        std::vector<uint8_t> comp, ctrl;
        if (component_->getState(a) == kResultOk) comp = streamBytes(*a);
        if (controller_ && !singleComponent_ && controller_->getState(b) == kResultOk) ctrl = streamBytes(*b);
        return packState(comp, ctrl);
    }

    bool loadState(const std::vector<uint8_t>& packed, std::string& error) {
        std::vector<uint8_t> comp, ctrl;
        if (!unpackState(packed, comp, ctrl)) {
            error = "The stored plugin settings are not readable";
            return false;
        }
        if (!component_) {
            error = "The plugin is not loaded";
            return false;
        }
        if (!comp.empty()) {
            IPtr<MemoryStream> s = owned(new MemoryStream(comp.data(), TSize(comp.size())));
            if (component_->setState(s) != kResultOk) {
                error = "The plugin did not accept its stored settings";
                return false;
            }
            if (controller_ && !singleComponent_) {
                s->seek(0, IBStream::kIBSeekSet, nullptr);
                controller_->setComponentState(s);
            }
        }
        if (!ctrl.empty() && controller_ && !singleComponent_) {
            IPtr<MemoryStream> s = owned(new MemoryStream(ctrl.data(), TSize(ctrl.size())));
            controller_->setState(s);
        }
        return true;
    }

    bool hasEditor() {
        if (!controller_) return false;
        trace(name, "createView (probe)");
        IPtr<IPlugView> probe = owned(controller_->createView(Vst::ViewType::kEditor));
        return probe != nullptr;
    }

    std::string showEditor() {
        if (window_) {
            ShowWindow(window_, IsIconic(window_) ? SW_RESTORE : SW_SHOW);
            SetForegroundWindow(window_);
            return std::string();
        }
        if (!controller_) return "This plugin has no window of its own";
        view_ = owned(controller_->createView(Vst::ViewType::kEditor));
        if (!view_) return "This plugin has no window of its own";
        if (view_->isPlatformTypeSupported(kPlatformTypeHWND) != kResultTrue) {
            view_ = nullptr;
            return "The plugin's window does not support Windows";
        }
        static bool registered = false;
        if (!registered) {
            WNDCLASSEXW wc{};
            wc.cbSize = sizeof(wc);
            wc.lpfnWndProc = &editorProc;
            wc.hInstance = GetModuleHandleW(nullptr);
            wc.hCursor = LoadCursorW(nullptr, reinterpret_cast<LPCWSTR>(IDC_ARROW));
            wc.hbrBackground = reinterpret_cast<HBRUSH>(GetStockObject(BLACK_BRUSH));
            wc.lpszClassName = L"BybobyLabPluginWindow";
            RegisterClassExW(&wc);
            registered = true;
        }
        resizable_ = view_->canResize() == kResultTrue;
        style_ = resizable_ ? WS_OVERLAPPEDWINDOW : (WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX);
        ViewRect size;
        if (view_->getSize(&size) != kResultTrue || size.getWidth() <= 0 || size.getHeight() <= 0) size = ViewRect(0, 0, 800, 600);
        RECT frame = outerRect(size.getWidth(), size.getHeight());
        const std::wstring title = widen(name + " - Byboby-lab");
        window_ = CreateWindowExW(WS_EX_APPWINDOW, L"BybobyLabPluginWindow", title.c_str(), style_, CW_USEDEFAULT, CW_USEDEFAULT,
                                  frame.right - frame.left, frame.bottom - frame.top, nullptr, nullptr, GetModuleHandleW(nullptr), this);
        if (!window_) {
            view_ = nullptr;
            return "The plugin window could not be created";
        }
        frame_ = owned(new PlugFrame(this));
        view_->setFrame(frame_);
        applyScale();
        if (view_->attached(reinterpret_cast<void*>(window_), kPlatformTypeHWND) != kResultOk) {
            view_->setFrame(nullptr);
            view_ = nullptr;
            DestroyWindow(window_);
            window_ = nullptr;
            return "The plugin could not open its window";
        }
        if (view_->getSize(&size) == kResultTrue && size.getWidth() > 0 && size.getHeight() > 0) fitWindow(size);
        ShowWindow(window_, SW_SHOW);
        SetForegroundWindow(window_);
        return std::string();
    }

    void hideEditor() {
        if (view_) {
            trace(name, "close window: view removed");
            view_->removed();
            view_->setFrame(nullptr);
            view_ = nullptr;
        }
        if (frame_) frame_->detach();
        frame_ = nullptr;
        if (window_) {
            HWND w = window_;
            window_ = nullptr;
            DestroyWindow(w);
        }
    }

    bool editorOpen() const { return window_ != nullptr; }

    tresult resizeFromPlugin(IPlugView* view, ViewRect* newSize) {
        if (!window_ || !newSize || view != view_.get()) return kResultFalse;
        fitWindow(*newSize);
        view->onSize(newSize);
        return kResultTrue;
    }

    LRESULT windowMessage(HWND hwnd, UINT msg, WPARAM w, LPARAM l) {
        switch (msg) {
        case WM_CLOSE:
            hideEditor();
            return 0;
        case WM_SIZE:
            if (view_ && !resizing_ && w != SIZE_MINIMIZED && resizable_) {
                RECT rc;
                GetClientRect(hwnd, &rc);
                ViewRect r(0, 0, rc.right, rc.bottom);
                view_->checkSizeConstraint(&r);
                view_->onSize(&r);
            }
            break;
        case WM_DPICHANGED: {
            applyScale();
            const RECT* suggested = reinterpret_cast<const RECT*>(l);
            SetWindowPos(hwnd, nullptr, suggested->left, suggested->top, suggested->right - suggested->left, suggested->bottom - suggested->top,
                         SWP_NOZORDER | SWP_NOACTIVATE);
            return 0;
        }
        default:
            break;
        }
        return DefWindowProcW(hwnd, msg, w, l);
    }

    // ---------------------------------------------------------------- control threads
    /// Makes sure processing is set up for this rate and block size. Returns "" or an error.
    std::string ensurePrepared(double sampleRate, int maxBlock) {
        if (active_.load() && preparedRate_.load() == sampleRate && preparedBlock_.load() >= maxBlock) return std::string();
        std::string error;
        PluginThread::get().run([&] {
            if (!component_) {
                error = "The plugin is not loaded";
                return;
            }
            stopAudio();
            if (configure(sampleRate, std::max(maxBlock, preparedBlock_.load()), error)) startAudio();
        });
        return error;
    }

    void queueEdit(Vst::ParamID pid, double value) {
        {
            std::lock_guard<std::mutex> lk(editMutex_);  // plugins may call performEdit from more than one thread
            edits_.push({pid, value});
        }
        changes.fetch_add(1);
    }

    bool active() const { return active_.load(); }

    /// Lets the audio thread use the plugin after configure(). Plugin thread.
    void start() { startAudio(); }

    // ---------------------------------------------------------------- audio thread
    void process(float* l, float* r, int n, float bpm) {
        busy_.store(true);
        if (!active_.load() || n > preparedBlock_.load(std::memory_order_relaxed) || n <= 0) {
            busy_.store(false);
            return;  // not running: the slot passes the signal through
        }
        inChanges_.clearQueue();
        outChanges_.clearQueue();
        inEvents_.clear();
        outEvents_.clear();
        ParamEdit e;
        while (edits_.pop(e)) {
            int32 queueIndex = 0, pointIndex = 0;
            if (Vst::IParamValueQueue* q = inChanges_.addParameterData(e.id, queueIndex)) q->addPoint(0, e.value, pointIndex);
        }
        const size_t bytes = size_t(n) * sizeof(float);
        if (inChannels_ >= 2) {
            std::memcpy(inL_.data(), l, bytes);
            std::memcpy(inR_.data(), r, bytes);
        } else if (inChannels_ == 1) {
            for (int i = 0; i < n; ++i) inL_[size_t(i)] = 0.5f * (l[i] + r[i]);
        }
        for (auto& b : inBuses_) b.silenceFlags = 0;
        for (auto& b : outBuses_) b.silenceFlags = 0;
        timing_.state = Vst::ProcessContext::kTempoValid | Vst::ProcessContext::kTimeSigValid | Vst::ProcessContext::kContTimeValid;
        timing_.tempo = bpm;
        timing_.timeSigNumerator = 4;
        timing_.timeSigDenominator = 4;
        timing_.projectTimeSamples = samplePos_;
        timing_.continousTimeSamples = samplePos_;
        data_.numSamples = n;
        processor_->process(data_);
        samplePos_ += n;
        if (outChannels_ >= 2) {
            std::memcpy(l, outL_.data(), bytes);
            std::memcpy(r, outR_.data(), bytes);
        } else {
            std::memcpy(l, outL_.data(), bytes);
            std::memcpy(r, outL_.data(), bytes);
        }
        busy_.store(false);
    }

private:
    /// Waits until process() is not running and keeps it from starting (sequentially consistent with the
    /// audio thread's busy_ / active_ pair). Never called on the audio thread.
    void stopAudio() {
        active_.store(false);
        while (busy_.load()) std::this_thread::yield();
    }
    void startAudio() { active_.store(componentActive_); }

    RECT outerRect(int width, int height) const {
        RECT rc{0, 0, width, height};
        AdjustWindowRectEx(&rc, style_, FALSE, WS_EX_APPWINDOW);
        return rc;
    }

    void fitWindow(const ViewRect& size) {
        if (!window_) return;
        const RECT rc = outerRect(size.getWidth(), size.getHeight());
        resizing_ = true;
        SetWindowPos(window_, nullptr, 0, 0, rc.right - rc.left, rc.bottom - rc.top, SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE);
        resizing_ = false;
    }

    void applyScale() {
        if (!view_ || !window_) return;
        using GetDpiForWindowFn = UINT(WINAPI*)(HWND);
        static auto getDpi = reinterpret_cast<GetDpiForWindowFn>(reinterpret_cast<void*>(GetProcAddress(GetModuleHandleW(L"user32.dll"), "GetDpiForWindow")));
        const UINT dpi = getDpi ? getDpi(window_) : 96;
        if (auto scale = U::cast<IPlugViewContentScaleSupport>(view_)) scale->setContentScaleFactor(float(dpi) / 96.0f);
    }

    Module::Ptr module_;
    IPtr<Vst::IComponent> component_;
    IPtr<Vst::IAudioProcessor> processor_;
    IPtr<Vst::IEditController> controller_;
    bool singleComponent_ = false;
    IPtr<Vst::IConnectionPoint> componentCP_, controllerCP_;
    IPtr<ComponentHandler> handler_;
    IPtr<IPlugView> view_;
    IPtr<PlugFrame> frame_;
    HWND window_ = nullptr;
    DWORD style_ = 0;
    bool resizable_ = false, resizing_ = false, configuring_ = false;

    // processing; written on the plugin thread while audio is stopped
    bool componentActive_ = false;
    std::atomic<double> preparedRate_{0.0};
    std::atomic<int> preparedBlock_{0};
    int inChannels_ = 0, outChannels_ = 0;
    std::vector<float> inL_, inR_, outL_, outR_, silent_, scratch_;
    std::vector<Vst::AudioBusBuffers> inBuses_, outBuses_;
    std::vector<std::vector<float*>> inPtrs_, outPtrs_;
    Vst::ParameterChanges inChanges_{64}, outChanges_{64};
    Vst::EventList inEvents_{64}, outEvents_{64};
    Vst::ProcessContext timing_{};
    Vst::ProcessData data_{};
    int64_t samplePos_ = 0;
    std::atomic<bool> active_{false}, busy_{false};
    SpscQueue<ParamEdit> edits_{1024};
    std::mutex editMutex_;
};

tresult PLUGIN_API ComponentHandler::performEdit(Vst::ParamID id, Vst::ParamValue value) {
    if (Instance* o = owner_.load()) o->queueEdit(id, value);
    return kResultOk;
}

tresult PLUGIN_API ComponentHandler::restartComponent(int32 flags) {
    Instance* o = owner_.load();
    if (!o) return kResultFalse;
    o->changes.fetch_add(1);
    if (flags & (Vst::kLatencyChanged | Vst::kIoChanged | Vst::kReloadComponent)) {
        // restarting means waiting for the audio thread, which must not happen on the audio thread itself
        o->restartRequested.store(true);
        if (PluginThread::get().isCurrent()) o->restart();
        else PluginThread::get().postRestart();
    }
    return kResultOk;
}

tresult PLUGIN_API ComponentHandler::setDirty(TBool state) {
    if (Instance* o = owner_.load(); o && state) o->changes.fetch_add(1);
    return kResultOk;
}

tresult PLUGIN_API ComponentHandler::requestOpenEditor(FIDString) {
    if (Instance* o = owner_.load()) {
        if (PluginThread::get().isCurrent()) o->showEditor();
    }
    return kResultOk;
}

tresult PLUGIN_API PlugFrame::resizeView(IPlugView* view, ViewRect* newSize) { return owner_ ? owner_->resizeFromPlugin(view, newSize) : kResultFalse; }

LRESULT CALLBACK editorProc(HWND hwnd, UINT msg, WPARAM w, LPARAM l) {
    if (msg == WM_NCCREATE) {
        auto* cs = reinterpret_cast<CREATESTRUCTW*>(l);
        SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(cs->lpCreateParams));
    }
    auto* instance = reinterpret_cast<Instance*>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
    return instance ? instance->windowMessage(hwnd, msg, w, l) : DefWindowProcW(hwnd, msg, w, l);
}

// ------------------------------------------------------------------------------------------------
// the registry

struct Registry {
    std::mutex mutex;  // guards instances
    std::map<std::string, std::shared_ptr<Instance>> instances;
    std::map<std::string, Module::Ptr> modules;  // plugin thread only
};

Registry& registry() {
    static Registry* r = new Registry();  // never destroyed, like the plugin thread
    return *r;
}

std::shared_ptr<Instance> findInstance(const std::string& id) {
    Registry& reg = registry();
    std::lock_guard<std::mutex> lk(reg.mutex);
    auto it = reg.instances.find(id);
    return it == reg.instances.end() ? nullptr : it->second;
}

void restartPending() {
    std::vector<std::shared_ptr<Instance>> list;
    {
        Registry& reg = registry();
        std::lock_guard<std::mutex> lk(reg.mutex);
        for (auto& kv : reg.instances) list.push_back(kv.second);
    }
    for (auto& i : list)
        if (i->restartRequested.load()) i->restart();
}

/// Plugin thread. Loads a module once and keeps it while it is in use.
Module::Ptr moduleFor(const std::string& path, std::string& error) {
    Registry& reg = registry();
    auto it = reg.modules.find(path);
    if (it != reg.modules.end()) return it->second;
    Module::Ptr module = Module::create(path, error);
    if (!module) {
        if (error.empty()) error = "The plugin file could not be loaded";
        return nullptr;
    }
    module->getFactory().setHostContext(hostApplication());
    reg.modules[path] = module;
    return module;
}

/// Plugin thread. Unloads modules no instance uses (after a scan).
void releaseUnusedModules() {
    Registry& reg = registry();
    std::vector<std::string> used;
    {
        std::lock_guard<std::mutex> lk(reg.mutex);
        for (auto& kv : reg.instances) used.push_back(kv.second->path);
    }
    for (auto it = reg.modules.begin(); it != reg.modules.end();) {
        if (std::find(used.begin(), used.end(), it->first) == used.end()) it = reg.modules.erase(it);
        else ++it;
    }
}

bool isEffectClass(const ClassInfo& c) {
    if (c.category() != kVstAudioEffectClass) return false;
    const std::string sub = c.subCategoriesString();
    return sub.find("Instrument") == std::string::npos || sub.find("Fx") != std::string::npos;
}

json classJson(const std::string& path, const ClassInfo& c) {
    return {{"path", path}, {"name", c.name()}, {"vendor", c.vendor()}, {"version", c.version()}, {"classId", c.ID().toString()},
            {"subCategories", c.subCategoriesString()}};
}

class PluginEffect final : public Effect {
public:
    explicit PluginEffect(std::shared_ptr<Instance> instance) : instance_(std::move(instance)) {}
    void prepare(const ProcessContext& ctx) override {
        bpm_ = ctx.bpm;
        instance_->ensurePrepared(ctx.sampleRate, ctx.maxBlock);
    }
    void process(float* l, float* r, int n) override { instance_->process(l, r, n, bpm_ ? bpm_->load(std::memory_order_relaxed) : 120.0f); }

private:
    std::shared_ptr<Instance> instance_;
    const std::atomic<float>* bpm_ = nullptr;
};

}  // namespace

// ------------------------------------------------------------------------------------------------
// public functions

bool pluginHostingCompiled() { return true; }

std::string pluginScanJson(const std::string& extraPathsJson) {
    json plugins = json::array(), failed = json::array();
    PluginThread::get().run([&] {
        // one spelling per file: Windows separators, compared without regard to case
        auto normal = [](std::string p) {
            std::replace(p.begin(), p.end(), '/', '\\');
            return p;
        };
        auto lower = [](std::string p) {
            for (char& c : p) c = char(std::tolower(static_cast<unsigned char>(c)));
            return p;
        };
        Module::PathList paths, keys;
        auto add = [&](const std::string& raw) {
            const std::string p = normal(raw);
            if (std::find(keys.begin(), keys.end(), lower(p)) != keys.end()) return;
            keys.push_back(lower(p));
            paths.push_back(p);
        };
        for (const std::string& p : Module::getModulePaths()) add(p);
        const json extra = json::parse(extraPathsJson.empty() ? std::string("[]") : extraPathsJson, nullptr, false);
        if (extra.is_array())
            for (const json& p : extra)
                if (p.is_string()) add(p.get<std::string>());
        for (const std::string& path : paths) {
            std::string error;
            Module::Ptr module = moduleFor(path, error);
            if (!module) {
                failed.push_back({{"path", path}, {"error", error}});
                continue;
            }
            for (const ClassInfo& c : module->getFactory().classInfos())
                if (isEffectClass(c)) plugins.push_back(classJson(path, c));
        }
        releaseUnusedModules();
    });
    return json({{"plugins", plugins}, {"failed", failed}}).dump();
}

std::string pluginLoad(const std::string& id, const std::string& path, const std::string& classId, const std::string& stateBase64,
                       double sampleRate, int maxBlock) {
    if (id.empty()) return json({{"ok", false}, {"error", "No instance id"}}).dump();
    std::vector<uint8_t> state;
    if (!stateBase64.empty() && !base64Decode(stateBase64, state)) return json({{"ok", false}, {"error", "The stored plugin settings are damaged"}}).dump();
    json result;
    PluginThread::get().run([&] {
        std::string error;
        Module::Ptr module = moduleFor(path, error);
        if (!module) {
            result = {{"ok", false}, {"error", error}};
            return;
        }
        const ClassInfo* chosen = nullptr;
        auto classes = module->getFactory().classInfos();
        for (const ClassInfo& c : classes)
            if (isEffectClass(c) && (classId.empty() || c.ID().toString() == classId)) {
                chosen = &c;
                break;
            }
        if (!chosen) {
            result = {{"ok", false}, {"error", "The plugin file does not contain this effect"}};
            return;
        }
        auto instance = std::make_shared<Instance>();
        instance->id = id;
        instance->path = path;
        if (!instance->create(module, *chosen, error) || !instance->configure(sampleRate, maxBlock, error)) {
            instance->destroy();
            result = {{"ok", false}, {"error", error}};
            return;
        }
        std::string warning;
        trace(instance->name, "load state");
        if (!state.empty() && !instance->loadState(state, warning)) warning = "The plugin started with its default settings: " + warning;
        const bool editor = instance->hasEditor();
        std::shared_ptr<Instance> previous;
        {
            Registry& reg = registry();
            std::lock_guard<std::mutex> lk(reg.mutex);
            previous = reg.instances[id];
            reg.instances[id] = instance;
        }
        if (previous) previous->destroy();  // a rig still holding it hears a pass-through until it is rebuilt
        instance->start();
        result = {{"ok", true}, {"name", instance->name}, {"vendor", instance->vendor}, {"classId", instance->classId},
                  {"latency", instance->latency.load()}, {"hasEditor", editor}, {"warning", warning}};
    });
    if (result.is_null()) result = {{"ok", false}, {"error", "The plugin crashed while loading"}};
    return result.dump();
}

void pluginUnload(const std::string& id) {
    std::shared_ptr<Instance> instance;
    {
        Registry& reg = registry();
        std::lock_guard<std::mutex> lk(reg.mutex);
        auto it = reg.instances.find(id);
        if (it == reg.instances.end()) return;
        instance = it->second;
        reg.instances.erase(it);
    }
    PluginThread::get().run([&] {
        instance->destroy();
        instance.reset();
        releaseUnusedModules();
    });
}

std::string pluginGetState(const std::string& id) {
    auto instance = findInstance(id);
    if (!instance) return std::string();
    std::vector<uint8_t> state;
    PluginThread::get().run([&] { state = instance->saveState(); });
    return state.empty() ? std::string() : base64Encode(state);
}

std::string pluginSetState(const std::string& id, const std::string& stateBase64) {
    auto instance = findInstance(id);
    if (!instance) return "No plugin is loaded under this id";
    std::vector<uint8_t> state;
    if (!base64Decode(stateBase64, state)) return "The stored plugin settings are damaged";
    std::string error;
    PluginThread::get().run([&] { instance->loadState(state, error); });
    return error;
}

std::string pluginShowEditor(const std::string& id) {
    auto instance = findInstance(id);
    if (!instance) return "No plugin is loaded under this id";
    std::string error;
    PluginThread::get().run([&] { error = instance->showEditor(); });
    return error;
}

void pluginHideEditor(const std::string& id) {
    auto instance = findInstance(id);
    if (instance) PluginThread::get().run([&] { instance->hideEditor(); });
}

std::string pluginStatusJson() {
    std::vector<std::shared_ptr<Instance>> list;
    {
        Registry& reg = registry();
        std::lock_guard<std::mutex> lk(reg.mutex);
        for (auto& kv : reg.instances) list.push_back(kv.second);
    }
    json instances = json::array();
    PluginThread::get().run([&] {
        for (auto& i : list)
            instances.push_back({{"id", i->id}, {"name", i->name}, {"vendor", i->vendor}, {"path", i->path}, {"classId", i->classId},
                                 {"latency", i->latency.load()}, {"editorOpen", i->editorOpen()}, {"changes", i->changes.load()},
                                 {"active", i->active()}});
    });
    return json({{"compiled", true}, {"instances", instances}}).dump();
}

void pluginShutdown() {
    std::map<std::string, std::shared_ptr<Instance>> all;
    {
        Registry& reg = registry();
        std::lock_guard<std::mutex> lk(reg.mutex);
        all.swap(reg.instances);
    }
    PluginThread::get().run([&] {
        for (auto& kv : all) kv.second->destroy();
        all.clear();
        registry().modules.clear();
    });
}

std::unique_ptr<Effect> createPluginEffect(const std::string& id, std::string& error) {
    auto instance = findInstance(id);
    if (!instance) {
        error = "The plugin for this pedal is not loaded";
        return nullptr;
    }
    return std::make_unique<PluginEffect>(std::move(instance));
}

}  // namespace bybobylab
#endif
