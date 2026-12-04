# Byboby-lab architecture

Byboby-lab is two programs in one process: a JavaFX desktop application and a native C++ audio engine,
connected by a thin JNI bridge.

```
┌──────────────────────────────────────── Java 21 / JavaFX ───────────────────────────────────────┐
│  ui/shell      MainWindow: top bar · navigation · workspace · inspector · transport bar          │
│  ui/music      ui/guitar      ui/recording      ui/practice      ui/settings        (workspaces)  │
│  ───────────────────────────────────────────────────────────────────────────────────────────────  │
│  library · playback      guitar · presets      projects · timeline · mixer ·      practice         │
│  (LibraryModule)         (GuitarModule)        recording · export (RecordingModule) (PracticeModule)│
│                          tuner (shared by GUITAR and PRACTICE)        drums · looper (PracticeModule)│
│  ───────────────────────────────────────────────────────────────────────────────────────────────  │
│  app (AppContext, Module)   core (executors, events, JSON)   database (SQLite)   settings          │
│  audio: AudioEngine facade · AudioDeviceService · EngineDescription · Meters                       │
└───────────────────────────────────────────────┬───────────────────────────────────────────────────┘
                                                │ JNI: primitives + JSON strings, polled state
┌───────────────────────────────────────────────┴───────────────────────────────────────────────────┐
│  bybobylab_audio.dll (C++17)                                                                           │
│  engine/   Engine (callback, transport, record state machine, master bus) · MusicPlayer ·           │
│            SessionData (multitrack mixer) · Recorder · TimeStretcher · offline render / re-amp       │
│            DrumMachine (practice drums) · Looper (practice looper)                                   │
│  dsp/      Rig (pedals → amp → cabinet → pedals) · 17 effects · Amp (8 models) · partitioned         │
│            convolution cabinet · oversampling · filters · PitchDetector (tuner)                      │
│  io/       AudioBackend: ASIO host · WASAPI / DirectSound (miniaudio) · decoders (miniaudio +        │
│            Media Foundation) · WAV writer · MP3 encoder (Media Foundation)                           │
└─────────────────────────────────────────────────────────────────────────────────────────────────────┘
```

## Signal paths

```
Guitar :  device input -> input gain -> [DI tap] -> rig (pedals -> amp -> cabinet -> pedals) -> [processed tap] -> guitar volume --+
Music  :  file -> decoder thread -> ring buffer -> speed -> 10-band EQ -> music volume -------------------------------------------+--> master gain -> safety limiter -> device output
Session:  clips -> per-track rig (optional) -> gain / pan / mute / solo -> sum -----------------------------------------------------+
Click  :  metronome / count-in (follows the drums' beats while they play) ------------------------------------------------------------+
Drums  :  synthesized practice kit -> drum level -----------------------------------------------------------------------------------+
Looper :  rig output (before guitar volume) -> loop memory -> looper level ---------------------------------------------------------+
Tuner  :  guitar input (after input gain) -> ring of recent input; analysed on the caller's thread, adds nothing to the output
```

* The paths are independent until the master bus; music and session audio never pass through the guitar
  rig.
* The recorder only sees the two guitar taps. Backing tracks, the click, the **drums** and the **loop** go
  to the master bus only and are never printed into a take.
* The **looper's input** is the rig output before the guitar volume, the same signal as the processed tap:
  the guitar fader, `setMonitoring` and the tuner mute do not change what is looped.
* The **tuner** does not run in the callback. The callback only copies the guitar input (after input gain)
  into a ring `inputRecent_`; `Engine::tunerRead` copies the last ~130 ms out of it and runs the pitch
  detector (`dsp/PitchDetector`, YIN) on the calling Java thread at display rate.
* **Tuner mute** (`setTunerMute`) fades only the live guitar out of the output while a tuner view is open.
  The recorder and the looper still receive the guitar; the other paths are untouched.
* While the drums run, the metronome clicks on their beats, and the looper takes its bar lines from them
  (with SYNC on) to start on a bar and close on whole bars.

## Why this audio engine

The brief preferred a JUCE engine behind JNI. Byboby-lab keeps that architecture - a native C++ engine, a
JNI bridge, JavaFX for the interface - but the engine is written directly on small, permissively
licensed building blocks instead of JUCE:

