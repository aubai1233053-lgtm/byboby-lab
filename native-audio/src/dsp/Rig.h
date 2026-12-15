// Byboby-lab - a complete guitar rig: pre-amp pedals -> amplifier -> cabinet -> post-amp pedals.
//
// A Rig is built on a control thread from JSON and handed to the audio thread as a whole.
// Structural edits (add / remove / reorder pedals) build a new Rig; everything else (parameters,
// bypass, amp model, cabinet IR) is changed on the live object through atomics.
//
// JSON layout:
//   { "slots": [ { "type": "overdrive", "enabled": true, "post": false, "params": [ ... ] }, ... ],
//     "amp":   { "enabled": true, "model": 3, "params": [gain,bass,mid,treble,presence,master,bright,depth] },
//     "cab":   { "enabled": true, "model": 4, "irPath": "", "micPosition": 0.3, "micDistance": 0.2,
//                "micType": 0, "levelDb": 0 } }
// "params" may be an array (catalogue order) or an object keyed by parameter id.
// A hosted VST3 plugin is a slot { "type": "plugin", "instance": "<id>", "enabled": .., "post": .. } that refers
// to an instance loaded with pluginLoad (plugins/PluginHost.h); it has no "params" of its own.
#pragma once

#include <atomic>
#include <memory>
#include <string>
#include <vector>

#include "../core/Realtime.h"
#include "Amp.h"
#include "Cabinet.h"
#include "Effect.h"
#include "json.hpp"

namespace bybobylab {

/// Slot type of a hosted VST3 plugin.
inline constexpr const char* kPluginSlotType = "plugin";

class Rig final : public Retirable {
public:
    static constexpr int kMaxSlots = 32;

    struct Slot {
        std::string type;
        std::unique_ptr<Effect> fx;
        std::atomic<bool> enabled{true};
        std::atomic<float> activity{0.0f};  // peak level arriving at the pedal since the last meter read
        bool post = false;
        int paramCount = 0;
        float mix = 1.0f;  // bypass crossfade state (audio thread)
    };

    /// Builds and prepares a rig. Returns null and sets `error` if the description is invalid.
    static std::unique_ptr<Rig> build(const nlohmann::json& desc, const ProcessContext& ctx, Retirer* retirer, std::string& error);

    /// Audio thread. In-place stereo; n <= ProcessContext::maxBlock.
    void process(float* left, float* right, int n);

    // --- live control (control threads) ---
    void setSlotParam(int slot, int param, float value);
    void setSlotEnabled(int slot, bool on);
    /// Rebuilds the cabinet impulse response from a "cab" JSON object. Returns "" or an error message.
    std::string setCabinet(const nlohmann::json& cab);

    int slotCount() const { return int(slots_.size()); }
    Slot& slot(int i) { return *slots_[size_t(i)]; }

    Amp amp;
    std::atomic<bool> ampEnabled{true};
    std::atomic<bool> cabEnabled{true};
    std::atomic<float> ampActivity{0.0f};
    CabinetStage cab;

private:
    Rig() = default;
    void runSlots(bool post, float* l, float* r, int n);

    ProcessContext ctx_;
    std::vector<std::unique_ptr<Slot>> slots_;
    std::vector<float> dryL_, dryR_, mono_, monoDry_;
    float ampMix_ = 1.0f, cabMix_ = 1.0f, fadeStep_ = 0.002f;
};

}  // namespace bybobylab
