# Troubleshooting

## Building

| Symptom | What to do |
|---|---|
| `'java' was not found` / `'cmake' was not found` when running a script | Run `.\scripts\bootstrap.ps1` once. It downloads a portable JDK 21, Maven, CMake, Ninja and the LLVM-MinGW compiler into `.tools\` - nothing is installed system-wide. |
| PowerShell refuses to run the scripts ("running scripts is disabled") | Start them as `powershell -ExecutionPolicy Bypass -File .\scripts\build.ps1`, or run `Set-ExecutionPolicy -Scope Process Bypass` in that window first. |
| `ASIO backend: disabled (ASIO SDK not found)` during the native build | The Steinberg ASIO SDK could not be downloaded. Re-run `bootstrap.ps1` with a working internet connection, or unpack the SDK yourself to `.tools\asiosdk` (so that `.tools\asiosdk\common\iasiodrv.h` exists). Without it Byboby-lab builds and runs with WASAPI and DirectSound. |
| A download fails in `bootstrap.ps1` | Re-run it; finished downloads are kept. The pinned versions are at the top of the script. |
| `package.ps1 -Installer` says the WiX Toolset was not found | Run `.\scripts\bootstrap.ps1` again; it unpacks WiX 3.14 into `.tools\wix`. The program folder `dist\Byboby-lab` does not need it. |
| CMake complains that the build folder belongs to a different source directory | The project was moved and the native build was started by hand. Delete `native-audio\build`, or run `.\scripts\build.ps1`, which does that by itself. |
| Maven cannot download dependencies | Check the internet connection / proxy. After the first successful build Maven works offline (`mvn -o`). |

## Starting

| Symptom | What to do |
|---|---|
| Windows shows "Windows protected your PC" when starting `Byboby-lab-Setup-1.0.0.exe` | The setup program is not code-signed. Choose **More info**, then **Run anyway**. |
| `Byboby-lab.exe` does nothing after being copied to another PC | Only the `.exe` was copied. It needs the `app` and `runtime` folders beside it - copy the whole `dist\Byboby-lab` folder, or use the setup program. |
| Red banner: "The audio engine is not available ... bybobylab_audio.dll could not be loaded" | The native library is missing next to the application. Run `.\scripts\build.ps1` (it copies the DLL into `dist\app`). If you start from an IDE, add `-Dbybobylab.native.dir=<project>\native-audio\build`. |
| The window opens off-screen or too large | Delete the setting by starting once with a fresh data folder: `.\scripts\run.ps1 -Dbybobylab.home=C:\Temp\bybobylab-test`, or remove `ui.windowBounds` from the settings table. |
| You want a clean slate | Close Byboby-lab and rename `%APPDATA%\Byboby-lab`. Projects (Documents\Byboby-lab Projects) are not touched. |

Logs are in `%APPDATA%\Byboby-lab\logs` (SETTINGS > About > Open log folder).

## Audio device

| Symptom | What to do |
|---|---|
| The Swissonic Audio 2 is not in any list | Check the USB cable and port, press **Rescan devices**. Confirm that Windows sees it (Settings > System > Sound). Install the manufacturer's driver for the ASIO list. |
| It is listed under ASIO as "not available" | The driver is installed but could not start the device: the interface is unplugged, or another program holds it. Close other audio software and rescan. |
| "Could not open the WASAPI device in exclusive mode" | Another application is using the device, or exclusive access is disabled: Windows Sound settings > the device > Properties > Advanced > "Allow applications to take exclusive control". Also try a different sample rate or buffer size, or use WASAPI Shared. |
| "access denied" opening an input | Windows Settings > Privacy & security > Microphone: allow access for desktop apps. |
| Red banner "... is not available. No other device has been substituted." | This is intentional: Byboby-lab never moves your guitar path to another device on its own. Reconnect the interface (it is picked up automatically), press **Retry**, choose another device in **Audio Settings**, or press **Use default output for music**. |
| Music plays but there is no guitar | The stream was opened without an input (top bar shows OUTPUT ONLY). Select the interface as *input* device and Apply. Then check the input channel, **Monitoring**, and the input meter in SETTINGS > Audio > Input test. |
| The input meter shows nothing | Wrong input channel, cable, or the instrument switch on the interface. The calibration steps on the Audio page walk through it. |
| The guitar is heard twice / with a slap | The interface's direct-monitor control is mixing in the dry signal. Turn it fully to the computer / playback side. |
| Other programs (browser, Songsterr, YouTube) are silent while Byboby-lab runs | The output is open in WASAPI exclusive mode (top bar: WASAPI EXCLUSIVE). In SETTINGS > Audio choose **WASAPI Exclusive input, shared output** (or WASAPI Shared) and Apply. ASIO drivers may also hold the device; their own control panel may offer a "share with Windows" option. |
| Byboby-lab closes right after starting, or never appears | Usually a plugin on the board crashing while it loads. Windows' Event Viewer (Windows Logs > Application, "Application Error") names the faulting module, e.g. `AmpliTube 5.vst3`. Since 2026-12-05 Byboby-lab switches such a plugin off at the next start by itself (crash marker `%APPDATA%\Byboby-lab\plugin-guard.json`, blocked list in setting `guitar.plugins.blocked`). To see which step a plugin dies in, run `native-audio\build\bybobylab_tests.exe plugin` with `BYBOBYLAB_TEST_PLUGIN=<.vst3 file>`, `BYBOBYLAB_PLUGIN_TRACE=1` (each loading step on stderr), `BYBOBYLAB_TEST_PLUGIN_NOSCAN=1` and `BYBOBYLAB_TEST_PLUGIN_CRASHINFO=1` (faulting address and call stack). |
| Other programs stay silent even with Byboby-lab closed or in shared mode | A sound enhancer sits between Windows and the speakers (Windows' default output is e.g. "FxSound Speakers") and lost its real output while Byboby-lab held it exclusively; it does not reconnect by itself. Restart it (FxSound: tray icon > Exit, then start FxSound again), or choose its output device again in its window. Seen on 2026-12-05 with FxSound sending to "Realtek HD Audio 2nd output". |
| Crackles, drop-outs, XRUN count rising | Choose a larger buffer (Balanced, then Stable). Use the High performance power plan, plug the laptop in, close browsers and other heavy software, try another USB port (directly on the computer). |
| Playing feels delayed | Choose a smaller buffer or the ASIO driver. Read the latency figures in SETTINGS > Audio; measure the real round trip with the loopback test. |
| Sample rate cannot be changed in WASAPI Shared | Shared mode follows Windows: Sound settings > device > Properties > Advanced > Default Format. Or use Exclusive / ASIO. |
| The ASIO driver's buffer size differs from what was requested | Some drivers only change their buffer in their own control panel (**ASIO Control Panel**). Byboby-lab reports the size actually in use. |

## Music player

| Symptom | What to do |
|---|---|
| A file cannot be played | Byboby-lab decodes MP3, WAV, FLAC, AIFF and OGG Vorbis itself and uses Windows Media Foundation for AAC / M4A / WMA. DRM-protected files and exotic codecs are not supported. The error message names the file. |
| Tags are not written back to a file | The file is read-only, in use, or the format does not support the tag. The library entry is still updated. |
| Nothing is heard although the position moves | Check the master volume (bottom right), the Windows volume mixer, and the output channels in SETTINGS > Audio. |

## Recording

| Symptom | What to do |
|---|---|
| "No input device is open" when pressing record | Open a device with an input in SETTINGS > Audio. |
| A take is early or late against the other tracks | Run the loopback latency measurement (SETTINGS > Audio); fine-tune with SETTINGS > Recording > Extra offset. |
| MP3 export fails | It uses the MP3 encoder that ships with Windows (Media Foundation). On "N" editions of Windows install the Media Feature Pack. WAV export always works. |
| A project reports missing audio files | Files referenced outside the project folder were moved or deleted. Clips inside the project's `audio\` folder travel with the project. |
| Byboby-lab closed unexpectedly while working | Reopen the project: if an autosave newer than the last save exists you are asked whether to recover it. Earlier states are in the project's `backups\` folder. |
