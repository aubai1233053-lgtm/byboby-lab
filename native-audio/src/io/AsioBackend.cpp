// Byboby-lab - ASIO host backend.
//
// Built only when the Steinberg ASIO SDK is available (BYBOBYLAB_ENABLE_ASIO). The SDK is dual licensed
// (Steinberg proprietary licence / GPLv3) - see docs/AUDIO_DRIVERS.md.
//
// ASIO drivers are apartment-threaded COM objects, so every call into the driver is made from one
// dedicated thread that owns a message pump. The driver calls bufferSwitch() on its own real-time thread.
#include "AudioBackend.h"

#if BYBOBYLAB_ENABLE_ASIO

#include <windows.h>

#include <objbase.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstring>
#include <functional>
#include <map>
#include <thread>

#include "AudioFile.h"

#pragma pack(push, 4)
#include "iasiodrv.h"
#pragma pack(pop)

namespace bybobylab {
namespace {

constexpr int kMaxChannels = 16;
constexpr UINT kInvokeMessage = WM_APP + 71;

/// Single-threaded COM apartment with a message loop; runs closures synchronously.
class StaThread {
public:
    StaThread() {
        ready_ = CreateEventW(nullptr, TRUE, FALSE, nullptr);
        thread_ = std::thread([this] { run(); });
        WaitForSingleObject(ready_, INFINITE);
    }
    ~StaThread() {
        PostThreadMessageW(threadId_, WM_QUIT, 0, 0);
        if (thread_.joinable()) thread_.join();
        CloseHandle(ready_);
    }
    void invoke(const std::function<void()>& fn) {
        if (GetCurrentThreadId() == threadId_) {
            fn();
            return;
        }
        HANDLE done = CreateEventW(nullptr, TRUE, FALSE, nullptr);
        PostThreadMessageW(threadId_, kInvokeMessage, WPARAM(done), LPARAM(&fn));
        WaitForSingleObject(done, INFINITE);
        CloseHandle(done);
    }
    HWND window() const { return window_; }

private:
    void run() {
        threadId_ = GetCurrentThreadId();
        CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
        MSG msg;
        PeekMessageW(&msg, nullptr, WM_USER, WM_USER, PM_NOREMOVE);  // force creation of the message queue
        window_ = CreateWindowExW(0, L"STATIC", L"Byboby-lab ASIO host", 0, 0, 0, 0, 0, HWND_MESSAGE, nullptr, nullptr, nullptr);
        SetEvent(ready_);
        while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
            if (msg.hwnd == nullptr && msg.message == kInvokeMessage) {
                (*reinterpret_cast<const std::function<void()>*>(msg.lParam))();
                SetEvent(HANDLE(msg.wParam));
            } else {
                TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }
        }
        if (window_) DestroyWindow(window_);
        CoUninitialize();
    }
    std::thread thread_;
    DWORD threadId_ = 0;
    HANDLE ready_ = nullptr;
    HWND window_ = nullptr;
};

struct DriverEntry {
    std::string name;
    std::wstring clsid;
};

std::vector<DriverEntry> registeredDrivers() {
    std::vector<DriverEntry> list;
    HKEY root = nullptr;
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, L"SOFTWARE\\ASIO", 0, KEY_READ, &root) != ERROR_SUCCESS) return list;
    for (DWORD i = 0;; ++i) {
        wchar_t key[256];
        DWORD len = 256;
        if (RegEnumKeyExW(root, i, key, &len, nullptr, nullptr, nullptr, nullptr) != ERROR_SUCCESS) break;
        HKEY sub = nullptr;
        if (RegOpenKeyExW(root, key, 0, KEY_READ, &sub) != ERROR_SUCCESS) continue;
        wchar_t clsid[128];
        DWORD size = sizeof(clsid), type = 0;
        if (RegQueryValueExW(sub, L"CLSID", nullptr, &type, reinterpret_cast<LPBYTE>(clsid), &size) == ERROR_SUCCESS && type == REG_SZ) {
            clsid[127] = 0;
            list.push_back({narrow(key), clsid});
        }
        RegCloseKey(sub);
    }
    RegCloseKey(root);
    return list;
}

