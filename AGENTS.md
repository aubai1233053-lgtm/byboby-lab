# Byboby-lab - handover notes for Codex

This file is the project's memory. It was written on 2026-12-03 on the PC where Byboby-lab was built, so that
a Codex session on another PC can pick the work up without the earlier conversations. Codex's own
memory folder does not travel with the project; everything worth knowing is here or in `docs/`.

Keep this file current: when the state, a decision or an open item changes, edit the section it is in.

## What Byboby-lab is

A Windows 11 desktop application for one guitarist: guitar effects processor and virtual amplifiers,
multitrack recording studio, practice mode and music player, built around a USB audio interface. The
target interface is the **Swissonic Audio 2** (2-in / 2-out USB).

Two parts in one process:

* a **JavaFX application** (Java 21, JavaFX 21.0.13, Maven) - 183 source files, about 32 000 lines, in
  `src/`;
* a **native C++17 audio engine** (`bybobylab_audio.dll`, CMake + Ninja + clang) - about 8 600 lines, in
  `native-audio/`, reached from Java through JNI.

Workspaces in the window: MUSIC, GUITAR, RECORDING, PRACTICE, PRESETS, PROJECTS, SETTINGS. What each one
does is in [README.md](README.md); how to use them is in [docs/USER_GUIDE.md](docs/USER_GUIDE.md).

## Review on 2026-12-15

The [desktop review](docs/APP_REVIEW_2026-12-15.md) found 12 open issues in the local tree including
the uncommitted VST3 work. Prioritize failed practice stops deleting WAVs, unsaved edits lost on
practice-to-project handoff, stale autosaves overwriting the closing snapshot, silent WAV write
failures and overly broad project detection. No application code was changed for this review.
The isolated baseline passed 1,513 native checks and 244 Java tests. Eleven extra regression checks
and a separate simulated disk failure exposed the issues. Local evidence and a test-only patch are
under `.build/audit15/`. Copies of the test patch and disk probe travel with the source in
`docs/review-2026-12-15/`. The packaged app rendered 38 demo states plus 16 wide-window states.
The wide guitar screenshot did not show the wedge. Real devices, plugin playback and the installer
were not exercised. The hardware and listening items below remain open.

## State on 2026-12-05

Feature-complete and green. Last full run on that date, after VST3 plugin hosting was added:

| | |
|---|---|
| Native engine tests | 68 tests, 1513 checks, 0 failures (3 open real devices and 1 runs a real plugin only when asked) |
| Java tests (JUnit 5, Maven) | 244 run, 0 failures, 0 errors, 0 skipped |
| Program folder | `dist\Byboby-lab\Byboby-lab.exe` built (107 MB folder with its own Java runtime); started in screenshot mode with a private data folder holding a TH-U pedal: board, inspector and the plugin list rendered |
| Setup program | `dist\Byboby-lab-Setup-1.0.0.exe` built (53 MB, one file) |
| Start-up check | `Byboby-lab.exe` was started in screenshot mode with a private data folder: exit code 0, all 38 screens rendered (incl. `guitar-tuner` and `practice-tools`), native engine `bybobylab_audio.dll` loaded, title and About page read "Byboby-lab" |
| Transfer zip | `dist\Byboby-lab-source.zip` rewritten after the last change (344 files, 1.6 MB) |
| Interface | Swissonic Audio 2 connected on 2026-12-04; its input and output opened through Byboby-lab's engine (see item 1 below) |

The test output contains two stack traces and two "Missing Cab.wav" warnings. They are produced on
purpose by tests of error handling (`a failing handler must not stop delivery`); they are not failures.

### Not verified - the next real work

Nothing below can be closed without the owner at the computer. Say so plainly whenever it comes up; do
not describe any of it as working.

1. **The Swissonic Audio 2 was connected on 2026-12-04 and a guitar was played into it, but nobody has
   heard the guitar through Byboby-lab yet.** What was
   checked, with the native test `real_interface_input_opens`
   (`set BYBOBYLAB_TEST_INTERFACE=Swissonic` then `native-audio\build\bybobylab_tests.exe real_interface`; it
   opens input + output with the output at -80 dB and monitoring off):
   * Windows shows it as "Speakers (Swissonic Audio ASIO)" (output) and "Line (Swissonic Audio ASIO)"
     (input, 2 channels). The word ASIO is only part of the name: **no Swissonic ASIO driver is
     installed** (`HKLM\SOFTWARE\ASIO` lists only "Realtek ASIO"), so Byboby-lab's ASIO list does not show it.
     The owner would have to install the manufacturer's ASIO driver for that; WASAPI exclusive works.
   * Opened and ran 3 s each with 0 dropouts: WASAPI shared (44.1 kHz, 10 ms - the Windows input format
     is 44.1 kHz and the output 48 kHz, so one side is resampled), **WASAPI exclusive 48 kHz / 128 frames
     (2.67 ms buffer; driver-reported latency 11.6 ms in + 10.7 ms out)**, WASAPI exclusive 44.1 kHz (the
     device resamples from 48 kHz), DirectSound (48 kHz, 30 ms).
   * Input with nothing played: peak about -54 to -61 dBFS; the tuner correctly reported no note.
   * **Guitar played** (test `real_interface_listen`, `set BYBOBYLAB_TEST_LISTEN=20` as well; WASAPI exclusive
     48 kHz / 128, output silent, switches socket every second): the guitar is on **input 1**; open low E
     peaked at -9.5 to -19 dBFS (good level, no clipping); input 2 stayed at about -72 dBFS. The tuner read
     E2 in 40 of 40 readings (82.45 - 83.10 Hz, the owner's string about 4 - 6 cents sharp, up to +14 at the
     pick attack); 0 dropouts in 20 s. Clarity was 0.70 - 0.84 for a quarter of the readings, so
     `TunerFilter.MIN_CLARITY` was lowered from 0.85 to 0.70 (0.85 would have blanked the display).
   Still not done: hearing the guitar through the amps (monitoring was off), recording and looping from
   it, the tuner screen itself with a real string, round-trip latency (needs a loopback cable,
   `latencyTest` exists), and unplug / reconnect while running.

