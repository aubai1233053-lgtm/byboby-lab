// Byboby-lab - effect base class, parameter descriptors and the effect catalogue.
//
// Threading contract:
//   * prepare() and construction happen on a control thread before the effect is handed to audio.
//   * process() runs on the audio thread only. It must not allocate, lock or perform I/O.
//   * params[] are atomics written from control threads and read (then smoothed) by process().
#pragma once

#include <atomic>
#include <memory>
#include <string>
#include <vector>

namespace bybobylab {

enum class ParamKind { Knob, Toggle, Choice };

struct ParamDesc {
    std::string id;
    std::string name;
    float min = 0.0f;
    float max = 1.0f;
    float def = 0.0f;
    std::string unit;
    ParamKind kind = ParamKind::Knob;
    std::vector<std::string> choices;
    float skew = 1.0f;  // UI taper: <1 gives more resolution at the low end (frequencies, times)
};

struct EffectDesc {
    std::string type;      // stable identifier used in presets
    std::string name;      // display name
    std::string category;  // Drive / Dynamics / Modulation / Time / Filter / Pitch
    std::string color;     // pedal accent colour (hex)
    std::string summary;
    std::vector<ParamDesc> params;
};

struct ProcessContext {
    double sampleRate = 48000.0;
    int maxBlock = 2048;
    const std::atomic<float>* bpm = nullptr;  // shared tempo, may be null
    /// True only for the live guitar rig: its "plugin" slots run hosted VST3 plugins (plugins/PluginHost.h).
    /// Anywhere else (offline renders, session tracks) a plugin slot passes the signal through, because one
    /// plugin instance cannot run in two places at once.
    bool plugins = false;
};

class Effect {
public:
    static constexpr int kMaxParams = 24;

    Effect() {
        for (auto& p : params) p.store(0.0f, std::memory_order_relaxed);
    }
    virtual ~Effect() = default;

    virtual void prepare(const ProcessContext& ctx) = 0;
    /// In-place stereo processing. n never exceeds ProcessContext::maxBlock.
    virtual void process(float* left, float* right, int n) = 0;
    virtual void reset() {}

    std::atomic<float> params[kMaxParams];

protected:
    inline float p(int i) const { return params[i].load(std::memory_order_relaxed); }
};

/// All effect types, in catalogue order.
const std::vector<EffectDesc>& effectCatalog();
const EffectDesc* findEffectDesc(const std::string& type);

/// Creates an effect with every parameter at its default. Returns null for an unknown type.
std::unique_ptr<Effect> createEffect(const std::string& type);

// helpers for building descriptors
inline ParamDesc knob(const char* id, const char* name, float mn, float mx, float def, const char* unit = "", float skew = 1.0f) {
    ParamDesc d;
    d.id = id;
    d.name = name;
    d.min = mn;
    d.max = mx;
    d.def = def;
    d.unit = unit;
    d.skew = skew;
    return d;
}
inline ParamDesc toggle(const char* id, const char* name, bool def) {
    ParamDesc d;
    d.id = id;
    d.name = name;
    d.min = 0.0f;
    d.max = 1.0f;
    d.def = def ? 1.0f : 0.0f;
    d.kind = ParamKind::Toggle;
    return d;
}
inline ParamDesc choice(const char* id, const char* name, std::vector<std::string> options, int def) {
    ParamDesc d;
    d.id = id;
    d.name = name;
    d.min = 0.0f;
    d.max = float(options.size() - 1);
    d.def = float(def);
    d.kind = ParamKind::Choice;
    d.choices = std::move(options);
    return d;
}

}  // namespace bybobylab