IASIO* createDriver(const std::wstring& clsidText) {
    CLSID clsid;
    if (FAILED(CLSIDFromString(clsidText.c_str(), &clsid))) return nullptr;
    IASIO* driver = nullptr;
    // ASIO convention: the driver's class id doubles as its interface id
    if (FAILED(CoCreateInstance(clsid, nullptr, CLSCTX_INPROC_SERVER, clsid, reinterpret_cast<void**>(&driver)))) return nullptr;
    return driver;
}

std::vector<int> bufferSizeList(long mn, long mx, long preferred, long granularity) {
    std::vector<int> sizes;
    if (mn <= 0 || mx < mn) {
        if (preferred > 0) sizes.push_back(int(preferred));
        return sizes;
    }
    if (granularity == -1) {
        for (long s = mn; s <= mx && sizes.size() < 32; s *= 2) sizes.push_back(int(s));
    } else if (granularity > 0) {
        long step = granularity;
        while ((mx - mn) / step > 48) step *= 2;  // keep the list usable for drivers with tiny granularity
        for (long s = mn; s <= mx; s += step) sizes.push_back(int(s));
    }
    if (preferred > 0 && std::find(sizes.begin(), sizes.end(), int(preferred)) == sizes.end()) sizes.push_back(int(preferred));
    std::sort(sizes.begin(), sizes.end());
    return sizes;
}

int bytesPerSample(long type) {
    switch (type) {
        case ASIOSTInt16LSB: return 2;
        case ASIOSTInt24LSB: return 3;
        case ASIOSTInt32LSB:
        case ASIOSTFloat32LSB:
        case ASIOSTInt32LSB16:
        case ASIOSTInt32LSB18:
        case ASIOSTInt32LSB20:
        case ASIOSTInt32LSB24: return 4;
        case ASIOSTFloat64LSB: return 8;
        default: return 0;  // big-endian and DSD formats are not used by Windows drivers
    }
}

double integerScale(long type) {
    switch (type) {
        case ASIOSTInt32LSB16: return 32768.0;
        case ASIOSTInt32LSB18: return 131072.0;
        case ASIOSTInt32LSB20: return 524288.0;
        case ASIOSTInt32LSB24: return 8388608.0;
        default: return 2147483648.0;
    }
}

void toFloat(const void* src, long type, float* dst, int stride, int frames) {
    switch (type) {
        case ASIOSTInt16LSB: {
            const int16_t* s = static_cast<const int16_t*>(src);
            for (int i = 0; i < frames; ++i) dst[i * stride] = float(s[i]) * (1.0f / 32768.0f);
            break;
        }
        case ASIOSTInt24LSB: {
            const uint8_t* s = static_cast<const uint8_t*>(src);
            for (int i = 0; i < frames; ++i) {
                const int32_t v = (int32_t(s[i * 3]) << 8) | (int32_t(s[i * 3 + 1]) << 16) | (int32_t(s[i * 3 + 2]) << 24);
                dst[i * stride] = float(v >> 8) * (1.0f / 8388608.0f);
            }
            break;
        }
        case ASIOSTFloat32LSB: {
            const float* s = static_cast<const float*>(src);
            for (int i = 0; i < frames; ++i) dst[i * stride] = s[i];
            break;
        }
        case ASIOSTFloat64LSB: {
            const double* s = static_cast<const double*>(src);
            for (int i = 0; i < frames; ++i) dst[i * stride] = float(s[i]);
            break;
        }
        default: {
            const int32_t* s = static_cast<const int32_t*>(src);
            const float k = float(1.0 / integerScale(type));
            for (int i = 0; i < frames; ++i) dst[i * stride] = float(s[i]) * k;
            break;
        }
    }
}