2. **Nobody has listened to it.** Effects, the 8 amplifiers, the 10 cabinets and the 41 built-in presets
   pass signal-level tests, but their sound and their level balance were set by calculation. The 24 song
   tones (see "Presets") were built from knowledge of the gear on the records and level-matched with a
   synthetic test signal; nobody has compared one with its record. The tunings named in their descriptions
   were written from memory, not checked against a source.
3. **Nobody has operated it by hand.** The interface was checked through rendered screenshots and logic
   tests. Drag and drop on the pedalboard and the timeline, file dialogs and the mini-player window were
   never used with a mouse. The same holds for the glass look: every workspace was judged on screenshots,
   but hover and pressed states, the fades between workspaces, pop-up menus, system dialogs, the
   mini-player window and the "Graphite Glass" theme were styled without being seen. How smoothly the
   translucent interface repaints while meters move on the owner's PC is also unmeasured. The web search
   of the MUSIC search field was never carried out: no browser window was opened from Byboby-lab.
4. **The setup program was built but never run.** Installing would have put shortcuts on the owner's PC.
   It is also unsigned, so Windows SmartScreen will warn ("More info" > "Run anyway").

5. **Tuner, drums and looper (2026-12-04) are tested only by automated tests.** The pitch detector was fed
   synthetic plucked tones (55 Hz - 880 Hz, < 1 cent error); no real guitar was tuned with it. The drum
   kit is synthesized and its level was set by measurement; nobody has listened to it. Nobody has recorded
   or overdubbed a loop by hand. Latency between playing and the loop / drums was not measured.

6. **VST3 plugins (2026-12-05) have not been played through.** TH-U was loaded, processed a test signal,
   saved / restored its settings and drew its window through the engine (native test `plugin_runs_inside_the_rig`
   with `BYBOBYLAB_TEST_PLUGIN`). Nobody has played a guitar through a plugin pedal, edited in a plugin window
   by hand, or opened AmpliTube / BIAS FX / Guitar Rig / TONE3000 (they were only found by the scan). TH-U's
   own window showed "DEMO" in its bottom bar on that run - its licence state is TH-U's business, not
   Byboby-lab's.

When the owner reports back from real hardware, expect tuning work - preset levels, buffer defaults,
device naming, latency - rather than new features.

### Session of 2026-12-04/05: static, plugins, IR library

* **Static on the guitar.** The owner heard static. Measured with the output muted: 0 dropouts on every
  device combination; the raw Swissonic input 1 carried a steady -25 dBFS of 50 Hz hum plus tones around
  20 kHz with nothing played (input 2: -85 dBFS). That is interference at the input (cable, pickups, gain),
  not the engine. Told the owner; no code changed for it. Their settings then were WASAPI exclusive 44.1 kHz
  with output on "Realtek HD Audio 2nd output", not the Swissonic.
* **VST3 hosting.** The owner asked to take "all the amps, rooms, pedals" of Overloud TH-U into Byboby-lab.
  They cannot be copied out: the models are compiled code and the content is in encoded formats. Codex
  declined to reverse-engineer the plugin (also when the owner offered a reverse-engineering tool) and
  built VST3 hosting instead, so the owner's licensed TH-U - and any other VST3 effect - runs as a pedal.
  * Native: `plugins/PluginHost.{h,cpp}` (see ARCHITECTURE.md "VST3 plugins in the rig"), rig slot type
    `plugin`, `ProcessContext::plugins` (live rig only), JNI `plugin*` functions, `tests/PluginTests.cpp`.
    CMake builds `bybobylab_vst3` from the SDK's interfaces + hosting helpers when `.tools\vst3sdk` exists;
    `bootstrap.ps1` downloads SDK 3.8.1 (`pluginterfaces`, `base`, `public.sdk`; MIT).
  * Java: `RigModel.Pedal.plugin` (`PluginRef`: path, classId, name, vendor, base64 state),
    `EngineDescription.PLUGIN` (found by `effect("plugin")`, not in `effects()`), `guitar/PluginInstances`
    (engine instances <-> plugin pedals), `guitar/PluginLibrary` (scan cache in setting
    `guitar.plugins.scan`), `RigService` (load before `setRig`, poll edits every 0.7 s, close), browser
    section, pedal plate, inspector. Tests: `PluginRigTest` (fake plugin host).
  * Pitfall met: a method named `isPlugin()` on `Pedal` became a JSON property "plugin" (boolean) and broke
    every stored rig. Helpers on Jackson-serialised classes must not look like getters (`hostsPlugin()`).
* **IR library in subfolders.** `ImpulseResponseStore.list()` now walks subfolders and the cabinet panel's IR
  menu nests them (cabinet \ microphone \ file).