* **miniaudio** for WASAPI (shared, exclusive, low-latency shared) and DirectSound device I/O and for
  decoding WAV / AIFF / FLAC / MP3 / Vorbis;
* an **ASIO host** written against the Steinberg ASIO SDK (driver enumeration from the registry, a
  dedicated COM apartment thread, all Windows sample formats, driver-reported latency, control panel);
* **Windows Media Foundation** for AAC / M4A / WMA decoding and MP3 encoding;
* all DSP (effects, amplifiers, cabinet convolution, time stretching, mixing) implemented in the project.

Reasons: JUCE 8 can only be built on Windows with the Microsoft C++ toolchain, which needs an
administrator installation of several gigabytes, and its licence is AGPLv3 or commercial. The engine as
built compiles with a portable clang toolchain that `scripts\bootstrap.ps1` downloads without admin
rights, has no licence obligations beyond the optional ASIO SDK, and provides every capability the
application needs: low-latency duplex I/O through ASIO and WASAPI, a real-time safe callback, sample
accurate transport, and file I/O. Nothing in the Java application depends on which library implements the
engine - it only sees `AudioEngine`.

## Real-time rules and how they are met

The device callback (`Engine::audioCallback`) is the only real-time code. It:

* never blocks, locks, allocates, touches files, the database or the JVM;
* reads parameters from atomics and smooths them (gains, knob values, EQ);
* receives structural changes as ready-built objects: a new `Rig` or `SessionData` is constructed on a
  control thread, handed over with an atomic pointer exchange, faded in, and the old object is returned
  through a lock-free queue to be destroyed on a control thread (`RetireQueue`);
* receives transport, recording and looper commands through a single-consumer queue and executes them on
  exact frame boundaries by splitting the audio block (count-in end, loop wrap, punch in/out). The queue
  itself is single-producer; because several Java threads post commands (the JavaFX thread, `audioControl`
  and others), `Engine::post` takes a small producer mutex. Only control threads ever wait on it - the
  callback only consumes and never touches it;
* gets the looper's memory the same way as a rig: the 60-second stereo loop plus its undo layer (about
  46 MB at 48 kHz) is allocated by `looperEnable()` on a control thread, handed over with an atomic
  exchange (`pendingLoopMemory_`) and adopted at the start of a callback; replaced memory goes back through
  the `RetireQueue`. Undo / redo exchange the overdubbed range with the undo layer in pieces of half a
  second per callback, starting at the play head, so no single callback does much work (`busy` in
  `looperState` shows a swap in progress);
* renders the drums from a synthesized kit with preallocated voices - no samples, no allocation; a
  pattern change is taken over on the next bar line;
* gets music from a lock-free ring filled by the decoder thread - seeks, loop jumps, gapless track
  changes and end-of-file are position-stamped markers, so they happen on the exact sample;
* hands recorded audio to lock-free rings that a writer thread drains to WAV files;
* swaps cabinet impulse responses with a crossfade between two convolvers;
* contains NaN / Inf at every stage and ends in a brick-wall limiter.

Meters, positions and states are atomics that Java polls (`UiClock`, 30 Hz); the engine never calls into
Java.

## Java side

* `AppContext` is the composition root and service registry; feature areas are `Module`s that own their
  tables (migrations), services and workspaces. Services receive dependencies through constructors and
  are tested headlessly against `NullAudioEngine`.
* `AudioDeviceService` owns the device: it opens exactly what the user applied, never substitutes another
  device, watches the stream, and re-opens the device when it returns. After every (re)start it publishes
  `EngineStarted` and each module re-sends its state to the engine.
* Worker threads (`AppExecutors`): `io` for scanning / metadata / exports, `audioControl` to serialise
  blocking engine calls, `database` for write-behind settings. The JavaFX thread only updates the
  interface.
* Persistence: SQLite (library, playlists, favourites, history, settings, presets, project index, practice
  takes) with per-module schema migrations; recordings and projects are plain files
  (`project.json` + `audio\`), never database blobs.

See `docs/DEVELOPMENT.md` for conventions and `docs/ENGINE_API.md` for the engine's interface.
