# Byboby-lab development guide

## Layout

```
pom.xml                         Maven build (Java 21, JavaFX 21, SQLite, Jackson, jaudiotagger, JUnit 5)
native-audio/                   C++ audio engine (CMake) -> bybobylab_audio.dll      see docs/ENGINE_API.md
scripts/                        bootstrap, build, run, test, package, dev-check
src/main/java/com/bybobylab/
  app/        Launcher, BybobyLabApp, AppContext (composition root + service registry), Module, Modules, AppPaths
  core/       AppExecutors (worker threads), EventBus, Json
  audio/      AudioEngine facade (JNI / null), AudioDeviceService, AudioTypes, EngineDescription, Meters
  database/   Database (one SQLite connection, read/write callbacks), Migration
  settings/   SettingsService (write-behind key/value), SettingKeys
  library/ playback/            music library, metadata, playlists, playback queue, equalizer   [LibraryModule]
  guitar/ presets/ effects/ amplifier/   rig model, live rig, presets                          [GuitarModule]
  recording/ timeline/ mixer/ projects/ export/   projects, takes, timeline model, mixdown      [RecordingModule]
  practice/                     backing track + guitar practice                                 [PracticeModule]
  ui/         Workspace, Shell, TransportController
    controls/ Knob, LevelMeter, ParamControl, Controls, Dialogs, Icons, Theme
    util/     Fx (threading, formatting), UiClock (the one display-rate clock)
    shell/    MainWindow, TopBar, TransportBar
    settings/ SettingsWorkspace, AudioSetupPane
    music/ guitar/ recording/ practice/    the workspaces
src/main/resources/styles/      bybobylab.css (theme) + one stylesheet per workspace
src/test/java/com/bybobylab/       JUnit 5 tests, mirroring the main packages; testutil/TestAudio
```

## Architecture rules

1. **Modules.** A feature area implements `com.bybobylab.app.Module`: it declares its `Migration`s, creates
   its services in `start(AppContext)` and registers them by type (`context.register(X.class, x)`), and
   returns its `Workspace`s from `createWorkspaces` (JavaFX thread). `start` must not touch JavaFX - it
   also runs in headless tests (`AppContext.forTests(tempDir, modules)`).
2. **Services receive their dependencies through constructors.** Only module entry points and workspaces
   read from the `AppContext`. Services never reference JavaFX scene classes; UI state lives in `ui/*`.
3. **The audio engine is used through `AudioEngine`** (never `BybobyLabNative`). Blocking engine calls go
   through `context.executors().audioControl()`; parameter / transport / meter calls may come from the
   JavaFX thread. Re-send module state on `AudioDeviceService.EngineStarted`.
4. **Nothing slow on the JavaFX thread.** File scanning, metadata, artwork, imports, exports, project
   loading, peak computation and database queries that can be large run on `executors().io()`; results come
   back with `Fx.then(future, onFxThread)` or `Platform.runLater`.
5. **The database** is reached through `Database.read` / `Database.write` callbacks (transaction per write).
   Each module owns its tables and its migration list (`module` name + ascending `version`). Audio is never
   stored in SQLite - only paths and metadata.
6. **Settings** go through `SettingsService` with the keys in `SettingKeys` (modules may define further
   keys of their own with a module prefix). Reads are instant; writes are stored in the background.
7. **Tests** are JUnit 5, headless, and use `NullAudioEngine` (it records the calls it receives and can
   simulate playback progress) or - guarded by `assumeTrue(NativeLibrary.load())` - the real engine without
   opening a device. Tests create their files under `@TempDir`.

## User interface conventions