void fromFloat(const float* src, int stride, void* dst, long type, int frames) {
    auto clip = [](float v) { return v < -1.0f ? -1.0f : (v > 1.0f ? 1.0f : v); };
    switch (type) {
        case ASIOSTInt16LSB: {
            int16_t* d = static_cast<int16_t*>(dst);
            for (int i = 0; i < frames; ++i) d[i] = int16_t(std::lrintf(clip(src[i * stride]) * 32767.0f));
            break;
        }
        case ASIOSTInt24LSB: {
            uint8_t* d = static_cast<uint8_t*>(dst);
            for (int i = 0; i < frames; ++i) {
                const int32_t v = int32_t(std::lrintf(clip(src[i * stride]) * 8388607.0f));
                d[i * 3] = uint8_t(v & 0xFF);
                d[i * 3 + 1] = uint8_t((v >> 8) & 0xFF);
                d[i * 3 + 2] = uint8_t((v >> 16) & 0xFF);
            }
            break;
        }
        case ASIOSTFloat32LSB: {
            float* d = static_cast<float*>(dst);
            for (int i = 0; i < frames; ++i) d[i] = clip(src[i * stride]);
            break;
        }
        case ASIOSTFloat64LSB: {
            double* d = static_cast<double*>(dst);
            for (int i = 0; i < frames; ++i) d[i] = double(clip(src[i * stride]));
            break;
        }
        default: {
            int32_t* d = static_cast<int32_t*>(dst);
            const double k = integerScale(type) - 1.0;
            for (int i = 0; i < frames; ++i) d[i] = int32_t(std::llrint(double(clip(src[i * stride])) * k));
            break;
        }
    }
}

class AsioBackend;
AsioBackend* g_active = nullptr;  // ASIO callbacks carry no user pointer: one driver may be open at a time

class AsioBackend final : public AudioBackend {
public:
    ~AsioBackend() override { close(); }
    std::string name() const override { return "ASIO"; }
    bool isOpen() const override { return open_; }

    std::vector<BackendDevice> enumerate(std::string& error) override {
        std::vector<BackendDevice> out;
        for (const DriverEntry& e : registeredDrivers()) {
            BackendDevice d;
            const std::string id = narrow(e.clsid);
            if (open_ && id == openId_) {
                d = openDescription_;  // never instantiate the running driver a second time
            } else {
                sta_.invoke([&] { d = probe(e); });
            }
            out.push_back(d);
        }
        (void)error;
        return out;
    }

    bool open(const DeviceConfig& config, AudioCallback* callback, OpenedStream& opened, std::string& error) override {
        close();
        const std::string id = !config.outputId.empty() ? config.outputId : config.inputId;
        DriverEntry entry;
        for (const DriverEntry& e : registeredDrivers())
            if (narrow(e.clsid) == id) entry = e;
        if (entry.clsid.empty()) {
            error = "The selected ASIO driver is not installed";
            return false;
        }
        bool ok = false;
        sta_.invoke([&] { ok = openOnSta(entry, config, callback, opened, error); });
        if (ok) {
            openId_ = id;
            open_ = true;
        }
        return ok;
    }

    void close() override {
        if (!driver_) return;
        closing_.store(true);
        sta_.invoke([&] {
            driver_->stop();
            driver_->disposeBuffers();
            g_active = nullptr;
            driver_->Release();
            driver_ = nullptr;
        });
        open_ = false;
        callback_ = nullptr;
    }

    bool showControlPanel() override {
        if (!driver_) return false;
        bool ok = false;
        sta_.invoke([&] { ok = driver_->controlPanel() == ASE_OK; });
        return ok;
    }

private:
    BackendDevice probe(const DriverEntry& e) {
        BackendDevice d;
        d.backend = "asio";
        d.id = narrow(e.clsid);
        d.name = e.name;
        d.isInput = d.isOutput = true;
        IASIO* drv = createDriver(e.clsid);
        if (!drv) {
            d.available = false;
            d.status = "The driver could not be loaded";
            return d;
        }
        if (!drv->init(sta_.window())) {
            char msg[256] = {0};
            drv->getErrorMessage(msg);
            d.available = false;
            d.status = msg[0] ? msg : "The driver could not initialise its device (not connected or in use)";
            drv->Release();
            return d;
        }
        describeDriver(drv, d);
        drv->Release();
        return d;
    }

