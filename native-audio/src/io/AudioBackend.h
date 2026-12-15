// Byboby-lab - audio device backends. Each backend enumerates the devices its driver model exposes and
// drives a single duplex (or output-only) stream through an AudioCallback.
//
//   "asio"    Steinberg ASIO drivers registered on this machine (lowest latency; one driver = in + out)
//   "wasapi"  Windows Audio Session API, shared or exclusive mode
//   "dsound"  DirectSound (compatibility fallback, high latency)
#pragma once

#include <memory>
#include <string>
#include <vector>

namespace bybobylab {

struct BackendDevice {
    std::string backend;
    std::string id;    // stable identifier within the backend
    std::string name;  // name exactly as reported by the driver
    bool isInput = false, isOutput = false;
    bool isDefaultInput = false, isDefaultOutput = false;
    bool available = true;  // false when the driver is installed but could not be initialised (device unplugged, in use)
    std::string status;     // reason when unavailable
    int inputChannels = 0, outputChannels = 0;
    std::vector<std::string> inputChannelNames, outputChannelNames;
    std::vector<int> sampleRates;  // rates the driver reports as supported (may be empty if unknown)
    int defaultSampleRate = 0;
    int minBuffer = 0, maxBuffer = 0, preferredBuffer = 0;  // frames, 0 if the driver does not say
    std::vector<int> bufferSizes;                            // discrete sizes offered by the driver, if any
};

struct DeviceConfig {
    std::string backend = "wasapi";
    std::string inputId;   // empty = no input (output-only stream)
    std::string outputId;  // empty = system default output
    bool exclusive = false;
    /// WASAPI with `exclusive`: only the input is taken exclusively; the output stays shared, so other
    /// applications (a browser, a tab player) can still be heard on it.
    bool sharedOutput = false;
    int sampleRate = 0;    // 0 = device default
    int bufferFrames = 0;  // 0 = backend default
};

struct OpenedStream {
    double sampleRate = 0.0;
    int bufferFrames = 0;
    int inputChannels = 0, outputChannels = 0;
    std::string inputName, outputName;
    std::vector<std::string> inputChannelNames, outputChannelNames;
    // Latency as reported by the driver (not measured). Negative when the driver gives no figure.
    double inputLatencyMs = -1.0, outputLatencyMs = -1.0;
    std::string note;  // anything the user should know about how the stream was actually opened
};

class AudioCallback {
public:
    virtual ~AudioCallback() = default;
    /// Real-time thread. `input` is interleaved (may be null when inputChannels == 0); `output` must be filled.
    virtual void audioCallback(const float* input, int inputChannels, float* output, int outputChannels, int frames) = 0;
    /// Called (from any thread) when the stream stops without having been asked to: unplugged device, driver reset.
    virtual void streamLost(const std::string& reason) = 0;
};

class AudioBackend {
public:
    virtual ~AudioBackend() = default;
    virtual std::string name() const = 0;
    virtual std::vector<BackendDevice> enumerate(std::string& error) = 0;
    virtual bool open(const DeviceConfig& config, AudioCallback* callback, OpenedStream& opened, std::string& error) = 0;
    virtual void close() = 0;
    virtual bool isOpen() const = 0;
    /// Opens the driver's own control panel (ASIO). Returns false when there is none.
    virtual bool showControlPanel() { return false; }
};

std::unique_ptr<AudioBackend> createWasapiBackend();
std::unique_ptr<AudioBackend> createDirectSoundBackend();
/// Returns null when Byboby-lab was built without the ASIO SDK.
std::unique_ptr<AudioBackend> createAsioBackend();
bool asioSupportCompiled();

}  // namespace bybobylab
