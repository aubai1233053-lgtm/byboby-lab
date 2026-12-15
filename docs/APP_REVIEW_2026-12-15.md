# Byboby-lab desktop review · 15 December 2026

**Fix take preservation, project switching and autosave ordering before relying on this build for an irreplaceable session.** The existing tests passed. Twelve additional checks exposed failures in combinations of actions, error handling and recovery. This is a review of the local working tree, including the uncommitted plugin and shared-output work. The findings are open.

## What to do with this build

* Save the open project and wait for confirmation before sending a practice take to a new project or quitting. Keep project folders backed up separately.
* Finish a practice take before changing audio devices, stopping the engine or exiting. If a device disconnects mid-take, copy any existing processed and DI WAVs to a separate folder before pressing Stop in PRACTICE.
* In PRACTICE, turn off **Mute while tuning** to hear the live guitar while playing along. The tuner stays active even when scrolled out of view.
* Use a dedicated projects folder. Check the folder path in the deletion dialog. Avoid combining Loop and Punch for now.

## Reproduced findings

### 1. A failed stop can erase a practice performance · High

I put two valid three-second WAVs at the take destinations and simulated the engine returning “No recording is in progress”. Both files disappeared. The UI tells the player the take was too short. Device closure is a plausible trigger because it finalizes the native recorder before the next stop request. The test simulated that result without unplugging hardware.

Keep both files on every error and surface the paths and original message. Apply the short-take rule only after a successful stop. Finalize active takes before device changes and on application exit. Track which workspace owns the recorder.

`practice/PracticeService.java:194–205`, `ui/practice/PracticeWorkspace.java:154–160,713–722`, `engine/Engine.cpp:283–293,560–563`

### 2. Sending a take to a new project drops unsaved edits · High

Starting from a saved one-track project, I added a second track and sent a practice take to a new project before the next autosave. The new project became current. The old one still had one track on disk and no recovery file. Normal project switching already offers Save, Don't save and Cancel.

Route this handoff through the same check. Create the new project separately, then switch only once the current project can safely be left. Test Cancel and failed saves too.

`practice/IntegratedPracticeHost.java:120–142`, `ui/practice/PracticeWorkspace.java:798–806`, `ui/recording/StudioUi.java:227–248`

### 3. A queued autosave can overwrite the final recovery copy · High

I held the I/O workers busy, queued an autosave with two tracks, added a third and closed the studio. The recovery file contained three tracks. Releasing the queued work changed it back to two. Atomic file replacement prevents partial JSON but does not order competing writes.

Serialize save, autosave, discard and close for each project. Reject older revisions after a newer one is durable. Mark autosave complete only after the write succeeds and drain pending writes before shutdown.

`recording/Studio.java:468–516,531–550`, `projects/ProjectStore.java:128–137`, `core/AppExecutors.java:25–31`

### 4. The recorder reports success when the disk accepts no audio · High

In a disposable native build I forced the PCM payload write to return zero, leaving header writes intact. A one-second stereo take returned success and 48,000 frames. The WAV was **44 bytes**, just the header. The recorder ignores the write result and the WAV writer credits all requested frames. Re-amping also ignores the write result.

Check payload writes, seeks, header updates, flush and close on the writer thread. Count complete frames actually stored, report each output separately and preserve partial files for recovery. Also replace 32-bit Windows file positions with 64-bit positions and split or use RF64 before reaching RIFF limits. Long-file behavior was reviewed in code only.

`engine/Recorder.cpp:45–60,100–108`, `io/AudioFile.cpp:433–465,497–512`, `engine/Offline.cpp` in `reamp`

### 5. An unrelated folder can appear as a removable project · High impact

A test folder containing only a generic project.json with a name and an unrelated field appeared as an available project. Discovery accepts that file as a legacy project. The deletion path checks for the filename and recursively removes the whole folder after user confirmation. I verified recognition only. I did not perform a deletion.

Add an application identifier to new projects. Validate a recognizable legacy structure before offering project operations. For ambiguous folders, allow removal from the list only. Prefer a recoverable delete and warn about unrelated files.

`projects/ProjectFormat.java:54–83`, `projects/ProjectStore.java:45,152`, `projects/ProjectService.java:361–368,439–452`, `ui/recording/ProjectsWorkspace.java:238–255`

### 6. A second take can inherit the previous duration · Medium

After recording 48,000 frames with DI, I disabled DI and recorded 12,000 frames. The second WAV correctly held 0.25 seconds, while the engine returned 1.00 second. It takes the maximum frame count across both writers, including the inactive writer from the first take. Use only the current take's outputs and flag differing lengths when both are active.

`engine/Recorder.cpp:20–58`, `io/AudioFile.cpp:416–430,508–513`

### 7. Loop and Punch place later takes too early · Medium

For an 8–12 second loop and a 9–10 second punch, two complete passes started at 9 and 8 seconds. The newest pass was muted because it was judged against the entire four-second loop. Use the intersection of the punch and loop for both placement and the completeness threshold. Test partial first and last passes.

`recording/RecordingService.java:185–225`, `engine/Engine.cpp:818–823,892–901`

### 8. Stop engine can immediately reopen the device · Medium

With auto-reconnect enabled and a simulated available WASAPI output, Stop triggered close, enumeration and open in that order. Track an explicit user stop separately from device loss. Clear it on Apply or Retry and invalidate any queued reconnect.

