// Byboby-lab - effect catalogue and factory.
#include "EffectsInternal.h"

namespace bybobylab {
namespace {

const std::vector<fx::Entry>& entries() {
    static const std::vector<fx::Entry> all = {
        fx::noiseGateEntry(),  fx::compressorEntry(), fx::sustainerEntry(),    fx::wahEntry(),      fx::overdriveEntry(),
        fx::distortionEntry(), fx::fuzzEntry(),       fx::parametricEqEntry(), fx::octaverEntry(),  fx::pitchShifterEntry(),
        fx::chorusEntry(),     fx::flangerEntry(),    fx::phaserEntry(),       fx::tremoloEntry(),  fx::delayEntry(),
        fx::reverbEntry(),     fx::limiterEntry(),
    };
    return all;
}

}  // namespace

const std::vector<EffectDesc>& effectCatalog() {
    static const std::vector<EffectDesc> descs = [] {
        std::vector<EffectDesc> v;
        for (const auto& e : entries()) v.push_back(e.desc);
        return v;
    }();
    return descs;
}

const EffectDesc* findEffectDesc(const std::string& type) {
    for (const auto& d : effectCatalog())
        if (d.type == type) return &d;
    return nullptr;
}

std::unique_ptr<Effect> createEffect(const std::string& type) {
    for (const auto& e : entries()) {
        if (e.desc.type != type) continue;
        std::unique_ptr<Effect> fx = e.make();
        for (size_t i = 0; i < e.desc.params.size() && i < size_t(Effect::kMaxParams); ++i)
            fx->params[i].store(e.desc.params[i].def, std::memory_order_relaxed);
        return fx;
    }
    return nullptr;
}

}  // namespace bybobylab
