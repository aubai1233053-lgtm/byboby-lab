// Byboby-lab - internal registry glue: every effect translation unit exposes a descriptor and a factory.
#pragma once

#include "../Effect.h"

namespace bybobylab::fx {

struct Entry {
    EffectDesc desc;
    std::unique_ptr<Effect> (*make)();
};

Entry distortionEntry();
Entry overdriveEntry();
Entry fuzzEntry();
Entry compressorEntry();
Entry sustainerEntry();
Entry noiseGateEntry();
Entry limiterEntry();
Entry parametricEqEntry();
Entry wahEntry();
Entry chorusEntry();
Entry flangerEntry();
Entry phaserEntry();
Entry tremoloEntry();
Entry delayEntry();
Entry reverbEntry();
Entry pitchShifterEntry();
Entry octaverEntry();

}  // namespace bybobylab::fx