`audio/AudioDeviceService.java:158–164,327–375`, `ui/settings/AudioSetupPane.java:130–131`

### 9. Gapless playback can return to a previous song · Medium

I played a one-second file into a three-second file without a gap. At 0.5 seconds into track two, I switched the player from 48 to 44.1 kHz. Its duration reverted to one second at the same position. The decoder switches sources but the saved path still identifies the first file. Carry track identity through the audible handover and reopen that track when the rate changes.

`engine/MusicPlayer.cpp:29–59,284–289,304–308`

### 10. A/B comparison can use the wrong plugin sound · Medium

I copied a default plugin from A to B, edited B and waited for the edit to be polled. Returning to A displayed the default state while the fake host still held B's settings. Capture the initial plugin state or reload the defaults when returning to an empty state. Preserve this case when saving and reopening a preset.

`guitar/PluginInstances.java:98–109`, `guitar/RigService.java:395–418,604–606`

### 11. MP3 export can overwrite and remove a pre-existing WAV · Narrow trigger

An MP3-only export of mix.mp3 removed an existing file named .mix.render.wav in the same directory. The test used a simulated encoder and real temporary files. Allocate a unique temporary file with `Files.createTempFile` and clean up only that file. Never assume the fixed sibling name is available.

`export/ExportService.java:107–110,130–135`

### 12. The looper can begin recording after leaving PRACTICE · Timing dependent

With audio control busy, I pressed Record for the first time and left PRACTICE before allocation completed. After releasing the worker, the simulated looper entered Recording while the workspace was inactive. Invalidate pending starts on exit and Stop. Check that the request still belongs to the active visit before dispatching it.

`practice/LooperService.java:46–90`

## Additional review findings

* **Monitoring feedback.** PRACTICE always mounts its tuner. The default mute stays active when the tuner scrolls away because the display clock checks scene visibility, without checking the scroll viewport. MONITORING can still appear enabled. Show “Muted by tuner” beside the guitar meter and offer an explicit tuning mode. See `ui/practice/PracticeWorkspace.java:171–179,330–358`, `ui/tuner/TunerPanel.java:167–175,236–242` and `tuner/TunerService.java:76,106`.
* **Plugin responsiveness.** The SDK's parameter queue can allocate after 64 distinct parameters in a block. Preallocate to the supported bound outside the callback. The Java pedal view also reads a synchronized status while plugin startup holds the same lock. Publish an immutable status snapshot so a slow plugin cannot stall the interface. No audible dropout or UI stall was measured. See `plugins/PluginHost.cpp:762–769,851–857` and `guitar/PluginInstances.java:68,152`.
* **Shutdown.** The worker pools have bounded waits. JNI returns a reference after releasing its lock, and shutdown resets the engine. Ensure long-running renders and device jobs have actually finished before releasing native state. This is a code-review risk, with no crash reproduced. See `core/AppExecutors.java:close`, `app/AppContext.java:close` and `jni/bybobylab_jni.cpp:20–26,282–290`.
* **Source transfer.** The export script walks hidden files and excludes build folders only. Its file selection includes .git and .vscode on this checkout. Use an explicit source list that includes the untracked plugin files and excludes local metadata. No archive was created or sent. See `scripts/export-source.ps1:19,26–29`.
* **Release notes.** README still lists 52 native and 199 Java tests and says the Swissonic was never connected. The handover records an input-only listening test with silent output. Update the status table and distinguish the local build from what a clone of the last commit contains.
* **Large screens.** The wide guitar view leaves substantial empty space above and below small controls. A pedalboard zoom setting would make the knob labels easier to read. The previously reported white wedge did not appear in the captured demo view. A maximized live window remains unverified.

## Evidence and limits

The review used an isolated copy of the local tree at commit `bbb0563` plus local changes. The clean build used the project toolchain and cached dependencies with Java 21, JavaFX 21.0.13, ASIO and VST3 enabled. Java paths above are under `src/main/java/com/bybobylab` and C++ paths under `native-audio/src`.

| Check | Result |
|---|---|
| Existing native runner | 68 entries, 1,513 checks, zero failures. Three hardware cases and one real-plugin case skipped their bodies. |
| Existing Maven tests | 244 run, zero failures, errors or skips. One access-denied line appeared at Maven startup. Compilation, test reports and packaging completed. |
| Packaged app | Both demo runs exited 0 with the DLL loaded. All 38 screen states rendered at a 1440 × 900 window. A second 2560 × 1440 run rendered 16 states with the guitar module and settings. |
| Build comparison | All 417 non-metadata JAR entries matched. The packaged DLL differed from the clean build only in the two build timestamp fields. |
| Extra checks | Nine Java and two native regression checks failed again on a repeat run. A separate simulated write failure exposed issue 4. |

The [test-only patch](review-2026-12-15/regressions.patch) contains the eleven ordinary checks. It was validated with `git apply --check` and is unapplied. The separate [disk failure probe](review-2026-12-15/disk-probe.txt) requires the simulated failed PCM write described in finding 4. That simulation was confined to the disposable copy. Its source was restored before the repeat run. Local logs and screenshots are under `.build/audit15/`.

No real audio stream, guitar, plugin editor, installed setup program or external web search was exercised. Generated signals and screenshots cannot establish sound quality, latency, live reconnect behavior or interactive performance. After the data-preservation fixes, test a disposable session on the Swissonic with monitoring, record and replay, loop and punch, plugin switching, and device reconnect.
