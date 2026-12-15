// Byboby-lab - VST3 plugin hosting.
//
// A plugin runs inside the live guitar rig as a pedal of type "plugin". Its instance lives here, keyed by
// the id of that pedal, so it survives everything that rebuilds the rig (a pedal added or moved, another
// device opened) and keeps its sound and settings. A rig slot only refers to an instance by id.
//
// Threads:
//   * The plugin thread: one per process, with a Windows message loop. Everything VST3 reserves for the
//     "UI thread" runs there: loading modules, creating and initialising plugins, their state,
//     setupProcessing / setActive and the plugin windows. Control threads hand it work and wait.
//   * The audio thread calls only PluginInstance::process (through the rig slot): no locks, no allocation
//     on the host side.
// Parameter edits made in a plugin's own window arrive on the plugin thread (IComponentHandler::performEdit)
// and reach the audio thread through a lock-free queue.
//
// Without the VST3 SDK at build time every function below reports that hosting is unavailable.
#pragma once

#include <memory>
#include <string>

#include "../dsp/Effect.h"

namespace bybobylab {

/// True when this build includes VST3 hosting.
bool pluginHostingCompiled();

/// Lists the VST3 effect plugins in the standard folders plus `extraPathsJson` (a JSON array of .vst3
/// paths or folders; may be empty). Blocking. Result:
///   {"plugins":[{"path","name","vendor","version","classId","subCategories"}], "failed":[{"path","error"}]}
std::string pluginScanJson(const std::string& extraPathsJson);

/// Creates (or replaces) the instance `id` from a module path and class id and, when `stateBase64` is not
/// empty, restores that state. Blocking. Result:
///   {"ok":true,"name","vendor","latency","hasEditor","channelsIn","channelsOut"} or {"ok":false,"error"}
std::string pluginLoad(const std::string& id, const std::string& path, const std::string& classId, const std::string& stateBase64,
                       double sampleRate, int maxBlock);

/// Closes the instance (its window too). A rig that still refers to it keeps a silent pass-through until
/// it is rebuilt. Blocking.
void pluginUnload(const std::string& id);

/// The instance's complete state (processor and editor) as base64, "" when there is no such instance.
std::string pluginGetState(const std::string& id);

/// Restores a state written by pluginGetState. Returns "" or an error.
std::string pluginSetState(const std::string& id, const std::string& stateBase64);

/// Opens the plugin's own window (or brings it to the front). Returns "" or an error.
std::string pluginShowEditor(const std::string& id);
void pluginHideEditor(const std::string& id);

/// {"compiled":bool,"instances":[{"id","name","vendor","path","latency","editorOpen","changes","active"}]}
/// "changes" counts edits made inside the plugin (its window, its own preset browser); it only grows.
std::string pluginStatusJson();

/// Closes every instance and the plugin thread. Called when the engine library is unloaded.
void pluginShutdown();

/// The effect that runs instance `id` inside a rig slot, or null with `error` when there is no such instance.
std::unique_ptr<Effect> createPluginEffect(const std::string& id, std::string& error);

/// An effect that leaves the signal alone (a plugin slot without its plugin).
std::unique_ptr<Effect> createPassThroughEffect();

}  // namespace bybobylab
