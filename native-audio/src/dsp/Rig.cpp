#include "Rig.h"

#include "../core/Dsp.h"
#include "../plugins/PluginHost.h"

namespace bybobylab {

using nlohmann::json;

namespace {

float numberOr(const json& j, const char* key, float fallback) {
    auto it = j.find(key);
    return (it != j.end() && it->is_number()) ? it->get<float>() : fallback;
}
bool boolOr(const json& j, const char* key, bool fallback) {
    auto it = j.find(key);
    return (it != j.end() && it->is_boolean()) ? it->get<bool>() : fallback;
}

/// Applies "params" (array by index or object by id) to atomics, clamped to the descriptor range.
void applyParams(const json& src, const std::vector<ParamDesc>& descs, std::atomic<float>* out, int maxParams) {
    for (size_t i = 0; i < descs.size() && int(i) < maxParams; ++i) {
        const ParamDesc& d = descs[i];
        float v = d.def;
        if (src.is_array()) {
            if (i < src.size() && src[i].is_number()) v = src[i].get<float>();
        } else if (src.is_object()) {
            auto it = src.find(d.id);
            if (it != src.end()) {
                if (it->is_number()) v = it->get<float>();
                else if (it->is_boolean()) v = it->get<bool>() ? 1.0f : 0.0f;
            }
        }
        if (!std::isfinite(v)) v = d.def;
        out[i].store(clampv(v, d.min, d.max), std::memory_order_relaxed);
    }
}

}  // namespace

std::unique_ptr<Rig> Rig::build(const json& desc, const ProcessContext& ctx, Retirer* retirer, std::string& error) {
    if (!desc.is_object()) {
        error = "Rig description must be a JSON object";
        return nullptr;
    }
    std::unique_ptr<Rig> rig(new Rig());
    rig->ctx_ = ctx;
    rig->dryL_.assign(size_t(ctx.maxBlock), 0.0f);
    rig->dryR_.assign(size_t(ctx.maxBlock), 0.0f);
    rig->mono_.assign(size_t(ctx.maxBlock), 0.0f);
    rig->monoDry_.assign(size_t(ctx.maxBlock), 0.0f);
    rig->fadeStep_ = float(1.0 / (0.008 * ctx.sampleRate));

    auto slots = desc.find("slots");
    if (slots != desc.end() && slots->is_array()) {
        for (const json& s : *slots) {
            if (int(rig->slots_.size()) >= kMaxSlots) break;
            const std::string type = s.value("type", std::string());
            if (type == kPluginSlotType) {
                // a hosted VST3 plugin: the instance lives in the plugin host, keyed by "instance"
                std::unique_ptr<Slot> slot(new Slot());
                slot->type = type;
                std::string problem;
                if (ctx.plugins) slot->fx = createPluginEffect(s.value("instance", std::string()), problem);
                else problem = "plugins only run in the live guitar rig";
                if (!slot->fx) {
                    slot->fx = createPassThroughEffect();
                    if (error.empty()) error = "A plugin pedal passes the signal through unchanged: " + problem;
                }
                slot->post = boolOr(s, "post", false);
                const bool on = boolOr(s, "enabled", true);
                slot->enabled.store(on);
                slot->mix = on ? 1.0f : 0.0f;
                slot->fx->prepare(ctx);
                rig->slots_.push_back(std::move(slot));
                continue;
            }
            const EffectDesc* d = findEffectDesc(type);
            if (!d) {
                error = "Unknown effect type: " + type;
                return nullptr;
            }
            std::unique_ptr<Slot> slot(new Slot());
            slot->type = type;
            slot->fx = createEffect(type);
            slot->paramCount = int(d->params.size());
            slot->post = boolOr(s, "post", false);
            const bool on = boolOr(s, "enabled", true);
            slot->enabled.store(on);
            slot->mix = on ? 1.0f : 0.0f;
            auto params = s.find("params");
            if (params != s.end()) applyParams(*params, d->params, slot->fx->params, Effect::kMaxParams);
            slot->fx->prepare(ctx);
            rig->slots_.push_back(std::move(slot));
        }
    }

    auto amp = desc.find("amp");
    if (amp != desc.end() && amp->is_object()) {
        rig->ampEnabled.store(boolOr(*amp, "enabled", true));
        rig->amp.model.store(clampv(int(numberOr(*amp, "model", 0.0f)), 0, Amp::kNumModels - 1));
        auto params = amp->find("params");
        if (params != amp->end()) applyParams(*params, Amp::paramDescs(), rig->amp.params, Amp::kNumParams);
    } else {
        rig->ampEnabled.store(false);
    }
    rig->ampMix_ = rig->ampEnabled.load() ? 1.0f : 0.0f;
    rig->amp.prepare(ctx.sampleRate, ctx.maxBlock);

    rig->cab.prepare(ctx.sampleRate, retirer);
    auto cab = desc.find("cab");
    if (cab != desc.end() && cab->is_object()) {
        const std::string cabError = rig->setCabinet(*cab);
        if (!cabError.empty()) {
            // a missing IR file must not make the whole rig unusable: fall back to the built-in model
            json fallback = *cab;
            fallback["irPath"] = "";
            rig->setCabinet(fallback);
            error = cabError;  // reported as a warning by the caller; the rig is still returned
        }
    } else {
        rig->cabEnabled.store(false);
    }
    rig->cabMix_ = rig->cabEnabled.load() ? 1.0f : 0.0f;
    return rig;
}

std::string Rig::setCabinet(const json& c) {
    cabEnabled.store(boolOr(c, "enabled", true));
    cab.levelDb.store(clampv(numberOr(c, "levelDb", 0.0f), -24.0f, 12.0f));
    std::string error;
    std::vector<float> ir;
    const std::string path = c.value("irPath", std::string());
    if (!path.empty()) {
        ir = loadImpulseResponse(path, ctx_.sampleRate, error);
        if (ir.empty()) return error.empty() ? std::string("Could not load impulse response") : error;
    } else {
        ir = generateCabinetIr(int(numberOr(c, "model", 0.0f)), numberOr(c, "micPosition", 0.3f), numberOr(c, "micDistance", 0.2f),
                               int(numberOr(c, "micType", 0.0f)), ctx_.sampleRate);
    }
    cab.submitIr(IrData::build(ir));
    return std::string();
}

void Rig::setSlotParam(int slot, int param, float value) {
    if (slot < 0 || slot >= int(slots_.size())) return;
    Slot& s = *slots_[size_t(slot)];
    if (param < 0 || param >= s.paramCount) return;
    const EffectDesc* d = findEffectDesc(s.type);
    if (!d || !std::isfinite(value)) return;
    const ParamDesc& pd = d->params[size_t(param)];
    s.fx->params[param].store(clampv(value, pd.min, pd.max), std::memory_order_relaxed);
}

void Rig::setSlotEnabled(int slot, bool on) {
    if (slot < 0 || slot >= int(slots_.size())) return;
    slots_[size_t(slot)]->enabled.store(on, std::memory_order_relaxed);
}

void Rig::runSlots(bool post, float* l, float* r, int n) {
    for (auto& sp : slots_) {
        Slot& s = *sp;
        if (s.post != post) continue;
        const float inPeak = std::max(peakOf(l, n), peakOf(r, n));
        if (inPeak > s.activity.load(std::memory_order_relaxed)) s.activity.store(inPeak, std::memory_order_relaxed);
        const float target = s.enabled.load(std::memory_order_relaxed) ? 1.0f : 0.0f;
        if (target == 0.0f && s.mix <= 0.0f) continue;  // fully bypassed: costs nothing
        if (s.mix == target) {
            s.fx->process(l, r, n);
        } else {
            // crossfade between the dry and processed signal while the bypass state changes
            std::memcpy(dryL_.data(), l, size_t(n) * sizeof(float));
            std::memcpy(dryR_.data(), r, size_t(n) * sizeof(float));
            s.fx->process(l, r, n);
            for (int i = 0; i < n; ++i) {
                s.mix = target > s.mix ? std::min(target, s.mix + fadeStep_) : std::max(target, s.mix - fadeStep_);
                l[i] = dryL_[size_t(i)] + s.mix * (l[i] - dryL_[size_t(i)]);
                r[i] = dryR_[size_t(i)] + s.mix * (r[i] - dryR_[size_t(i)]);
            }
        }
        const bool badL = sanitize(l, n), badR = sanitize(r, n);
        if (badL || badR) s.fx->reset();  // an effect that produced NaN is cleared, not propagated
    }
}

void Rig::process(float* l, float* r, int n) {
    runSlots(false, l, r, n);

    const float ampTarget = ampEnabled.load(std::memory_order_relaxed) ? 1.0f : 0.0f;
    const float cabTarget = cabEnabled.load(std::memory_order_relaxed) ? 1.0f : 0.0f;
    const bool ampActive = ampTarget > 0.0f || ampMix_ > 0.0f;
    const bool cabActive = cabTarget > 0.0f || cabMix_ > 0.0f;
    if (ampActive || cabActive) {
        // the amplifier and cabinet are mono devices: the pre-amp section is summed here
        float peak = 0.0f;
        for (int i = 0; i < n; ++i) {
            mono_[size_t(i)] = 0.5f * (l[i] + r[i]);
            peak = std::max(peak, std::fabs(mono_[size_t(i)]));
        }
        if (peak > ampActivity.load(std::memory_order_relaxed)) ampActivity.store(peak, std::memory_order_relaxed);

        if (ampActive) {
            std::memcpy(monoDry_.data(), mono_.data(), size_t(n) * sizeof(float));
            amp.process(mono_.data(), n);
            for (int i = 0; i < n; ++i) {
                ampMix_ = ampTarget > ampMix_ ? std::min(ampTarget, ampMix_ + fadeStep_) : std::max(ampTarget, ampMix_ - fadeStep_);
                mono_[size_t(i)] = monoDry_[size_t(i)] + ampMix_ * (mono_[size_t(i)] - monoDry_[size_t(i)]);
            }
        }
        if (cabActive) {
            std::memcpy(monoDry_.data(), mono_.data(), size_t(n) * sizeof(float));
            cab.process(mono_.data(), n);
            for (int i = 0; i < n; ++i) {
                cabMix_ = cabTarget > cabMix_ ? std::min(cabTarget, cabMix_ + fadeStep_) : std::max(cabTarget, cabMix_ - fadeStep_);
                mono_[size_t(i)] = monoDry_[size_t(i)] + cabMix_ * (mono_[size_t(i)] - monoDry_[size_t(i)]);
            }
        }
        sanitize(mono_.data(), n);
        // while both blocks fade out, blend back to the untouched stereo signal
        const float section = std::max(ampMix_, cabMix_);
        for (int i = 0; i < n; ++i) {
            l[i] += section * (mono_[size_t(i)] - l[i]);
            r[i] += section * (mono_[size_t(i)] - r[i]);
        }
    }

    runSlots(true, l, r, n);
}

}  // namespace bybobylab
