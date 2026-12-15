// Byboby-lab - WASAPI and DirectSound backends built on miniaudio.
#include <windows.h>

#include <audioclient.h>

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstring>

#include "AudioBackend.h"
#include "AudioFile.h"
#include "miniaudio.h"

namespace bybobylab {
namespace {

class MiniaudioBackend final : public AudioBackend {
public:
    MiniaudioBackend(ma_backend kind, const char* name) : kind_(kind), name_(name) {}
    ~MiniaudioBackend() override {
        close();
        if (contextReady_) ma_context_uninit(&context_);
    }

    std::string name() const override { return name_; }
    bool isOpen() const override { return open_; }

    std::vector<BackendDevice> enumerate(std::string& error) override {
        std::vector<BackendDevice> out;
        if (!ensureContext(error)) return out;
        ma_device_info *playback = nullptr, *capture = nullptr;
        ma_uint32 playbackCount = 0, captureCount = 0;
        if (ma_context_get_devices(&context_, &playback, &playbackCount, &capture, &captureCount) != MA_SUCCESS) {
            error = "Could not enumerate " + name_ + " devices";
            return out;
        }
        // copy first: ma_context_get_device_info may invalidate the enumeration buffers
        std::vector<ma_device_info> plays(playback, playback + playbackCount), caps(capture, capture + captureCount);
        for (const ma_device_info& d : plays) out.push_back(describe(d, ma_device_type_playback));
        for (const ma_device_info& d : caps) out.push_back(describe(d, ma_device_type_capture));
        return out;
    }

    bool open(const DeviceConfig& config, AudioCallback* callback, OpenedStream& opened, std::string& error) override {
        close();
        if (!ensureContext(error)) return false;
        const bool duplex = !config.inputId.empty();
        ma_device_id inputId, outputId;
        std::memset(&inputId, 0, sizeof(inputId));
        std::memset(&outputId, 0, sizeof(outputId));
        if (duplex && !parseId(config.inputId, inputId)) {
            error = "Invalid input device identifier";
            return false;
        }
        if (!config.outputId.empty() && !parseId(config.outputId, outputId)) {
            error = "Invalid output device identifier";
            return false;
        }
        const ma_share_mode share = (config.exclusive && kind_ == ma_backend_wasapi) ? ma_share_mode_exclusive : ma_share_mode_shared;
        // the output may stay shared while the input is exclusive: other applications keep their sound
        const ma_share_mode outShare = config.sharedOutput ? ma_share_mode_shared : share;

        ma_device_config c = ma_device_config_init(duplex ? ma_device_type_duplex : ma_device_type_playback);
        c.sampleRate = ma_uint32(config.sampleRate > 0 ? config.sampleRate : 0);
        c.periodSizeInFrames = ma_uint32(config.bufferFrames > 0 ? config.bufferFrames : 0);
        c.performanceProfile = ma_performance_profile_low_latency;
        c.noPreSilencedOutputBuffer = MA_TRUE;
        c.noClip = MA_TRUE;                // the engine has its own output limiter
        c.noFixedSizedCallback = MA_TRUE;  // take the driver's native block sizes: no extra buffering
        c.playback.pDeviceID = config.outputId.empty() ? nullptr : &outputId;
        c.playback.format = ma_format_f32;
        c.playback.channels = 0;
        c.playback.shareMode = outShare;
        if (duplex) {
            c.capture.pDeviceID = &inputId;
            c.capture.format = ma_format_f32;
            c.capture.channels = 0;
            c.capture.shareMode = share;
        }
        c.wasapi.usage = ma_wasapi_usage_pro_audio;
        c.wasapi.noAutoConvertSRC = MA_TRUE;
        c.dataCallback = &MiniaudioBackend::dataThunk;
        c.notificationCallback = &MiniaudioBackend::notifyThunk;
        c.pUserData = this;

        callback_ = callback;
        closing_.store(false);
        const ma_result init = ma_device_init(&context_, &c, &device_);
        if (init != MA_SUCCESS) {
            error = describeFailure(init, config, share == ma_share_mode_exclusive && (duplex || outShare == ma_share_mode_exclusive));
            callback_ = nullptr;
            return false;
        }
        deviceReady_ = true;

        opened.sampleRate = double(device_.sampleRate);
        opened.outputChannels = int(device_.playback.channels);
        opened.inputChannels = duplex ? int(device_.capture.channels) : 0;
        opened.outputName = systemTextToUtf8(device_.playback.name);
        opened.inputName = duplex ? systemTextToUtf8(device_.capture.name) : "";
        const double internalRate = double(device_.playback.internalSampleRate);
        opened.bufferFrames = int(double(device_.playback.internalPeriodSizeInFrames) * opened.sampleRate / std::max(1.0, internalRate) + 0.5);
        for (int i = 0; i < opened.inputChannels; ++i) opened.inputChannelNames.push_back("Input " + std::to_string(i + 1));
        for (int i = 0; i < opened.outputChannels; ++i) opened.outputChannelNames.push_back("Output " + std::to_string(i + 1));
        if (device_.playback.internalSampleRate != device_.sampleRate)
            opened.note = "The device runs at " + std::to_string(device_.playback.internalSampleRate) +
                          " Hz; audio is being resampled. Choose that rate (or exclusive mode) to avoid resampling.";
        if (kind_ == ma_backend_wasapi) {
            const double periodMs = 1000.0 * double(device_.playback.internalPeriodSizeInFrames) / std::max(1.0, internalRate);
            opened.outputLatencyMs = streamLatencyMs(device_.wasapi.pAudioClientPlayback) + periodMs;
            if (duplex) {
                const double capRate = std::max(1.0, double(device_.capture.internalSampleRate));
                opened.inputLatencyMs = streamLatencyMs(device_.wasapi.pAudioClientCapture) +
                                        1000.0 * double(device_.capture.internalPeriodSizeInFrames) / capRate;
            }
        }

        if (ma_device_start(&device_) != MA_SUCCESS) {
            error = "The audio device was opened but could not be started";
            close();
            return false;
        }
        open_ = true;
        return true;
    }