* **Other programs silent while Byboby-lab ran.** The owner wanted to hear Songsterr (browser) while playing.
  Cause: WASAPI exclusive mode on the output. New driver choice "WASAPI Exclusive input, shared output"
  (`DeviceConfig.sharedOutput`, setting `audio.sharedOutput`, native `DeviceConfig::sharedOutput` ->
  miniaudio `playback.shareMode` shared). Proved on the real devices: a second program opening the Realtek
  output got "device busy" against full exclusive and played against the new mode (0 dropouts). It is now
  the default without ASIO, and the owner's stored settings were switched to it at 48 kHz (backup of the
  database: `%APPDATA%\Byboby-lab\bybobylab.db.before-shared-output`).
  * The owner still heard nothing from other programs afterwards. Second cause: Windows' default output on
    this PC is **"FxSound Speakers"** (FxSound, a sound enhancer, also SteelSeries GG / Sonar runs); FxSound
    passes everything to "Realtek HD Audio 2nd output" - the same output Byboby-lab uses. While Byboby-lab held
    that output exclusively, FxSound lost it and never reconnected: the Core Audio session list showed no
    FxSound stream on the Realtek output even with Byboby-lab closed (Chrome's stream sat on FxSound
    Speakers). Restarting FxSound is the fix; Codex's attempt to restart it was blocked by the permission
    system, so the owner was asked to do it. The settings page and TROUBLESHOOTING.md now warn about this.
