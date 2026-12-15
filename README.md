# Byboby-lab

Guitar effects processor, virtual amplifiers, multitrack recording studio and music player for
Windows 11, built around a USB audio interface (target hardware: Swissonic Audio 2).

Byboby-lab is a JavaFX desktop application (Java 21) on top of its own native C++ audio engine
(`bybobylab_audio.dll`), connected through JNI. Three workspaces share one engine and one design:

| Workspace | What it does |
|---|---|
| **MUSIC** | Library (import files and folders, tags, artwork), albums / artists / genres / playlists / favourites / history, queue, shuffle, repeat, gapless playback, 10-band equalizer with presets, lyrics and synchronised `.lrc` lyrics, spectrum visualizer, waveform seek bar, listening statistics, mini-player; a song that is not in the library is looked up on Google or YouTube in your browser, with a history of those searches |
| **GUITAR** | Live guitar through a virtual pedalboard (17 effects), 8 amplifier models and a convolution cabinet (10 built-in cabinets, 3 microphone types, your own impulse responses); 41 built-in presets - 24 of them aimed at the guitar tone of songs by Metallica, Megadeth, Slipknot, Radiohead and Deftones - plus your own, A/B compare, undo; **your own VST3 plugins** (TH-U, AmpliTube, BIAS FX, Guitar Rig, ...) as pedals with their own windows, their settings kept in presets; a guitar tuner over the pedalboard (standard, E-flat, D standard and drop tunings down to Drop A, chromatic; mutes the guitar while you tune) |
| **RECORDING** | Projects, multitrack timeline with waveforms, clip move / trim / split, loop and punch, count-in and metronome, takes, DI recording and re-amping, mixer with insert effects, WAV / MP3 export |
| **PRACTICE** | Backing track from the library + guitar through the rig, independent levels and meters, A-B loop, speed 50-125 % with pitch preserved, takes with history; tuner; metronome and drum beats (10 synthesized patterns from rock beat to blast beat, fills); a looper with overdub and undo (up to 60 s, can follow the drums' bars) |
| **PRESETS / PROJECTS / SETTINGS** | Preset browser, project browser, audio device configuration with input test and latency measurement |

## Status - read this first

| | |
|---|---|
| **Built and tested on this machine** | Native engine: 52 automated tests. Java application: 199 automated tests (they include calls into the real engine). Full build, `dist\` folder and the packaged `Byboby-lab.exe` were produced and started. |
| **Tested on real audio devices** | This PC's onboard output through WASAPI shared, WASAPI exclusive and DirectSound, and the installed "Realtek ASIO" driver (open, stream, close). Playback, gapless hand-over, the multitrack mixer and metering were run through the real output with the master muted. |
| **VST3 plugins (2026-12-05)** | Tested by loading Overloud TH-U through the engine: scan (found TH-U, AmpliTube 5, BIAS FX 2, Guitar Rig 7, TONE3000, EdgeSound Pedalboard), load, processing a test signal, settings saved and restored, a sample-rate change, its window opened and drawn. Not done: playing a guitar through a plugin, and editing in a plugin's window by hand (picking up those edits is tested with a stand-in plugin). |
| **Not verified - hardware was not available** | **Everything involving the Swissonic Audio 2**: the interface was never connected to the development PC. No guitar or microphone input was ever opened, so live monitoring, input metering, real latency, recording from an input, and device unplug / reconnect have not been tried on hardware. The tuner and the looper listen to that input, so they have never heard a real guitar either. |
| **Not verified by ear** | Nobody has listened to the effects, amplifiers, cabinets or the 41 built-in presets. They pass signal-level tests (frequency response, harmonics, levels, stability) and are accepted by the engine, but their sound and level balance were set by calculation. That includes the 24 song tones: they were built from knowledge of the equipment on the records and level-matched by measurement, not compared with the records; the tunings in their descriptions were written from memory. Expect to adjust them. The same holds for the practice **drums**: the kit is synthesized and its level was set by measurement; nobody has listened to it. |
| **Not verified by hand** | The interface was checked through rendered screenshots and tests of the logic behind it. Mouse work - drag and drop on the pedalboard and timeline, file dialogs, the mini-player window - was not operated by a person. The glass look was judged on those screenshots too: hover and pressed states, the fade between workspaces, pop-up menus, dialogs and the mini-player were styled but not seen. The web search was never carried out for real either: its history and the addresses it builds are tested, and Java reports that it can open the default browser on the development PC, but no browser window was opened from Byboby-lab. The **tuner** was checked only with computer-generated plucked notes (55 - 880 Hz, error under one cent) in automated tests - no real guitar was tuned with it. Nobody has recorded or overdubbed a loop with the **looper** by hand, and the delay between playing and hearing the loop or the drums was not measured. |

Details per area: [docs/AUDIO_DRIVERS.md](docs/AUDIO_DRIVERS.md#verification-status).

## Install and run

Requirements: Windows 11 (x64), about 2 GB of free disk space for the build tools, an internet connection
for the first build. No administrator rights and no system-wide installation are needed.

```powershell
# in the project folder
powershell -ExecutionPolicy Bypass -File .\scripts\bootstrap.ps1   # once: portable JDK 21, Maven, CMake, Ninja, clang, ASIO SDK, VST3 SDK, WiX -> .tools\
powershell -ExecutionPolicy Bypass -File .\scripts\build.ps1       # engine + tests + application -> dist\app
powershell -ExecutionPolicy Bypass -File .\scripts\run.ps1         # start Byboby-lab
```

To get a self-contained program that does not need the build tools:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\package.ps1              # -> dist\Byboby-lab\Byboby-lab.exe (own Java runtime, ~106 MB folder)
powershell -ExecutionPolicy Bypass -File .\scripts\package.ps1 -Installer   # ... and dist\Byboby-lab-Setup-1.0.0.exe (one file, ~53 MB)
```

There are two ways to put Byboby-lab on another Windows 11 PC; neither needs Java or the build tools there:

* **Copy the folder** `dist\Byboby-lab\` - the whole folder, `Byboby-lab.exe` does not run on its own - and start
  `Byboby-lab.exe`.
* **Run the setup program** `dist\Byboby-lab-Setup-1.0.0.exe`. It installs for the current user without
  administrator rights and adds a Start menu entry and a desktop shortcut. It is not code-signed, so
  Windows SmartScreen shows a warning: choose **More info**, then **Run anyway**. The setup program was
  built on the development PC but not run there.

To move the *project* (to keep developing it), run `.\scripts\export-source.ps1` and send
`dist\Byboby-lab-source.zip`; on the other PC unpack it and run `bootstrap.ps1` and `build.ps1` as above.
[CLAUDE.md](CLAUDE.md) holds the handover notes.

Your data: settings, library and presets are in `%APPDATA%\Byboby-lab\`, recording projects in
`Documents\Byboby-lab Projects\`, practice takes in `Documents\Byboby-lab Practice\`.

## First start with the Swissonic Audio 2

1. Install the Swissonic driver from the manufacturer's download page and connect the interface.
2. Start Byboby-lab. A blue bar says that no interface has been selected - click **Set up audio interface**
   (or SETTINGS > Audio).
3. Press **Rescan devices**. If a device reports the name "Swissonic", the panel shows it and offers
   **Select it**; otherwise choose it from the lists by the name Windows shows.
4. Driver type: **ASIO** if the Swissonic driver is listed there, otherwise **WASAPI Exclusive input, shared
   output** (other programs, like a browser, stay audible; plain *WASAPI Exclusive* silences them).
5. Choose the **guitar input channel**, the output pair, a sample rate (48 000 Hz) and the buffer preset
   **Low Latency**, then **Apply**.
6. Follow **Input test and calibration** on the same page, then open GUITAR.

Byboby-lab only ever opens the device you applied. If it is missing it says so and waits; it does not switch
to another device by itself.

The full walk-through - effects, amplifier tones, recording, backing tracks, projects - is in
[docs/USER_GUIDE.md](docs/USER_GUIDE.md).

## Tests

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\test.ps1            # native tests + Java tests, no hardware needed
powershell -ExecutionPolicy Bypass -File .\scripts\test.ps1 -Devices   # also opens this PC's real devices, silently
```

To run an installed plugin through the engine as well, set `BYBOBYLAB_TEST_PLUGIN` to its `.vst3` file and
run `native-audio\build\bybobylab_tests.exe plugin` (`BYBOBYLAB_TEST_PLUGIN_WINDOW=<seconds>` also opens its
window).

## Project layout

```
pom.xml                 Maven build of the Java application
native-audio/           C++17 audio engine (CMake): DSP, devices, music player, session mixer, recorder, JNI
  src/dsp/              effects, amplifier, cabinet convolution, rig, pitch detector (tuner)
  src/engine/           engine, music player, session, recorder, time stretching, offline render, drums, looper
  src/io/               ASIO host, WASAPI / DirectSound (miniaudio), decoders, WAV / MP3 writers
  src/plugins/          VST3 plugin host (plugins as pedals of the live rig)
  tests/                native test suite
src/main/java/com/bybobylab/
  app core audio database settings          foundation
  library playback                          music library and player
  guitar presets effects amplifier          rig, presets
  recording timeline mixer projects export  recording studio
  practice                                  practice mode, drums, looper
  tuner                                     tuner (GUITAR and PRACTICE)
  ui/...                                    shell, controls and one package per workspace
src/main/resources/     theme stylesheets, built-in presets, engine description
src/test/java/          JUnit 5 tests
scripts/                bootstrap, build, run, test, package, dev-check, export-source
docs/                   user guide, architecture, engine API, drivers, troubleshooting, development
CLAUDE.md               handover notes: state, decisions, open items, how to set up on a new PC
```

## Documentation

| | |
|---|---|
| [docs/USER_GUIDE.md](docs/USER_GUIDE.md) | Using Byboby-lab: audio setup, guitar tones, recording, practice, tuner, drums and looper, projects |
| [docs/AUDIO_DRIVERS.md](docs/AUDIO_DRIVERS.md) | ASIO / WASAPI, the Swissonic Audio 2, buffers and latency, what was verified |
| [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md) | Build, start-up, device, playback and recording problems |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | How the application and the engine are built, and why the engine is not JUCE |
| [docs/ENGINE_API.md](docs/ENGINE_API.md) | The engine's interface and JSON formats |
| [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) | Conventions and the isolated build / test / screenshot loop |

## Known limitations

* One input source is recorded at a time: the selected input channel (mono), or inputs 1+2 as a stereo
  file. Several tracks are built up take by take.
* The octaver is an analog-style design and tracks single notes; use the pitch shifter for chords.
* Playback speed in practice mode covers 50-125 %. A take recorded at another speed than 100 % is
  replayed on its own, without its backing track.
* The practice drums and the looper are heard, not recorded: neither a practice take nor a recording
  project contains them. A loop is not stretched when the tempo changes afterwards; it holds at most 60 s.
* The tuner shows the tuning a preset asks for, but it cannot retune the guitar: the pegs are yours.
* MP3 export uses the encoder that ships with Windows; "N" editions need the Media Feature Pack.
* Searching the web opens a result page in your browser. Byboby-lab does not play, stream or download music
  from the internet; the library holds only files on this computer.
* Latency figures shown as "driver-reported" are the driver's claim. A measured figure exists only after
  the loopback test in SETTINGS > Audio.
* Exported presets do not contain impulse-response files; on another computer the cabinet falls back to
  a built-in model unless the same IR has been imported there.
* On this PC's onboard sound, WASAPI exclusive mode at a 256-sample buffer lost audio once in a
  ten-second run; shared mode did not. What a given interface achieves has to be tried on it.
* VST3 plugins play only in the live guitar rig (GUITAR, PRACTICE). Track effects in RECORDING and
  re-amping pass a plugin pedal through unchanged. A plugin's latency is not compensated when a take is
  aligned. Instruments and VST2 / AAX plugins are not supported. A preset with a plugin needs that plugin
  (and its licence) installed on the PC that plays it. Plugins run inside Byboby-lab's process: one that
  crashes closes Byboby-lab, which then switches that plugin off at the next start.

## Licences

Byboby-lab's own code is in this repository without a licence file - add the one you want before
publishing it. Third-party components: JavaFX (GPLv2 with Classpath exception), SQLite JDBC (Apache 2.0),
Jackson (Apache 2.0), jaudiotagger (LGPL), SLF4J (MIT), miniaudio (public domain / MIT-0), stb_vorbis
(public domain / MIT), nlohmann/json (MIT). The ASIO backend is built against the Steinberg ASIO SDK,
which is downloaded by `bootstrap.ps1` and is offered under a proprietary licence or GPLv3 - see
[docs/AUDIO_DRIVERS.md](docs/AUDIO_DRIVERS.md#asio-licensing-note) before distributing binaries. ASIO is
a trademark of Steinberg Media Technologies GmbH. Plugin hosting uses the interface headers and hosting
helpers of the Steinberg VST3 SDK 3.8 (MIT licence), also downloaded by `bootstrap.ps1`; VST is a
trademark of Steinberg Media Technologies GmbH. Plugins themselves are not part of Byboby-lab: each one is
installed and licensed by its owner.

Some built-in presets carry the name of a song and are filed under the name of the artist. The names
only say which recorded guitar tone a preset aims at. Byboby-lab is not affiliated with or endorsed by any of
those artists, and the presets contain no part of their recordings.