    void close() override {
        closing_.store(true);
        if (deviceReady_) {
            ma_device_uninit(&device_);
            deviceReady_ = false;
        }
        open_ = false;
        callback_ = nullptr;
    }

private:
    bool ensureContext(std::string& error) {
        if (contextReady_) return true;
        ma_context_config cc = ma_context_config_init();
        if (ma_context_init(&kind_, 1, &cc, &context_) != MA_SUCCESS) {
            error = name_ + " is not available on this system";
            return false;
        }
        contextReady_ = true;
        return true;
    }

    std::string idToString(const ma_device_id& id) const {
        if (kind_ == ma_backend_wasapi) return narrow(std::wstring(reinterpret_cast<const wchar_t*>(id.wasapi)));
        char hex[40];
        for (int i = 0; i < 16; ++i) std::snprintf(hex + i * 2, 3, "%02x", unsigned(id.dsound[i]));
        return std::string(hex, 32);
    }

    bool parseId(const std::string& text, ma_device_id& id) const {
        if (kind_ == ma_backend_wasapi) {
            const std::wstring w = widen(text);
            if (w.size() >= sizeof(id.wasapi) / sizeof(id.wasapi[0])) return false;
            std::memcpy(id.wasapi, w.c_str(), (w.size() + 1) * sizeof(wchar_t));
            return true;
        }
        if (text.size() != 32) return false;
        for (int i = 0; i < 16; ++i) {
            unsigned v = 0;
            if (std::sscanf(text.c_str() + i * 2, "%2x", &v) != 1) return false;
            id.dsound[i] = ma_uint8(v);
        }
        return true;
    }

