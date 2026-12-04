# Byboby-lab audio engine API

The native engine (`native-audio/`, C++17) is reached from Java only through
`com.bybobylab.audio.AudioEngine`. This document describes the behaviour behind that interface and the
JSON layouts it accepts. The authoritative method documentation is the Javadoc of `AudioEngine`,
`AudioTypes`, `EngineDescription` and `Meters`.

## 1. Signal paths

```
Guitar :  device input -> input gain -> [DI tap] -> rig (pedals -> amp -> cabinet -> pedals) -> [processed tap] -> guitar volume --+
Music  :  file -> decoder thread -> ring buffer -> speed -> 10-band EQ -> music volume -------------------------------------------+--> master gain -> safety limiter -> device output
Session:  clips -> per-track rig (optional) -> gain / pan / mute / solo -> sum -----------------------------------------------------+
Click  :  metronome / count-in (follows the drums' beats while they play) ------------------------------------------------------------+
Drums  :  synthesized practice kit -> drum level -----------------------------------------------------------------------------------+
Looper :  rig output (before guitar volume) -> loop memory -> looper level ---------------------------------------------------------+
Tuner  :  reads the last ~130 ms of the guitar input (after input gain) on the caller's thread - adds nothing to the output
```

* The paths are independent until the master bus. Music and session audio never pass through the
  guitar rig.
* Drums and loop playback go to the master bus only. The recorder never sees them, so neither is printed
  into a take.
* The recorder reads only the two guitar taps: **DI** (input after input gain, before the rig) and
  **processed** (rig output before the guitar monitor volume). A backing track is never printed into a take
  and the monitor level does not change what is recorded.
* `setMonitoring(false)` removes the guitar from the output; it is still processed, metered and recordable.
  `setTunerMute(true)` does the same while a tuner is open; the looper keeps receiving the guitar too.
* The master bus ends in a zero-latency limiter at -1 dBFS (`Meters.LIMITER_DB` shows its gain reduction).

## 2. Threads and blocking

| Call group | Blocking? | Call from |
|---|---|---|
| `listDevices`, `openDevice`, `closeDevice` | yes (device I/O) | `AppExecutors.audioControl()` |
| `setRig`, `setCabinet`, `sessionLoad` | yes (builds DSP, decodes files) | `audioControl()` |
| `musicOpen`, `musicQueueNext` | yes (opens the file) | `audioControl()` or `io()` |
| `recordStart`, `recordStop` | yes (creates / finalises files, up to ~0.5 s) | `audioControl()` |
| `looperEnable` | yes (allocates ~46 MB the first time) | `audioControl()` |
| `tunerRead` | analyses on the calling thread (well under 1 ms) | any thread, at display rate |
| `renderSession`, `reamp`, `exportMp3`, `computePeaks`, `probe` | yes (seconds) | `io()` |
| everything else (parameters, transport, meters, state) | no | any thread, including JavaFX |

Parameter changes (`setSlotParam`, `setAmpParam`, `sessionSetTrackMix`, gains, EQ) are lock-free on the
audio side and are smoothed there - call them directly from a knob's change handler.

`AudioDeviceService.EngineStarted` is published after every successful device open (first start, user
change, automatic reconnect). **Modules must re-send their state then** (rig, session, EQ, music volume,
tempo, metronome, tuner mute, drums, looper level and sync): the engine rebuilds its DSP for the new sample
rate and only keeps what it was last told. At the same sample rate a recorded loop survives a device
restart (playback stops); at another sample rate the loop memory is allocated anew, empty.

Commands from several Java threads are safe: the engine's command queue has one consumer (the audio
thread), and producers take a mutex before posting.

## 3. Rig JSON (`setRig`)

Build it with `RigModel.toEngineJson(description)` - do not hand-write it.

```json
{
  "slots": [
    { "type": "overdrive", "enabled": true, "post": false, "params": [4.5, 5.5, 6.0, 100.0] },
    { "type": "delay",     "enabled": true, "post": true,  "params": [380, 35, 28, 60, 0, 1] }
  ],
  "amp": { "enabled": true, "model": 3, "params": [5, 5, 5, 5, 5, 5, 0, 3] },
  "cab": { "enabled": true, "model": 4, "irPath": "", "micPosition": 0.3, "micDistance": 0.2, "micType": 0, "levelDb": 0.0 }
}
```