    static void describeDriver(IASIO* drv, BackendDevice& d) {
        long in = 0, out = 0;
        drv->getChannels(&in, &out);
        d.inputChannels = int(std::min<long>(in, kMaxChannels));
        d.outputChannels = int(std::min<long>(out, kMaxChannels));
        d.isInput = in > 0;
        d.isOutput = out > 0;
        for (int dir = 0; dir < 2; ++dir) {
            const int count = dir == 0 ? d.inputChannels : d.outputChannels;
            for (int c = 0; c < count; ++c) {
                ASIOChannelInfo info;
                std::memset(&info, 0, sizeof(info));
                info.channel = c;
                info.isInput = dir == 0 ? ASIOTrue : ASIOFalse;
                std::string label = std::string(dir == 0 ? "Input " : "Output ") + std::to_string(c + 1);
                if (drv->getChannelInfo(&info) == ASE_OK && info.name[0]) {
                    info.name[31] = 0;
                    label = std::to_string(c + 1) + ": " + systemTextToUtf8(info.name);
                }
                (dir == 0 ? d.inputChannelNames : d.outputChannelNames).push_back(label);
            }
        }
        for (int rate : {44100, 48000, 88200, 96000, 176400, 192000})
            if (drv->canSampleRate(ASIOSampleRate(rate)) == ASE_OK) d.sampleRates.push_back(rate);
        ASIOSampleRate current = 0.0;
        if (drv->getSampleRate(&current) == ASE_OK && current >= 8000.0 && current <= 768000.0) d.defaultSampleRate = int(current + 0.5);
        else if (!d.sampleRates.empty())
            d.defaultSampleRate = std::find(d.sampleRates.begin(), d.sampleRates.end(), 48000) != d.sampleRates.end() ? 48000 : d.sampleRates.front();
        long mn = 0, mx = 0, preferred = 0, granularity = 0;
        if (drv->getBufferSize(&mn, &mx, &preferred, &granularity) == ASE_OK) {
            d.minBuffer = int(mn);
            d.maxBuffer = int(mx);
            d.preferredBuffer = int(preferred);
            d.bufferSizes = bufferSizeList(mn, mx, preferred, granularity);
        }
    }