    BackendDevice describe(const ma_device_info& brief, ma_device_type type) {
        BackendDevice d;
        d.backend = kind_ == ma_backend_wasapi ? "wasapi" : "dsound";
        d.id = idToString(brief.id);
        d.name = systemTextToUtf8(brief.name);  // DirectSound names come in the ANSI code page
        const bool input = type == ma_device_type_capture;
        d.isInput = input;
        d.isOutput = !input;
        (input ? d.isDefaultInput : d.isDefaultOutput) = brief.isDefault != 0;
        ma_device_info full;
        int channels = 0;
        if (ma_context_get_device_info(&context_, type, &brief.id, &full) == MA_SUCCESS) {
            for (ma_uint32 i = 0; i < full.nativeDataFormatCount; ++i) {
                const auto& f = full.nativeDataFormats[i];
                channels = std::max(channels, int(f.channels));
                if (f.sampleRate != 0 && std::find(d.sampleRates.begin(), d.sampleRates.end(), int(f.sampleRate)) == d.sampleRates.end())
                    d.sampleRates.push_back(int(f.sampleRate));
            }
        }
        if (channels <= 0) channels = 2;
        (input ? d.inputChannels : d.outputChannels) = channels;
        for (int i = 0; i < channels; ++i)
            (input ? d.inputChannelNames : d.outputChannelNames).push_back(std::string(input ? "Input " : "Output ") + std::to_string(i + 1));
        if (!d.sampleRates.empty()) d.defaultSampleRate = d.sampleRates.front();
        return d;
    }

    static double streamLatencyMs(void* audioClient) {
        if (!audioClient) return 0.0;
        REFERENCE_TIME t = 0;
        if (FAILED(static_cast<IAudioClient*>(audioClient)->GetStreamLatency(&t))) return 0.0;
        return double(t) / 10000.0;
    }

    std::string describeFailure(ma_result r, const DeviceConfig& config, bool exclusive) const {
        std::string msg = "Could not open the " + name_ + " device";
        if (exclusive) {
            msg += " in exclusive mode. Another application may be using it, exclusive access may be disabled in the Windows "
                   "sound settings (Device properties > Advanced), or the requested sample rate / buffer size is not supported.";
        } else if (r == MA_NO_DEVICE || r == MA_DEVICE_NOT_INITIALIZED) {
            msg += ": the device is not connected.";
        } else if (r == MA_FORMAT_NOT_SUPPORTED) {
            msg += ": the requested format is not supported.";
        } else if (r == MA_ACCESS_DENIED) {
            msg += ": access denied. Check Windows Settings > Privacy & security > Microphone and allow desktop apps.";
        } else {
            msg += std::string(" (") + ma_result_description(r) + ").";
        }
        (void)config;
        return msg;
    }

    static void dataThunk(ma_device* device, void* output, const void* input, ma_uint32 frames) {
        auto* self = static_cast<MiniaudioBackend*>(device->pUserData);
        AudioCallback* cb = self->callback_;
        const int outCh = int(device->playback.channels);
        if (!cb) {
            std::memset(output, 0, size_t(frames) * size_t(outCh) * sizeof(float));
            return;
        }
        const int inCh = (device->type == ma_device_type_duplex && input) ? int(device->capture.channels) : 0;
        cb->audioCallback(static_cast<const float*>(input), inCh, static_cast<float*>(output), outCh, int(frames));
    }

    static void notifyThunk(const ma_device_notification* n) {
        auto* self = static_cast<MiniaudioBackend*>(n->pDevice->pUserData);
        if (!self || self->closing_.load()) return;
        if (n->type == ma_device_notification_type_stopped && self->open_) {
            if (AudioCallback* cb = self->callback_) cb->streamLost("The audio device stopped (disconnected or reconfigured)");
        }
    }

    ma_backend kind_;
    std::string name_;
    ma_context context_;
    ma_device device_;
    bool contextReady_ = false, deviceReady_ = false, open_ = false;
    std::atomic<bool> closing_{false};
    AudioCallback* callback_ = nullptr;
};

}  // namespace

std::unique_ptr<AudioBackend> createWasapiBackend() {
    return std::unique_ptr<AudioBackend>(new MiniaudioBackend(ma_backend_wasapi, "WASAPI"));
}
std::unique_ptr<AudioBackend> createDirectSoundBackend() {
    return std::unique_ptr<AudioBackend>(new MiniaudioBackend(ma_backend_dsound, "DirectSound"));
}

}  // namespace bybobylab