* `slots` run in list order; `post: false` slots before the amplifier, `post: true` slots after the cabinet.
  At most 32 slots.
* `params` are in catalogue order (`EngineDescription.EffectDesc.params`). Values are clamped by the engine.
* `amp.model` / `cab.model` / `cab.micType` are indexes into the description lists.
* `cab.irPath` non-empty loads a user impulse response (WAV, AIFF, FLAC; any sample rate; first 0.5 s; mixed
  to mono; normalised to unit energy). The microphone controls apply to built-in cabinets only. If the file
  cannot be read, `setRig` still installs the rig with the built-in cabinet and returns the reason.
* `setRig` returns `""` on success, a warning when a fallback was used, or an error (rig not replaced).

Live changes that do **not** need `setRig`:

| Change | Call |
|---|---|
| pedal parameter | `setSlotParam(slotIndex, paramIndex, value)` |
| pedal on / off (click-free crossfade) | `setSlotEnabled(slotIndex, on)` |
| amplifier on / off, model, parameter | `setAmpEnabled`, `setAmpModel`, `setAmpParam(paramIndex, value)` |
| cabinet anything (model, mic, IR, level, on/off) | `setCabinet(cabJson)` - blocking, a few ms; throttle while dragging |

`slotIndex` is the index in `slots` (`RigModel.engineSlotOf`). Adding, removing or reordering pedals and
changing `post` need a new `setRig` (the swap is faded; delay and reverb tails restart).

## 4. Effects, amplifiers, cabinets

`AudioEngine.description()` lists everything: 17 effect types (`noisegate`, `compressor`, `sustainer`,
`wah`, `overdrive`, `distortion`, `fuzz`, `parametriceq`, `octaver`, `pitchshifter`, `chorus`, `flanger`,
`phaser`, `tremolo`, `delay`, `reverb`, `limiter`) with name, category, colour and parameters (id, name,
range, default, unit, skew, kind `knob` / `toggle` / `choice`, choice labels); 8 amplifier models
(`clean`, `vintage`, `blues`, `classicrock`, `modernrock`, `highgain`, `metal`, `bass`) sharing 8
parameters (`gain`, `bass`, `mid`, `treble`, `presence`, `master`, `bright`, `depth`); 10 cabinet models
and 3 microphone types. Build controls from the description (`ParamControl`), never from a hard-coded list.

`delay.sync = 1` takes its time from the engine tempo (`setTempo`) and `delay.division`.

The same description (`description.json`, generated from `bybobylab_tests.exe --describe`) also lists:

* `"drums"` - the practice drum patterns in engine order (`EngineDescription.drums()`), each with `id`,
  `name`, `summary`, `beatsPerBar` and `stepsPerBeat`. Ten today: `rock`, `four`, `groove16`, `halftime`,
  `shuffle`, `ballad68` (6 beats per bar; the tempo counts eighth notes), `thrash`, `gallop`, `double`,
  `blast`. `drumsSet` takes the *index* into this list.
* `"looperSeconds"` - the longest loop (60).
* `"meters"` - the meter layout, including `"drums"` (peak of the drum bus after its level) and `"looper"`
  (peak of the loop playback after the looper level). See section 10.

## 5. Music player

* `musicOpen(file, autoPlay, startSeconds)` replaces the current track. Formats: MP3, WAV, FLAC, AIFF, OGG
  Vorbis (built-in decoders) and AAC / M4A / WMA and anything else Windows Media Foundation can decode.
* `musicState()`: `state` (`STOPPED`, `PLAYING`, `PAUSED`, `ENDED`), `position`, `duration`, `serial`,
  `underruns`, `hasQueuedNext`.
* **Gapless:** call `musicQueueNext(next)` while a track plays. When the current file ends the engine
  continues with the queued one on the very next sample and increments `serial`; `hasQueuedNext` turns
  false. Watch `serial` to advance the queue and then queue the following track. Without a queued track the
  state becomes `ENDED` at the end of the file. `musicOpen` also increments `serial`.
* `musicSetVolume(linear 0..2)`, `musicSetEq(enabled, preampDb, float[10] gainsDb)` (bands at
  `description().eqFrequencies()`, +/-12 dB), `musicSetSpeed(rate 0.25..2, preservePitch)`,
  `musicSetLoop(on, startSeconds, endSeconds)` (takes effect within about 0.25 s; seek into the region when
  enabling it).