    bool openOnSta(const DriverEntry& entry, const DeviceConfig& config, AudioCallback* callback, OpenedStream& opened,
                   std::string& error) {
        IASIO* drv = createDriver(entry.clsid);
        if (!drv) {
            error = "The ASIO driver '" + entry.name + "' could not be loaded";
            return false;
        }
        auto fail = [&](const std::string& why) {
            drv->Release();
            error = why;
            return false;
        };
        if (!drv->init(sta_.window())) {
            char msg[256] = {0};
            drv->getErrorMessage(msg);
            msg[sizeof(msg) - 1] = 0;
            return fail("ASIO driver '" + entry.name + "' failed to initialise" + (msg[0] ? ": " + systemTextToUtf8(msg) : std::string()) +
                        ". Check that the interface is connected and not in use by another application.");
        }
        BackendDevice description;
        description.backend = "asio";
        description.id = narrow(entry.clsid);
        description.name = entry.name;
        describeDriver(drv, description);

        ASIOSampleRate current = 0.0;
        if (drv->getSampleRate(&current) != ASE_OK || !(current >= 8000.0 && current <= 768000.0)) current = 0.0;
        if (config.sampleRate > 0 && int(current + 0.5) != config.sampleRate) {
            if (drv->canSampleRate(ASIOSampleRate(config.sampleRate)) != ASE_OK || drv->setSampleRate(ASIOSampleRate(config.sampleRate)) != ASE_OK)
                return fail("The ASIO driver does not accept a sample rate of " + std::to_string(config.sampleRate) + " Hz");
        } else if (config.sampleRate <= 0 && current == 0.0) {
            // some drivers report no rate at all until one has been selected: pick the first common rate they accept
            bool selected = false;
            for (int rate : {48000, 44100, 96000, 88200, 192000}) {
                if (drv->canSampleRate(ASIOSampleRate(rate)) == ASE_OK && drv->setSampleRate(ASIOSampleRate(rate)) == ASE_OK) {
                    selected = true;
                    break;
                }
            }
            if (!selected) return fail("The ASIO driver does not report a usable sample rate");
        }
        long mn = 0, mx = 0, preferred = 0, granularity = 0;
        if (drv->getBufferSize(&mn, &mx, &preferred, &granularity) != ASE_OK) return fail("The ASIO driver did not report its buffer sizes");
        long buffer = preferred;
        if (config.bufferFrames > 0) {
            const std::vector<int> sizes = bufferSizeList(mn, mx, preferred, granularity);
            int best = int(preferred);
            for (int s : sizes)
                if (std::abs(s - config.bufferFrames) < std::abs(best - config.bufferFrames)) best = s;
            buffer = best;
        }

        numIn_ = description.inputChannels;
        numOut_ = description.outputChannels;
        if (numOut_ == 0) return fail("The ASIO driver exposes no output channels");
        std::memset(infos_, 0, sizeof(infos_));
        for (int c = 0; c < numIn_; ++c) {
            infos_[c].isInput = ASIOTrue;
            infos_[c].channelNum = c;
        }
        for (int c = 0; c < numOut_; ++c) {
            infos_[numIn_ + c].isInput = ASIOFalse;
            infos_[numIn_ + c].channelNum = c;
        }
        callbacks_.bufferSwitch = &AsioBackend::bufferSwitch;
        callbacks_.sampleRateDidChange = &AsioBackend::sampleRateChanged;
        callbacks_.asioMessage = &AsioBackend::asioMessage;
        callbacks_.bufferSwitchTimeInfo = &AsioBackend::bufferSwitchTimeInfo;
        if (drv->createBuffers(infos_, numIn_ + numOut_, buffer, &callbacks_) != ASE_OK)
            return fail("The ASIO driver could not create its buffers at " + std::to_string(buffer) + " frames");

        for (int c = 0; c < numIn_ + numOut_; ++c) {
            ASIOChannelInfo info;
            std::memset(&info, 0, sizeof(info));
            info.channel = infos_[c].channelNum;
            info.isInput = infos_[c].isInput;
            drv->getChannelInfo(&info);
            types_[c] = info.type;
            if (bytesPerSample(info.type) == 0) {
                drv->disposeBuffers();
                return fail("The ASIO driver uses a sample format Byboby-lab does not support (type " + std::to_string(info.type) + ")");
            }
        }
        bufferFrames_ = int(buffer);
        inBuf_.assign(size_t(bufferFrames_) * size_t(std::max(1, numIn_)), 0.0f);
        outBuf_.assign(size_t(bufferFrames_) * size_t(numOut_), 0.0f);
        postOutput_ = drv->outputReady() == ASE_OK;

        ASIOSampleRate actual = 0.0;
        if (drv->getSampleRate(&actual) != ASE_OK || !(actual >= 8000.0 && actual <= 768000.0)) {
            if (config.sampleRate > 0) {
                actual = ASIOSampleRate(config.sampleRate);  // the driver accepted this rate above but does not echo it back
            } else {
                drv->disposeBuffers();
                return fail("The ASIO driver reports an invalid sample rate");
            }
        }
        long inLatency = 0, outLatency = 0;
        const bool haveLatency = drv->getLatencies(&inLatency, &outLatency) == ASE_OK;

        opened.sampleRate = actual;
        opened.bufferFrames = bufferFrames_;
        opened.inputChannels = numIn_;
        opened.outputChannels = numOut_;
        opened.inputName = opened.outputName = entry.name;
        opened.inputChannelNames = description.inputChannelNames;
        opened.outputChannelNames = description.outputChannelNames;
        if (haveLatency) {
            opened.inputLatencyMs = 1000.0 * double(inLatency) / actual;
            opened.outputLatencyMs = 1000.0 * double(outLatency) / actual;
        }
        if (config.bufferFrames > 0 && buffer != config.bufferFrames)
            opened.note = "The driver does not offer " + std::to_string(config.bufferFrames) + " frames; using " + std::to_string(buffer) +
                          ". ASIO buffer sizes can also be changed in the driver's control panel.";

        driver_ = drv;
        callback_ = callback;
        openDescription_ = description;
        closing_.store(false);
        g_active = this;
        if (drv->start() != ASE_OK) {
            g_active = nullptr;
            driver_ = nullptr;
            callback_ = nullptr;
            drv->disposeBuffers();
            return fail("The ASIO driver refused to start");
        }
        return true;
    }