* **"The .exe does not start" (2026-12-05).** The owner had put AmpliTube 5 on the board (slot B, active). Every
  start loaded it and it crashed the process (Event Viewer: faulting module `AmpliTube 5.vst3`, 0xc0000005).
  Traced to `IPluginFactory::createInstance` itself: a null-pointer read six frames inside AmpliTube, nothing of
  Byboby-lab's above the call. AmpliTube's registry (`HKLM\SOFTWARE\IK Multimedia\AmpliTube 5`, `ResPath`)
  points its resource files to a D:\ folder that no longer exists, so it would crash in any host. Codex did
  not repair that installation (it is not an installation from IK's installer); the owner was pointed to IK's
  free AmpliTube 5 CS. What changed in Byboby-lab:
  * `guitar/PluginGuard`: a marker file `%APPDATA%\Byboby-lab\plugin-guard.json` names the plugin around every
    call that could crash the process (load, set / get state, open window); left over at the next start, the
    plugin goes on the blocked list (setting `guitar.plugins.blocked`) and is skipped. The pedal shows NOT
    RUNNING, the inspector explains and offers "Try it again" (`RigTarget.pluginProblem` / `retryPlugin`), the
    browser marks it, and a start-up notice names it (`RigService` keeps notices until the GUITAR page listens).
    For the owner's existing crash Codex wrote the marker by hand once, so the first start of the new version
    did not crash again. Tests: two new ones in `PluginRigTest`.
  * `PluginHost`: work reaches the plugin thread by `PostMessage` + an event (the caller still answers sent
    messages while it waits) instead of `SendMessage`, because COM calls are refused inside a sent message.
    This did not fix AmpliTube but is the safer design; TH-U re-checked afterwards (load, sound, state, window).
    `BYBOBYLAB_PLUGIN_TRACE=1` traces every loading / closing step; the plugin test has `..._NOSCAN` and
    `..._CRASHINFO` switches (see TROUBLESHOOTING.md).
  * The main window is restored and brought to the front after `show()`: started from a minimised or hidden
    console Windows opened it minimised (seen when Codex started it from its shell), which looks like "it
    does not start".
  * Seen, not fixed: maximised on the owner's 2560 x 1440 screen, a white striped wedge is drawn in the lower
    left of the pedalboard area (real on screen, not a capture artefact). Layouts were only ever checked up to
    1440 x 900.

### Session of 2026-12-04 on a second PC: fresh clone, two fixes

The owner asked to clone the GitHub repository on another PC (`Desktop\Byboby-lab`) and install it. This
was the first run of `bootstrap.ps1` downloading everything on a fresh PC; it and `build.ps1` worked. Two
bugs came up there and were fixed:

* **Device names in the ANSI code page.** miniaudio's DirectSound backend enumerates with
  `DirectSoundEnumerateA`, so names arrive in the system code page, not UTF-8. "Intel® Smart Sound ..."
  carried the byte 0xAE, `json::dump` threw, and `device_enumeration_is_well_formed` failed (the app's
  device list would have failed the same way). `systemTextToUtf8` in `io/AudioFile` now converts WASAPI /
  DirectSound device names, ASIO channel names and the ASIO init error message. The first PC had no device
  with such a name, which is why it never showed.
* **`run.ps1` never started the app.** PowerShell variable names ignore case: `$app = @()` (the application
  arguments) overwrote `$App` (the `dist\app` folder), so Java got `-cp \bybobylab.jar;\lib\*` and reported
  "Could not find or load main class". The lists are now `$jvmArgs` / `$appArgs`. In every script, `$x` and
  `$X` are one variable.

After both: native 65 tests / 1501 checks / 0 failures, Java 231 run / 0 failures; the app started through
`run.ps1` (engine loaded, database created) and the owner closed it. Nothing was played through it.

### Rename of 2026-12-04: SONORA became Byboby-lab

The owner asked: "change the app name to "Byboby-lab" everywhere in the code, then push it here
https://github.com/aubai1233053-lgtm/byboby-lab". Every form of the old name was replaced:

| Where | Now |
|---|---|
| Shown name, window title, docs, program folder, setup program | `Byboby-lab` (`dist\Byboby-lab\Byboby-lab.exe`, `dist\Byboby-lab-Setup-1.0.0.exe`) |
| Java packages / class prefix | `com.bybobylab` / `BybobyLab` (`BybobyLabApp`, `BybobyLabNative`); JNI symbols `Java_com_bybobylab_...` |
| Engine | `bybobylab_audio.dll`, `bybobylab_core`, `bybobylab_tests.exe`, C++ namespace `bybobylab` |
| Settings, environment, macros | `-Dbybobylab.home` / `.demo` / `.window` / `.noAudio`, `BYBOBYLAB_HOME`, `BYBOBYLAB_TEST_*`, `BYBOBYLAB_ASIO_SDK` |
| Data | `%APPDATA%\Byboby-lab\bybobylab.db`, `Documents\Byboby-lab Projects`, `Documents\Byboby-lab Practice` |
| Preset files | `.bybobylabpreset`, marker `"bybobylab-preset"`; the stylesheet is `styles/bybobylab.css` |

The old name is still written on purpose in exactly these places, all for the owner's existing data:
`AppPaths.migrateLegacyHome` copies `%APPDATA%\SONORA` to `%APPDATA%\Byboby-lab` on the first start
(renaming `sonora.db`, leaving the old folder untouched), and `PresetFile.LEGACY_FORMAT` /
`LEGACY_EXTENSION` still read `.sonorapreset` files with the `"sonora-preset"` marker (tests:
`AppPathsTest`, `LegacyPresetFileTest`). Left alone deliberately: the CSS token prefix `-sn-` (an
abbreviation, used in every stylesheet), the `--win-upgrade-uuid`, and the project folder on disk
(`Desktop\Sonora`), which is the owner's folder, not code. The migration was tested with temporary
folders only; the owner's real `%APPDATA%\SONORA` is copied the first time the renamed program starts.

### Session of 2026-12-04: tuner, drums and looper


Finished and packaged (see the state table). The owner asked: "do the tuner, Looper, and Drum beats in
PRACTICE" (after Codex had suggested them), and later "use agents to work faster". The work was stopped
once by the owner and resumed; after the resume the UI was finished in the main session and one sub-agent
wrote the tests and docs. Layout checked on screenshots at the minimum window (1080 x 680): the three
PRACTICE tool panels fit side by side; the compact tuner shows only note letters on its string chips.
Small fixes from that review: `Tuning.fromDescription` matches "d standard" etc. only as whole words;
`LooperService.enable()` allocates again when the engine reports no loop memory (failed re-allocation
after a sample-rate change); the `Engine.h` diagram now shows the processed tap before the guitar volume.


* **Engine** (all real-time safe, see the comments in `Engine.h`, `Looper.h`, `DrumMachine.h`):
  * `dsp/PitchDetector` - YIN on a decimated copy, refined at full rate. `Engine::tunerRead` copies the last
    ~130 ms of the guitar input (after input gain) from a ring `inputRecent_` and analyses it on the
    caller's thread. `setTunerMute` silences only the live guitar in the output.
  * `engine/DrumMachine` - synthesized kit (no samples), 10 one-bar patterns as lane strings, fills every
    4th bar, crash on the next phrase, pattern changes wait for the bar line. Patterns are published in
    `description.json` ("drums"). While the drums run, the metronome clicks on their beats.
  * `engine/Looper` - 60 s stereo loop + undo layer (~46 MB at 48 kHz) allocated by `looperEnable()` on a
    control thread and swapped in atomically; records the rig output before the guitar volume; undo /
    redo swaps the overdubbed range back in half-second pieces per callback starting at the play head;
    with sync and drums running it starts on bar lines and closes on whole bars.
  * Drums and loop go to the master bus only; the recorder never sees them.
  * `Engine::post` now takes a mutex: several Java threads post commands to the single-producer queue.
* **Java**: `tuner/` (Tuning incl. drop tunings and `fromDescription` for preset texts, Notes, TunerFilter,
  TunerService - registered by GUITAR and PRACTICE through `TunerService.of`), `practice/DrumService`,
  `practice/LooperService`; `ui/tuner/TunerPanel` (shared view), a tuner overlay on GUITAR, and Tuner,
  Rhythm (tempo, metronome, drums) and Looper panels on PRACTICE. Leaving PRACTICE stops drums and loop
  playback (the loop is kept); the drums always start stopped.

### Third session of 2026-12-03: transport buttons, web search

The owner sent a cut-out of the transport buttons ("fix the screenshot") and asked: "let it auto google
the songs when i type it in the search bar, and add it to a history so i can open them again".

* **Transport buttons.** Their icons sat at the left edge. `TransportBar` gives these buttons only the
  style class `transport-button` (not `button`), so nothing centred them after the stylesheet rewrite;
  `.transport-button` in `bybobylab.css` now sets `-fx-alignment: CENTER`. The same holds for any control
  whose style classes are replaced with `setAll`: it inherits nothing from `.button`.
* **Web search** - read as: the search field of MUSIC. That reading was Codex's choice, the owner did not
  confirm it; PRESETS and PRACTICE have search fields too and were left alone.
  * `library/WebSearchService`: builds the Google / YouTube address, keeps the history in the new table
    `web_searches` (library migration 4; a repeated text moves to the top and counts up), and holds the two
    settings `music.webSearch.site` and `music.webSearch.auto` (default on).
  * `ui/music/MusicWorkspace`: Enter in the search field searches the web. When the text (3+ characters)
    matches nothing in the library, a strip says so; with AUTO SEARCH on, the search opens by itself 1.8 s
    after the last keystroke, once per text. `MusicUi.searchWeb` records the search and opens the page
    with `Desktop.browse` on the I/O pool.
  * `ui/music/WebSearchesView`: the "Web Searches" page in the sidebar - history, open again, remove,
    clear, the site switch and the AUTO SEARCH switch.
  * **Demo mode never opens the browser** (`AppContext.demoMode()` in `MusicUi.searchWeb`), so screenshot
    runs cannot open browser windows on the owner's PC. Keep it that way.
  * Byboby-lab plays nothing from the web and must not start to: no scraping, streaming or downloading of
    music. A search is a page in the owner's own browser.
  * Not done for real: no browser window was ever opened from Byboby-lab, and nobody typed into the field.
    Tested are the history, the addresses and that Java 21 on this PC reports browsing as supported.
* A track table with a search that finds nothing now says "No track here matches the search" instead of
  the page's "library is empty" invitation (`TrackTable.setEmptyPlaceholder`).

### Second session of 2026-12-03: glass interface and song tones

The owner asked for a "glassy and beautiful" interface and for tone presets for metal songs.

* **Stage Glass look.** `styles/bybobylab.css` was rewritten and `guitar.css`, `music.css`, `recording.css`
  were converted; `Theme.java` (canvas colours) and `Knob.java` (glass dial) follow. `MainWindow` got two
  `ambient` layers behind everything and cross-fades the light when the workspace changes. The design
  rules are at the top of `bybobylab.css` and in [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) - read them
  before styling anything. The second theme is now "Graphite Glass" (`theme-graphite.css`, white light).
* **24 song-tone presets** in five artist categories, 41 built-in presets in total - see "Presets" below.
* **Small windows.** The owner's screen offers 1536 x 816 (1080p at 125 %), less than the old fixed
  1440 x 900 first-start size, so `BybobyLabApp.restoreBounds` now limits the first window to the screen.
  The GUITAR page adapts instead of being cut off on the right: `PresetBar.fit()` drops the word COMPARE,
  then the two chips, then narrows the preset name; `InputPanel` drops the rate / buffer / engine column
  (the top bar shows it too), then the output meters; buttons keep their whole labels. As a last resort
  the page scrolls sideways. Seen on screenshots at 1080 x 680 (the minimum, inspector open: everything
  fits) and at 1440 x 816; the sizes in between and resizing by hand were not looked at.
* `-Dbybobylab.window=1100x700` opens the window at exactly that size, and `dev-check.ps1 -Window 1100x700`
  passes it on - use it to look at a layout at a given size.
* A screenshot run shows the real application window on the owner's screen for its whole duration. Keep
  such runs few, and limit them with `-Modules` when only one area changed.

### First session of 2026-12-03: packaging and handover

* `scripts\build.ps1` now deletes `target\lib` before the Maven build. Before that, JavaFX **25.0.5** jars
  left behind by an abandoned Java upgrade were still copied into `dist\app\lib` and sat on the class
  path of the packaged program next to the 21.0.13 ones.
* `scripts\build.ps1` now notices a native build folder that was configured at another path (project
  copied or moved) and rebuilds it instead of failing. The comparison was checked; a real move was not.
* `scripts\bootstrap.ps1` also unpacks the WiX Toolset 3.14 into `.tools\wix` (skip with `-SkipWix`);
  `scripts\package.ps1 -Installer` uses it to build `dist\Byboby-lab-Setup-1.0.0.exe`.
* New `scripts\export-source.ps1` writes `dist\Byboby-lab-source.zip` (293 files then, 1.5 MB) for moving the
  project. The zip was unpacked into a different folder on the same PC and `build.ps1` was run there:
  the native engine configured and built from scratch, 52 native and 192 Java tests passed. That run used
  the toolchain already on this PC, so `bootstrap.ps1` downloading everything on a fresh PC was not
  repeated.

## The owner

* One person, working on Windows 11 with VS Code and Codex. Writes short, informal requests; turn
  them into complete work and explain results in plain language, without assuming build-tool knowledge.
* Asked from the start for a complete, working application **and honest reporting of what is not
  verified**. Never round "built and tested" up to "works on your interface".
* Plays metal and alternative rock. Asked for tones "mostly from Metallica", then Megadeth, Slipknot,
  Radiohead and Deftones - further preset requests will likely be in that territory.
* Wants the interface to look good, not only to work: "glassy and beautiful", "visually appealing".
* **Stay on Java 21 and JavaFX 21.0.13.** On 2026-12-02 a GitHub Copilot "Java upgrade" session moved the
  project to Java 25; the owner stopped it and had the useful parts kept and the rest undone. Do not
  upgrade the Java or JavaFX version unless asked. The folder `.github\modernize\` is a leftover of that
  Copilot tool (two hook scripts); it does nothing for the build.

## Setting up on a new PC

Needs: Windows 11 x64, an internet connection for the first build, about 2 GB of disk. No administrator
rights and nothing installed system-wide - every tool lives in `.tools\` inside the project.

```powershell
# in the project folder
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\bootstrap.ps1          # once, ~500 MB of downloads
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\build.ps1              # engine + all tests + dist\app
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\package.ps1 -Installer # dist\Byboby-lab\Byboby-lab.exe + setup program
```

What arrives depends on how the project was sent:

* **`Byboby-lab-source.zip`** (made by `scripts\export-source.ps1`): sources, scripts and docs only. Run all
  three commands above.
* **The whole folder** including `.tools\`: `bootstrap.ps1` finds everything and downloads nothing.
  `build.ps1` still needs the internet once, because Maven keeps its downloaded libraries in
  `%USERPROFILE%\.m2`, which is outside the project. If the folder is at a different path than before,
  `build.ps1` rebuilds the native part from scratch by itself.

To only *use* Byboby-lab on another PC, none of this is needed: copy the folder `dist\Byboby-lab\` (all of it,
not just the `.exe`) or run `dist\Byboby-lab-Setup-1.0.0.exe` there.

Problems while building or starting: [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md).

## Commands

| Task | Command |
|---|---|
| Download the toolchain | `scripts\bootstrap.ps1` (`-SkipAsio`, `-SkipWix`) |
| Full build with all tests | `scripts\build.ps1` (`-SkipTests`, `-SkipNative`) |
| Start from `dist\app` | `scripts\run.ps1` (`-Dbybobylab.home=DIR` for a separate data folder) |
| Tests only | `scripts\test.ps1` (`-Devices` also opens this PC's real outputs, silently) |
| Program folder | `scripts\package.ps1` -> `dist\Byboby-lab\Byboby-lab.exe` |
| Program folder + setup program | `scripts\package.ps1 -Installer` -> `dist\Byboby-lab-Setup-1.0.0.exe` |
| Fast loop on one area | `scripts\dev-check.ps1 -Name guitar -Packages guitar,presets,ui/guitar -Tests` |
| Everything, without Maven | `scripts\dev-check.ps1 -Name all -All -Tests` |
| Screenshots of every screen | `scripts\dev-check.ps1 -Name all -All -Screenshots -Demo` -> `.build\all\shots\*.png` (`-Window 1080x680` for a given window size, `-Modules com.bybobylab.guitar.GuitarModule` for one area) |
| Zip the project for transfer | `scripts\export-source.ps1` -> `dist\Byboby-lab-source.zip` |

### Running things from a Codex session

* `java`, `mvn`, `cmake`, `ninja` and `clang++` are **not on PATH**. Either call the scripts with
  `powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\<name>.ps1`, or dot-source
  `. .\scripts\env.ps1` at the start of every command that needs a tool - PATH does not survive from one
  tool call to the next.
* The scripts are written for **Windows PowerShell 5.1**: no `&&`, no ternary operator, and anything a
  native program writes to stderr becomes an error record. Java logs to stderr, which is why the scripts
  start Java through `Start-Process` with redirected output. Keep new script code 5.1-compatible.
* Python was not installed on the first PC; no script depends on it.
* Since 2026-12-04 the project is a **git repository** (branch `main`), pushed at the owner's request to
  the **public** GitHub repository https://github.com/aubai1233053-lgtm/byboby-lab. Commit or push only
  when the owner asks. The repository uses the owner's GitHub no-reply address as commit e-mail (set in
  the repository's own git config), so their private address is not published - keep it that way.
  A fresh clone does not carry that setting: before the first commit there, set `user.name`
  `aubai1233053-lgtm` and `user.email` `287539144+aubai1233053-lgtm@users.noreply.github.com` with
  `git config` (no `--global`).
  `.gitignore` keeps `.tools\` (with the proprietary ASIO SDK), `dist\`, `target\`, `.build\`,
  `native-audio\build\` and `.vscode\` out of it.
* A full `build.ps1` takes a few minutes; `dev-check.ps1` on one area takes seconds and never touches
  Maven's `target\`.

### Checking the packaged program without touching the owner's data

`Byboby-lab.exe` takes application arguments but not `-D` options; pass those through the environment:

```powershell
$env:JAVA_TOOL_OPTIONS = "-Dbybobylab.home=C:\Temp\bybobylab-check -Dbybobylab.demo=true"
$p = Start-Process .\dist\Byboby-lab\Byboby-lab.exe -ArgumentList "--screenshots=C:\Temp\bybobylab-shots" -PassThru
$p.WaitForExit(150000); $p.ExitCode      # 0, and one PNG per screen in the folder
$env:JAVA_TOOL_OPTIONS = $null
```

Screenshot mode loads the real engine, opens no audio device, renders every workspace and each of its
`Workspace.screenshotStates()`, and exits. Read the PNG files to see the result. Look at the top of a
screenshot: a red banner "The audio engine is not available" means `bybobylab_audio.dll` did not load.

## Where things are

```
AGENTS.md               this file
README.md               overview, status table, install, limitations, licences
pom.xml                 Maven build: Java 21, JavaFX 21.0.13, SQLite JDBC, Jackson, jaudiotagger, JUnit 5
scripts/                bootstrap, env, build, run, test, package, dev-check, export-source
docs/                   USER_GUIDE, ARCHITECTURE, ENGINE_API, AUDIO_DRIVERS, DEVELOPMENT, TROUBLESHOOTING
native-audio/           C++ engine
  CMakeLists.txt        bybobylab_core (static) -> bybobylab_audio.dll (JNI) and bybobylab_tests.exe
  src/core/             DSP helpers, FFT, oversampler, lock-free real-time primitives
  src/dsp/              Rig, Amp (8 models), Cabinet (convolution), PitchDetector (tuner), effects/ (17 effects + Catalog.cpp)
  src/engine/           Engine (device callback, transport, record state machine), MusicPlayer, Session
                        (multitrack mixer), Recorder, TimeStretch, Offline (render, re-amp), DrumMachine, Looper
  src/io/               AsioBackend, MiniaudioBackend (WASAPI / DirectSound), AudioFile (decoders, writers)
  src/plugins/          PluginHost - VST3 hosting (plugin thread, instances keyed by pedal id)
  src/jni/              bybobylab_jni.cpp - the only JNI code
  tests/                DspTests.cpp, EngineTests.cpp, PracticeTests.cpp (tuner, drums, looper), own tiny test framework
  third_party/          miniaudio.h, stb_vorbis.c, json.hpp (downloaded by bootstrap, kept in the tree)
src/main/java/com/bybobylab/
  app/                  Launcher (main), BybobyLabApp, AppContext, Module, Modules, AppPaths
  core/ database/ settings/ audio/        foundation; audio/AudioEngine is the facade over the DLL
  library/ playback/                      MUSIC                              [LibraryModule]
  guitar/ presets/ effects/ amplifier/    GUITAR, PRESETS                    [GuitarModule]
  recording/ timeline/ mixer/ projects/ export/   RECORDING, PROJECTS        [RecordingModule]
  practice/                               PRACTICE, drums and looper services   [PracticeModule]
  tuner/                                  tuner (shared by GUITAR and PRACTICE)
  ui/                   shell/, controls/, util/, and one package per workspace
src/main/resources/
  engine/description.json   the engine's own list of effects, amps and cabinets - generated, see below
  presets/                  41 built-in presets (*.bybobylabpreset) + builtin.index (display order)
  styles/                   bybobylab.css (Stage Glass theme and its rules) + one stylesheet per workspace
                            + theme-graphite.css (the white-light variant)
src/test/java/com/bybobylab/   JUnit 5 tests mirroring the main packages
```

Generated, never edit, never send: `.tools\` (toolchain, 1.7 GB), `.build\` (dev-check output),
`target\` (Maven), `native-audio\build\` (CMake), `dist\` (`app\` = runnable jars + DLL, `Byboby-lab\` =
packaged program, the setup program, the source zip).

The owner's data is outside the project: settings, library and presets in `%APPDATA%\Byboby-lab\`
(`bybobylab.db`, `logs\`, caches), recording projects in `Documents\Byboby-lab Projects\`, practice takes in
`Documents\Byboby-lab Practice\`. `-Dbybobylab.home=DIR` or the environment variable `BYBOBYLAB_HOME` moves the
first one. Copy those folders too if the owner wants their library and presets on the other PC.

## How it is built - the parts that matter when changing it

Read [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) and [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) before a
change of any size, and [docs/ENGINE_API.md](docs/ENGINE_API.md) before touching anything that talks to
the engine. The rules that are easiest to break:

* **Modules.** A feature area implements `com.bybobylab.app.Module`: it declares database migrations, creates
  and registers its services in `start(AppContext)`, and returns its workspaces. `start` must not touch
  JavaFX, because it also runs in headless tests. The four modules and their order are in `Modules.java`.
* **The engine is used only through `AudioEngine`**, never `BybobyLabNative`. Blocking calls (devices,
  `setRig`, `sessionLoad`, record start / stop) go through `executors().audioControl()`; parameter,
  transport and meter calls may come from the JavaFX thread.
* **Re-send state on `AudioDeviceService.EngineStarted`.** After every device open the engine keeps only
  what it is told again (rig, session, EQ, volumes, tempo).
* **The engine never calls Java.** Java polls meters and positions 30 times a second through `UiClock`.
  Do not add further timers.
* **The audio callback is real-time code**: no locks, allocation, files or JVM. Structural changes arrive
  as fully built objects through an atomic exchange. The list of rules is in ARCHITECTURE.md.
* **Never substitute a device.** Byboby-lab opens exactly the device the user applied; when it is missing it
  says so and waits. This is deliberate behaviour, not a missing feature.
* **Nothing slow on the JavaFX thread**; database access only through `Database.read` / `Database.write`.
* **Every control does something real.** Parameter controls are built from `EngineDescription` with
  `ParamControl`, not from hard-coded lists.
* **The look is "Stage Glass"**: glass sheets in front of a soft coloured light that changes per
  workspace. Use the tokens (`-sn-sheet`, `-sn-edge`, `-sn-bg0`, `-sn-edge-in`, `-sn-pop`, `-sn-select`)
  and style classes of `styles/bybobylab.css` and the factories in `ui/controls/Controls`; do not write new
  hex colours into a workspace stylesheet. Two things break it quickly: an opaque background on a new
  container (it punches a hole in the glass), and `-fx-effect` on a large container (it makes JavaFX
  re-render the container on every meter frame). Pop-up windows are the exception and must be opaque.
* **Tests** are headless JUnit 5 against `NullAudioEngine`, or against the real DLL without a device
  behind `assumeTrue(NativeLibrary.load())`. Files go under `@TempDir`.

### Presets

A built-in preset is a `.bybobylabpreset` file in `src\main\resources\presets\` listed in `builtin.index`.
The first 17 are general tones (Clean Studio ... Bass DI). The other 24 aim at one recording each and use
the artist as category, so the preset browser shows a filter per artist: Metallica (10), Megadeth (3),
Slipknot (3), Radiohead (4), Deftones (4). The full list is in
[docs/USER_GUIDE.md](docs/USER_GUIDE.md).

Rules that `BuiltInPresetsTest` enforces, and that a new preset must meet:

* every pedal lists every parameter of its effect, inside its range (the catalogue is
  `engine/description.json`); the amplifier lists all 8;
* time effects are `post: true`, drive effects `post: false`; a high-gain preset starts with an enabled
  noise gate in front;
* **no two built-in presets may share the same pedal chain + amplifier model + cabinet model.** With many
  metal tones on few amplifiers this is the rule that bites: vary the chain for a tonal reason;
* names and ids are unique; together the presets use every effect and every amplifier model.

Conventions for a song tone: name "Song - Role", category = artist, tags with artist and album, and a
description that says what the chain does, which recording it aims at ("aimed at", never "matches") and
the tuning. Level-match a new preset against the existing ones instead of guessing: re-amp a test signal
through each with `AudioEngine.reamp` and compare the RMS (high-gain rhythm tones sit around -14 to
-16 dB RMS for a -12 dBFS input, leads around -11). Fast check without Maven:
`scripts\dev-check.ps1 -Name presets -Packages guitar,presets,effects,amplifier,ui/guitar -Tests`.

Known and left alone: the original 17 presets differ by about 20 dB in loudness on that test (Funk Wah
loudest, Acoustic Simulation quietest). Evening them out is a listening job for the owner.

### Things that are generated or duplicated

* `src\main\resources\engine\description.json` is written by `build.ps1` from
  `bybobylab_tests.exe --describe`. After changing effects, amplifiers or cabinets in C++, run `build.ps1`
  (not only Maven or `dev-check.ps1`), otherwise the interface shows the old list.
* The version number `1.0.0` is written in five places: `pom.xml`, `scripts\package.ps1` (several times),
  `native-audio\CMakeLists.txt`, `native-audio\src\engine\Engine.cpp` and the About page in
  `ui\settings\SettingsWorkspace.java`.
* `--win-upgrade-uuid` in `package.ps1` must stay as it is. It is what lets a newer setup program replace
  an installed older version.
* `dev-check.ps1` caches dependency jars in `.build\lib` and only fills it when it is nearly empty. After
  changing a dependency version in `pom.xml`, delete `.build\lib`.

## Decisions already made

| Decision | Reason |
|---|---|
| Java 21 + JavaFX 21.0.13, no upgrade | The owner stopped a move to Java 25 on 2026-12-02. |
| Own C++ engine on miniaudio + own ASIO host, not JUCE | JUCE 8 on Windows needs the Microsoft C++ toolchain (administrator install, several GB) and is AGPLv3 or commercial. Details in ARCHITECTURE.md. |
| Portable toolchain in `.tools\`, clang from LLVM-MinGW | No administrator rights, nothing system-wide, the same versions on every PC (pinned at the top of `bootstrap.ps1`). |
| DLL linked with `-static` | `bybobylab_audio.dll` needs no compiler runtime DLLs next to it. |
| No `-ffast-math` | The engine relies on `std::isfinite` to contain NaN / Inf. |
| jpackage program folder + per-user setup program | No Java needed on the target PC; the setup program installs without administrator rights. |
| Glass is faked with translucent fills over a smooth light field, no real blur | JavaFX 21 has no backdrop blur. Blurring a snapshot of the scene would cost CPU in an audio program and lag behind moving meters. |
| Song tones are named after the song and filed under the artist | It is how the owner asked for them and how they are found. README states that there is no affiliation; nothing from a recording is included. |
| "Google the song" opens the owner's browser; Byboby-lab shows no results itself and plays nothing from the web | JavaFX's embedded browser is a separate 80 MB module that plays web video poorly, and fetching music from sites is neither licensed nor allowed by them. Automatic search is on by default because the owner asked for "auto"; it can be switched off on the Web Searches page. |
| MP3 export and AAC / M4A / WMA decoding through Windows Media Foundation | No codec licences to ship. Windows "N" editions need the Media Feature Pack. |
| Third-party amp simulators are hosted as VST3 plugins, never taken apart | The owner asked for TH-U's content inside Byboby-lab (2026-12-05). Its models are compiled code; copying them would mean reverse-engineering a commercial product. Hosting runs the owner's licensed copy, unchanged, with all its content. |
| Plugin instances live in the plugin host, keyed by pedal id; one plugin thread with a message loop | Rig rebuilds must not reload a plugin (TH-U takes ~1.3 s), and VST3 plugins expect their UI-thread calls on one thread that pumps messages. |

## Before Byboby-lab is given to other people

* There is no licence file for Byboby-lab's own code; the owner has not chosen one.
* The ASIO backend is compiled against the Steinberg ASIO SDK (proprietary licence or GPLv3). Binaries
  built with it may only be distributed under compatible terms; `bootstrap.ps1 -SkipAsio` builds without
  it. See [docs/AUDIO_DRIVERS.md](docs/AUDIO_DRIVERS.md#asio-licensing-note).
* Neither `.exe` is code-signed.

Known limitations of the application itself are listed at the end of [README.md](README.md).