* `spectrum(0, float[bands])` gives the post-EQ music spectrum in dB (-100..+6), log-spaced 30 Hz - 18 kHz;
  source `1` is the master output. Use `UiClock.spectrum` from the UI.
* Playback needs an open output device; without one the transport state still changes but the position
  does not advance.

## 6. Session (multitrack)

```json
{ "tracks": [
    { "gain": 1.0, "pan": 0.0, "mute": false, "solo": false, "rig": null,
      "clips": [ { "file": "C:/.../audio/take-001.wav", "start": 2.0, "offset": 0.0, "length": 4.5,
                   "gain": 1.0, "fadeIn": 0.0, "fadeOut": 0.0 } ] } ] }
```

* Times are seconds. `start` = position on the timeline, `offset` = where in the file the clip begins,
  `length` = audible duration (0 or omitted = to the end of the file). Trimming changes `offset`/`length`,
  splitting makes two clips on the same file, moving changes `start`.
* `gain` is linear (track 0..4, clip 0..8); `pan` -1..1 (constant power, unity at centre).
* `rig` is an optional rig object exactly as in section 3 (track insert effects / re-amping in place).
* Any decodable file can be a clip; files are decoded once, resampled to the device rate and cached, so
  re-sending the session after an edit is cheap. Up to 64 tracks. Missing files are skipped and reported in
  `SessionLoadResult.warnings`.
* Send the whole session again after every structural edit (`sessionLoad`); playback continues at the same
  position. Use `sessionSetTrackMix(track, gain, pan, mute, solo)` for fader / pan / mute / solo moves.
* Transport: `sessionPlay`, `sessionStop`, `sessionSeek`, `sessionSetLoop`. `sessionState()` returns
  `playing`, `position`, `recordState` (0 idle, 1 count-in, 2 recording), `countInRemaining`,
  `recordedSeconds`, `length`. Without a loop the transport stops by itself 1.5 s after the end of the
  material (not while recording).
* Per-track output peaks: `Meters.TRACK_PEAKS + trackIndex`.

## 7. Recording

`recordStart(RecordRequest)`:

| Field | Meaning |
|---|---|
| `diPath` | WAV for the dry input (mono: the selected input channel; `diStereo`: device inputs 1+2 as stereo - for stereo sources) |
| `processedPath` | WAV for the rig output (stereo). Either path may be null, not both |
| `bitDepth` | 16, 24 or 32 (float) |
| `withTransport` | `true`: the session transport starts with the recording and stops with it (RECORDING). `false`: record without touching the session (PRACTICE) |
| `countInBeats` | metronome beats played before recording (and the transport) starts; uses `setTempo` |
| `punchIn`, `punchOut` | session positions in seconds between which audio is captured; negative = off |

`recordStop()` returns `RecordResult`:

* `startSeconds` - session position of the first captured sample (0 when `withTransport` is false).
* `latencySeconds` - the round trip to compensate. Place the clip at `start = startSeconds` with
  `offset = latencySeconds` (+ the user's extra offset) so the take lines up with what was heard.
  `latencyReported` says whether the figure came from the driver or was estimated from the buffer size.
* `wraps` - when the session looped during the take, the offsets (seconds into the recording) at which each
  pass ended. Each pass is one take: clips on the same file with `offset`s 0, `wraps[0]`, `wraps[1]`, ...
* `droppedFrames` - non-zero only if the disk could not keep up.

Recording requires a running device with an input. Guitar, vocals and microphones are all "the selected
input channel"; monitoring through the rig is optional (use a rig with amp and cabinet disabled for vocals).

## 8. Offline operations

* `renderSession(sessionJson, out.wav, sampleRate (0 = device rate), bitDepth, start, end (0 = whole
  session))` - mixdown through the same mixer code, limiter included. Progress: `offlineProgress()`;
  cancel: `cancelOffline()`.
* `reamp(di.wav, rigJson, out.wav, bitDepth)` - runs a DI recording through a rig, plus 2.5 s of tail.
* `exportMp3(anyAudioFile, out.mp3, kbps)` - Windows Media Foundation MP3 encoder (stereo, 44.1 or 48 kHz).
* `computePeaks(file, buckets)` - `float[buckets * 2]` of (min, max) pairs for waveform drawing.
* `probe(file)` - sample rate, channels, frames, seconds.

## 9. Devices

`AudioDeviceService` (not the engine directly) owns device selection, persistence, status polling and
automatic reconnection; see its Javadoc. Backends: `asio` (one driver = input + output), `wasapi` (shared
or exclusive; input and output are separate endpoints), `dsound`. `AudioStatus` reports what was actually
opened, including driver-reported latency (`-1` when the driver gives none). A measured figure exists only
after the loopback test (`startLatencyTest`, `latencyTestResultMs`).

## 10. Practice: tuner, drums, looper

Used through `TunerService`, `DrumService` and `LooperService`, which keep the settings and re-send them
after `EngineStarted`. The arrays below are what the JNI layer fills; the Java facade wraps them in
`TunerReading`, `DrumState` and `LooperState`.

**Tuner**

* `tunerRead()` -> `out[3]`: `[0]` frequency in Hz (0 = no clear pitch), `[1]` clarity 0..1, `[2]` input
  level in dBFS. The engine keeps the guitar input (after input gain) in a ring buffer; this call copies the
  last ~130 ms and runs the pitch detector (YIN on a decimated copy, refined at full rate) **on the calling
  thread**, well under a millisecond. Call it at display rate (`UiClock`). When no fresh input arrives
  (device stopped) it reports no pitch after a few calls instead of repeating the last note.
  `TunerFilter` steadies the readings for display; `TunerService.analyse` names note, string and cents.
* `setTunerMute(on)` - while on, the live guitar is silent in the output (faded, like `setMonitoring`).
  The recorder and the looper still receive it; music, session, click and drums are unaffected.

**Drums**

* `drumsSet(on, pattern, volumeDb, fills)` - `pattern` indexes `description().drums()` (clamped);
  `volumeDb` -80..+12 (at or below -79 = silent); `fills` = a fill at the end of every 4th bar and a crash
  on the next bar. The drums follow `setTempo`. Switching on starts at the top of a bar; a pattern change
  while running waits for the next bar line. While the drums run, the metronome (if on) clicks on their
  beats.
* `drumsState()` -> `out[6]`: `[0]` running 0/1, `[1]` pattern index, `[2]` bar (0-based since the start),
  `[3]` beat in the bar, `[4]` beats per bar, `[5]` steps per beat.

**Looper**

* `looperEnable()` - **blocking**: allocates the loop memory (60 s stereo plus an undo layer, about 46 MB at
  48 kHz) the first time; afterwards returns at once. Returns `""` or an error such as "Not enough memory
  for the looper". Call it on `audioControl()` before the first command (`LooperService.press` does).
  Commands sent before it are ignored.
* `looperCommand(cmd)` - `1` press (the main button), `2` stop, `3` clear, `4` undo. Carried out at the
  start of the next audio block. Press walks Empty -> Recording -> Playing -> Overdubbing -> Playing ...;
  in Stopped it plays the loop from the start. Stop keeps the loop; clear empties it. Undo takes back the
  last overdub (pressed during an overdub it ends the overdub and takes it back); pressed again it redoes.
* `looperSetLevelDb(db)` - playback level, -80..+12 dB (at or below -79 = silent).
* `looperSetSync(on)` - with sync on **and the drums running**, recording and playback start on the next
  bar line and a loop closes on a whole number of bars; closing late folds the overhang over the start of
  the loop. Without drums every command acts at once.
* `looperState()` -> `out[8]`:

  | Index | Meaning |
  |---|---|
  | 0 | state: -1 no memory yet, 0 empty, 1 recording, 2 playing, 3 overdubbing, 4 stopped (`LooperState` constants) |
  | 1 | play / record position in seconds |
  | 2 | loop length in seconds (0 while the first pass is recorded) |
  | 3 | undo: 0 nothing to undo, 1 can undo, 2 can redo |
  | 4 | waiting for a bar line: 0 no, 1 to start recording, 2 to close the loop, 3 to start playing |
  | 5 | seconds recorded so far (first pass) |
  | 6 | capacity in seconds (60; 0 without memory) |
  | 7 | busy: an undo / redo is still being applied |

* The looper records the rig output **before** the guitar volume, so the guitar fader and the tuner mute do
  not change what is looped. Its playback and the drums go to the master bus only; the recorder never sees
  them. A change of tempo does not stretch an existing loop.

**Meters** (indexes from `description().meters()`): `"drums"` is the peak of the drum bus, `"looper"` the
peak of the loop playback, both after their level.