* Visual direction: **Stage Glass** - a dark room lit by two soft coloured lights, with every surface a
  sheet of glass in front of that light. The rules are written at the top of `styles/bybobylab.css`:
  * *sheet* (`-sn-sheet` fill, `-sn-edge` border, radius 14): panels, bars, cards;
  * *well* (`-sn-bg0` fill, `-sn-edge-in` border): displays, lists, text fields - anything that shows a
    signal or takes input sits in smoked glass;
  * *pop* (`-sn-pop`, opaque): menus, tooltips, dialogs. They are separate windows with nothing smooth
    behind them, so they must not be see-through;
  * *glow* only on small things that are on (lamps, selected switches, the primary button). Never put
    `-fx-effect` on a large container: JavaFX then re-renders the whole container whenever a meter in it
    moves.
  JavaFX cannot blur what is behind a node. The glass works because the light behind it is a smooth
  gradient (the two `ambient` layers in `MainWindow`); do not put detailed content behind a sheet.
  Each workspace has its own light (`.ambient.ambient-<workspace id>` in `bybobylab.css`) and
  `MainWindow.show` cross-fades it: blue / violet for MUSIC, valve amber for GUITAR, the red lamp for
  RECORDING, green for PRACTICE. A new workspace needs such a rule, otherwise it gets the default light.
  The top bar, navigation, inspector and transport bar float: their painted area is inset from their
  layout bounds with `-fx-background-insets`, and their padding is that inset plus the inner margin.
  Pedals and the amp / cab stations are objects standing on the glass and stay opaque.
  Type is Segoe UI (Semilight for page titles, Semibold for names) with Consolas for readouts, so that
  changing numbers do not shift. Use the style classes of
  `styles/bybobylab.css` (`panel`, `well`, `heading`, `caption`, `readout`, `chip`, `icon-button`,
  `led-toggle` + `mute`/`solo`/`record`, `primary`, `fader`, `nav-list`, `workspace`, ...) and the
  factories in `Controls`. Workspace-specific rules go into that workspace's own stylesheet
  (`styles/music.css`, `guitar.css`, `recording.css`, `practice.css`), which is already loaded.
  Canvas drawing uses the colour constants of `Theme`; they are opaque (most canvases paint their own
  background every frame), chosen to match glass over the dark room.
* Every control must do something real. Build parameter controls from `EngineDescription` with
  `ParamControl`; do not add a button without wiring it to working behaviour.
* Meters, playheads and position labels subscribe to `UiClock.whileShowing(node, callback)` and read
  `clock.meter(Meters.X)`, `clock.music()`, `clock.session()`. Do not create further timers for polling.
* A workspace root uses the `workspace` style class and adapts to the window size (min 1080 x 680;
  the inspector is 270 px wide and optional - return it from `Workspace.inspector()` or call
  `Shell.setInspector`).
* Messages: `Shell.toast` for brief feedback, `Dialogs` for questions and errors that need acknowledging.
* Keyboard shortcuts: `Shell.registerShortcut(actionId, description, defaultKeys, action)` (they appear in
  Settings > Interface and can be rebound).
* The bottom transport bar drives `Workspace.transport()`; when a workspace returns null the shell uses the
  `TransportController` registered in the context (the music player's).

## Working on one module in isolation

`scripts\dev-check.ps1` compiles the foundation plus the packages you name into `.build\<name>\`
(never Maven's `target\`), runs their tests and can render screenshots of the running application:

```powershell
.\scripts\dev-check.ps1 -Name guitar -Packages guitar,presets,ui/guitar -Tests
.\scripts\dev-check.ps1 -Name guitar -Packages guitar,presets,ui/guitar -Screenshots -Demo -Modules com.bybobylab.guitar.GuitarModule
```

`-Screenshots` starts the real application (real audio engine, no device opened, private data folder
`.build\<name>\home`) with only the listed modules, shows every workspace and each of its
`Workspace.screenshotStates()`, and writes PNG files to `.build\<name>\shots`. With `-Demo` the modules see
`AppContext.demoMode() == true` and seed a little sample content so the screens are not empty.
`-Window 1080x680` renders at that window size (it sets `-Dbybobylab.window`); without it the window opens at
1440 x 900 or as large as the screen allows. The application window is visible on the screen while the
screenshots are taken.

## Full build

```powershell
.\scripts\bootstrap.ps1            # once: portable JDK, Maven, CMake, Ninja, LLVM-MinGW, ASIO SDK, WiX into .tools\
.\scripts\build.ps1                # native engine + native tests + Maven package + dist\
.\scripts\run.ps1                  # start Byboby-lab from dist\
.\scripts\test.ps1                 # native tests and Java tests
.\scripts\package.ps1              # jpackage: dist\Byboby-lab\Byboby-lab.exe with a bundled runtime
.\scripts\package.ps1 -Installer   # ... plus dist\Byboby-lab-Setup-1.0.0.exe (per-user setup program, built with WiX 3)
.\scripts\export-source.ps1        # dist\Byboby-lab-source.zip: the project without generated folders
```

`build.ps1` empties `target\lib` before the Maven build (Maven never removes jars of a dependency version
that has left `pom.xml`) and rebuilds `native-audio\build` from scratch when the project folder has been
moved. `dev-check.ps1` keeps its own jar cache in `.build\lib`; delete that folder after changing a
dependency version.