    // ---- driver callbacks (driver's real-time thread) ----
    static void bufferSwitch(long index, ASIOBool) {
        AsioBackend* self = g_active;
        if (!self || self->closing_.load(std::memory_order_relaxed)) return;
        const int frames = self->bufferFrames_, nin = self->numIn_, nout = self->numOut_;
        for (int c = 0; c < nin; ++c) toFloat(self->infos_[c].buffers[index], self->types_[c], self->inBuf_.data() + c, nin, frames);
        if (AudioCallback* cb = self->callback_) cb->audioCallback(nin > 0 ? self->inBuf_.data() : nullptr, nin, self->outBuf_.data(), nout, frames);
        else std::memset(self->outBuf_.data(), 0, self->outBuf_.size() * sizeof(float));
        for (int c = 0; c < nout; ++c)
            fromFloat(self->outBuf_.data() + c, nout, self->infos_[nin + c].buffers[index], self->types_[nin + c], frames);
        if (self->postOutput_) self->driver_->outputReady();
    }
    static ASIOTime* bufferSwitchTimeInfo(ASIOTime*, long index, ASIOBool direct) {
        bufferSwitch(index, direct);
        return nullptr;
    }
    static void sampleRateChanged(ASIOSampleRate) {
        AsioBackend* self = g_active;
        if (self && self->callback_ && !self->closing_.load()) self->callback_->streamLost("The ASIO driver changed its sample rate");
    }
    static long asioMessage(long selector, long value, void*, double*) {
        AsioBackend* self = g_active;
        switch (selector) {
            case kAsioSelectorSupported:
                return (value == kAsioEngineVersion || value == kAsioResetRequest || value == kAsioResyncRequest ||
                        value == kAsioLatenciesChanged || value == kAsioBufferSizeChange)
                           ? 1
                           : 0;
            case kAsioEngineVersion: return 2;
            case kAsioResetRequest:
            case kAsioBufferSizeChange:
                // the driver wants to be torn down and re-created (settings changed in its control panel)
                if (self && self->callback_ && !self->closing_.load()) self->callback_->streamLost("The ASIO driver requested a reset");
                return 1;
            case kAsioResyncRequest:
            case kAsioLatenciesChanged: return 1;
            default: return 0;
        }
    }

    StaThread sta_;
    IASIO* driver_ = nullptr;
    AudioCallback* callback_ = nullptr;
    bool open_ = false, postOutput_ = false;
    std::atomic<bool> closing_{false};
    std::string openId_;
    BackendDevice openDescription_;
    ASIOBufferInfo infos_[kMaxChannels * 2];
    long types_[kMaxChannels * 2] = {0};
    ASIOCallbacks callbacks_;
    int numIn_ = 0, numOut_ = 0, bufferFrames_ = 0;
    std::vector<float> inBuf_, outBuf_;
};

}  // namespace

std::unique_ptr<AudioBackend> createAsioBackend() { return std::unique_ptr<AudioBackend>(new AsioBackend()); }
bool asioSupportCompiled() { return true; }

}  // namespace bybobylab

#else  // !BYBOBYLAB_ENABLE_ASIO

namespace bybobylab {
std::unique_ptr<AudioBackend> createAsioBackend() { return nullptr; }
bool asioSupportCompiled() { return false; }
}  // namespace bybobylab

#endif
