# Byboby-lab user guide

This guide follows the order in which you will meet things: installing, connecting the Swissonic
Audio 2, getting a guitar sound, recording, practising with backing tracks, the tuner, drums and looper,
and managing projects.

> **Before you rely on it:** Byboby-lab was developed without the Swissonic Audio 2 attached. The steps for the
> interface describe what the program does with the devices Windows reports; the first time you connect
> yours is the first time that path runs on real hardware. Likewise nobody has heard the effects and
> presets yet - treat the factory presets as starting points. See the status table in the README.

## 1. Installing and starting

If you were given the finished program, there is nothing to build: run `Byboby-lab-Setup-1.0.0.exe` (Windows
may warn that it is from an unknown publisher - **More info**, **Run anyway**), or copy the whole `Byboby-lab`
folder and start `Byboby-lab.exe` in it. Continue with section 2.

To build it from the project folder:

1. Open PowerShell in the Byboby-lab folder.
2. `powershell -ExecutionPolicy Bypass -File .\scripts\bootstrap.ps1` - once. Downloads the build tools into
   `.tools\`; nothing is installed on the system.
3. `powershell -ExecutionPolicy Bypass -File .\scripts\build.ps1` - builds the audio engine and the
   application and runs the tests.
4. Start it with `.\scripts\run.ps1`, or create the standalone program with `.\scripts\package.ps1` and
   start `dist\Byboby-lab\Byboby-lab.exe` (this one needs neither the build tools nor an installed Java).

The window has a top bar (device, sample rate, buffer, engine state, CPU load), the navigation on the
left, the active workspace in the middle, an inspector on the right (Ctrl+I hides it) and the transport
bar with master volume and output meter at the bottom.

The coloured light behind the glass changes with the workspace - blue for MUSIC, amber for GUITAR, red
for RECORDING, green for PRACTICE - so a glance tells you where you are. If you prefer plain white light,
choose **Graphite Glass** in SETTINGS > General > Theme.

## 2. Selecting the Swissonic Audio 2

Open **SETTINGS > Audio** (the device box in the top bar also leads there).

1. Connect the interface and press **Rescan devices**.
2. The first line of the panel tells you whether a device reporting the name "Swissonic" was found.
   **Select it** picks its entries for you. If the name is different on your system, choose the interface
   from the lists yourself - the names are exactly what the driver reports.
3. **Driver type**
   * **ASIO** - needs the Swissonic driver from the manufacturer; one entry is input and output together.
     **ASIO Control Panel** opens the driver's own settings.
   * **WASAPI Exclusive input, shared output** - works with the standard Windows driver; the guitar input is
     Byboby-lab's alone (low latency), the output goes through the Windows mixer, so a browser (Songsterr,
     YouTube) or any other program can still be heard while you play. The usual choice without ASIO.
   * **WASAPI Exclusive** - as above, but Byboby-lab also takes the output for itself: a few milliseconds less
     delay, and **every other program is silent on that output** while Byboby-lab runs.
   * **WASAPI Shared** - other programs keep playing; higher latency; runs at the Windows sample rate.
   * **DirectSound** - only if nothing else works.
4. Press **Apply**. The line below the buttons says "Running." or shows the reason it could not be opened.
   Nothing else is opened in its place.

If the interface is unplugged later, Byboby-lab shows a red bar and waits for it. **Retry** tries again,
**Use default output for music** is your explicit permission to play music through the PC's own output
meanwhile; the interface is taken back automatically when it returns.

## 3. Configuring input and output

On the same page:

* **Guitar input channel** - the socket the guitar is plugged into (usually input 1). Use the INST / Hi-Z
  input or switch on the interface.
* **Output channels** - the output pair your speakers or headphones are on (usually 1 / 2).
* **Sample rate** - 48 000 Hz is a good default. In WASAPI Shared it follows Windows.
* **Input gain** - digital gain after the interface; leave it at 0 dB and set the level with the gain knob
  on the interface.
* **Output gain** - the master volume (same control as in the transport bar).
* **Guitar monitor** - how loud the processed guitar is in the output. It does not change recordings.
* **Monitoring** - whether you hear the processed guitar at all.

## 4. Connecting and testing the guitar

**Input test and calibration** at the bottom of the Audio page:

1. Plug in, select the input channel, Apply.
2. Play as hard as you ever will and watch *Interface input level*. Turn the **gain knob on the
   interface** until the loudest playing peaks between -18 and -6 dBFS. The text under the meter tells you
   what it sees: no signal, weak, good, hot, or clipping.
3. If the red **CLIP** marker lights, turn the interface gain down - clipping at the converter cannot be
   repaired afterwards.
4. Switch **Monitoring** on and open GUITAR. If you hear the dry guitar on top of the processed sound,
   turn the interface's direct-monitor control to the computer / playback side.

## 5. Choosing a buffer size

The buffer decides the delay between picking a string and hearing it, and how hard the computer has to
work to keep up.

* **Low Latency** - for playing. Try this first.
* **Balanced** - everyday use.
* **Stable** - when you hear crackles, or the top bar counts XRUNs, or you mix a big project.

The list also offers every size the driver reports. *Engine status and latency* shows the buffer in
samples and milliseconds and the latency the driver reports. For a real measurement, connect an output of
the interface to the selected input with a cable and press **Measure round-trip latency**; the result is
stored and used to line up recordings. What is achievable depends on the driver, Windows, the sample rate
and the computer.

## 6. Using guitar effects

Open **GUITAR**. The signal runs left to right:

`INPUT -> pedals before the amplifier -> AMP -> CAB -> pedals after the cabinet -> output`

* **Add pedal** opens the browser: gate, compressor, sustainer, wah, overdrive, distortion, fuzz,
  parametric EQ, octaver, pitch shifter, chorus, flanger, phaser, tremolo, delay, reverb, limiter. Delay
  and reverb are placed after the cabinet by default, everything else before the amplifier.
* **Drag** a pedal to reorder it, also across the amplifier; the arrow buttons on a pedal do the same.
* The **footswitch** turns a pedal on and off (F8 for the selected pedal). The lamp shows the state and
  flickers with the signal arriving at the pedal.
* **Knobs:** drag up / down, Shift for fine steps, mouse wheel, double-click for the default value.
* The **wah** has a rocker you can drag or wheel; its Sensitivity makes it follow your picking instead.
* Right-click a pedal for duplicate, reset and remove.
* **Ctrl+Z / Ctrl+Y** undo and redo rig edits.
* The **input strip** above the board shows the interface, input level, clip marker, monitor switch and
  engine state, so you can see at a glance whether the guitar is arriving.

The inspector on the right explains the selected pedal and each of its controls.

### Your own plugins (VST3)

VST3 effects installed on the PC - amp simulators such as TH-U, AmpliTube, BIAS FX, Guitar Rig or TONE3000,
and ordinary effect plugins - can sit on the board like any pedal.

* **Add pedal** shows them at the top under **Plugins**. The first time, Byboby-lab looks in
  `Program Files\Common Files\VST3` by itself; **Scan again** looks again after you install something.
* Click a plugin to add it. Its own window opens: all its controls, presets, amps and cabinets are there.
  **OPEN** on the pedal (or a double-click on it, or the inspector) brings the window back.
* **Amp simulators replace the built-in amp and cabinet** (on by default): adding one switches
  Byboby-lab's amplifier and cabinet off, so the guitar is not amplified twice. Click AMP or CAB on the board
  to switch them on again - for example to use a plugin only as an effect.
* What you set in the plugin's window is kept with the rig: it is saved in presets, in A / B and when
  Byboby-lab closes, and a preset brings it back. It is not part of Ctrl+Z - undo leaves the plugin as it is.
* Plugins run only in the live guitar rig (GUITAR and PRACTICE). Track effects in RECORDING and
  re-amping pass a plugin pedal through unchanged.
* A plugin needs its own licence and activation, exactly as in any other program. If the plugin's window
  says DEMO or asks for activation, use its own licence button there.
* **A plugin that crashes.** Plugins run inside Byboby-lab, so a plugin that crashes takes Byboby-lab down with
  it. Byboby-lab notices this at the next start: that plugin is switched off (its pedal says NOT RUNNING and
  passes the guitar through), a message names it, and Byboby-lab starts normally. Select the pedal and press
  **Try it again** in the inspector once the plugin is repaired or updated; if it crashes again, it is switched
  off again.

## 7. Creating amplifier tones

* **Amplifier panel** (bottom left): pick a voice by category - Clean, Vintage, Blues, Classic Rock,
  Modern Rock, High Gain, Metal, Bass - then shape it with Gain, Bass, Mid, Treble, Presence, Master,
  Depth and the Bright switch. POWER bypasses the amplifier.
  *Gain* drives the cascaded stages, *Master* sets level and how hard the power stage works, *Presence*
  and *Depth* shape the top and bottom of the power stage.
* **Cabinet panel** (bottom right): choose a cabinet and a microphone type, move the microphone between
  cone centre (bright) and edge (dark) with *Position*, away from the speaker with *Distance*, and set the
  *Level*. **Load impulse response...** uses your own IR file instead (WAV, AIFF or FLAC; any sample rate;
  mono or stereo, mixed to mono; the first half second is used). The file is copied into Byboby-lab's data
  folder so presets keep working. The list button beside it shows every IR in that folder
  (`%APPDATA%\Byboby-lab\impulse-responses`); a library copied there in subfolders (cabinet \ microphone \
  file) appears as matching submenus.
* For high-gain sounds put a **Noise Gate** first. For an acoustic-style sound switch the amplifier off
  and choose the *Acoustic Body* cabinet (the "Acoustic Simulation" preset does this).
* **Presets:** the bar at the top shows the current preset; the arrows (or F5 / F6) step through them.
  **Save** updates your own preset, **Save as...** creates one. Built-in presets cannot be overwritten.
  **A / B** (F7) keeps two rigs side by side for comparison; **A->B** copies one to the other.
* **PRESETS** in the navigation is the browser: categories, search, favourites, what each preset contains,
  rename / duplicate / delete for your own, **Import...** and **Export...** as `.bybobylabpreset` files.
* **Song tones:** 24 of the 41 built-in presets aim at the guitar sound of a particular recording. They
  are filed under the artist in the category list:

  | Category | Presets |
  |---|---|
  | Metallica | Master of Puppets - Rhythm, Creeping Death - Rhythm, Seek & Destroy - Rhythm, One - Heavy Rhythm, One - Clean Intro, Enter Sandman - Rhythm, Enter Sandman - Wah Lead, Sad But True - Rhythm, Nothing Else Matters - Clean, Fade to Black - Lead |
  | Megadeth | Holy Wars - Rhythm, Symphony of Destruction - Rhythm, Tornado of Souls - Lead |
  | Slipknot | Duality - Rhythm, Psychosocial - Rhythm, Before I Forget - Rhythm |
  | Radiohead | Creep - Verse Clean, Creep - Chorus Crunch, Paranoid Android - Heavy Riff, Street Spirit - Arpeggio |
  | Deftones | My Own Summer - Rhythm, Change (In the House of Flies) - Rhythm, Be Quiet and Drive - Rhythm, Digital Bath - Clean |

  Read the description of a preset before playing: it names the **tuning** (several Slipknot and Deftones
  songs need the guitar tuned down; Byboby-lab does not retune it for you, but the tuner offers that tuning -
  see section 10) and the pickup where that matters.
  These tones were set from knowledge of the equipment used on the records and level-matched by
  measurement. Nobody has compared them with the records by ear yet - use them as starting points, and
  save your corrected version with **Save as...**. In "Enter Sandman - Wah Lead" the wah follows how hard
  you pick; to sweep it yourself set its *Sensitivity* to 0 and move *Position*.

## 8. Recording guitar

1. Open **RECORDING** and press **New project** (or pick one in PROJECTS).
2. **+ Track** adds a track. Press **R** on its header to arm it. What is recorded is whatever is plugged
   into the input channel chosen in SETTINGS > Audio - guitar, a microphone, vocals. **ST** records inputs
   1 + 2 as one stereo file without the guitar rig (keyboards, stereo microphones).
3. Set **Tempo**, **Count-in** bars and, if you want it, the metronome (triangle button). **MON** is input
   monitoring; **DI** keeps the dry signal of every take as a second file.
4. Press the red **record** button in the transport bar (or the R key). After the count-in the transport
   starts and the take is recorded onto the armed track. Press record or stop to finish.
5. The take appears as a clip with its waveform, shifted by the round-trip latency so it lines up with what
   you played to.

More:

* **Loop recording:** drag in the upper ruler to set a loop region and switch the loop on. Every pass
  becomes its own take; the newest is active, the others are kept. Choose the active take in the inspector.
* **Punch in / out:** drag in an empty part of a lane to select a time range, switch **PUNCH** on, record -
  only the selected range is captured.
* **Editing:** drag clips to move them (also to other tracks), drag an edge to trim, **S** splits at the
  playhead, Delete removes, Ctrl+D duplicates, Ctrl+Z / Ctrl+Y undo and redo. Snap follows the grid; hold
  Alt to ignore it. Ctrl+wheel zooms, Shift+wheel scrolls.
* **Mixer:** fader, pan, mute and solo per track, level meters, a master strip with the limiter's gain
  reduction. **FX** gives a track its own pedals, amplifier and cabinet.
* **Re-amping:** a clip recorded with DI can be sent through another tone afterwards - select the clip,
  open **Re-amp** in the inspector, choose a preset or edit a rig; the result is added as a new take that
  you can compare with the original.
* **Export:** **Export** (Ctrl+E) mixes the project, the loop region or the selection down to WAV
  (16 / 24 / 32-bit) and / or MP3 into the project's `exports` folder.

One source is recorded at a time; build up several tracks take by take.

## 9. Playing backing tracks while recording

Open **PRACTICE**.

1. **Pick a backing track:** search your music library and double-click a result, or **Open file...**
   (the file is added to the library).
2. **Play** starts it. The backing track goes through the music path and the guitar through the rig; they
   only meet at the output, so the backing track is never affected by the guitar effects.
3. **Mix:** the BACKING and GUITAR faders are independent, each with its own meter. The master volume is in
   the transport bar.
4. **Loop a section:** *Set A* and *Set B* at the current position, or drag across the waveform with the
   right mouse button (or Shift + drag). LOOP switches it on and off.
5. **Slow down:** the speed slider goes from 50 to 125 %. With **KEEP PITCH** on the pitch stays where it
   is; off, it behaves like a tape machine.
6. **Guitar tone:** choose a preset in the Guitar panel or **Edit tone** to jump to the pedalboard.
7. **Record:** **RECORD TAKE** captures the processed guitar (and the dry DI, if enabled in SETTINGS >
   Recording) into `Documents\Byboby-lab Practice`. If the backing track is not running it is started. The
   backing track itself is never recorded into the take.
8. **Practice recording history** lists your takes. *Play take* replays the guitar together with the
   backing track from the position it was recorded at (takes made at 100 % speed). *Send to new project*
   creates a recording project with the backing track and the take on separate, aligned tracks.

To record against a backing track inside a project instead, import the song onto a track in RECORDING
(**Import** or drop the file on the timeline) and record on another track.

## 10. Practice tools: tuner, drums and looper

PRACTICE also has three tools for playing on your own: a **Tuner** panel, a **Rhythm** panel (metronome
and drum beats) and a **Looper** panel. The tuner is on GUITAR too.

> **Not tried yet:** these three tools are new and have only been checked by automated tests. The tuner
> was fed computer-generated plucked notes; nobody has tuned a real guitar with it. Nobody has listened to
> the drums or recorded a loop by hand, and the delay between playing and hearing the loop or the drums
> has not been measured. The Swissonic Audio 2 has never been connected, so all three run on your
> interface for the first time when you try them. Please report what you hear.

### Tuner

Open it with the **TUNER** switch in the input strip on GUITAR (it lies over the pedalboard; Esc or the
switch closes it again), or use the **Tuner** panel on PRACTICE. Both show the same tuner with the same
settings. It listens to the guitar input chosen in SETTINGS > Audio, so the interface must be running.

* **Tuning:** E standard, E-flat standard (half step down), D standard (whole step down), Drop D, Drop C#,
  Drop C, Drop B, Drop A, or **Chromatic** (no strings - it simply shows the nearest note). The notes of
  the strings are written next to the choice, lowest string first.
* **The display:** the big letter is the note you are playing, with its octave and its frequency. The
  needle shows how far off it is, from -50 cents (flat, left) to +50 (sharp, right); it turns green within
  3 cents, yellow within 15. Play one string at a time and let it ring.
* **The string row:** the six strings of the tuning, numbered 6 (lowest) to 1. The string nearest to what
  you play lights up, and turns green when that string is on its note and in tune. The line under it says
  in words what to do ("String 6 (D2): 12 cents flat - tune up."). If you are far from the target - an E
  on the low string of Drop D, for example - it names the nearest string and how far away it is.
* **MUTE WHILE TUNING** (on by default): while a tuner is on screen, your live guitar is silent in the
  speakers or headphones, so nobody hears you tune. It silences only the live guitar: a recording that is
  running and the looper still receive it, and music and backing tracks keep playing.
* **A4 (Hz):** the reference pitch, 430 to 450 Hz. Leave it at 440 unless you tune to a recording or a
  piano that is not at 440.
* **Presets that name a tuning:** when the preset you have loaded says in its description which tuning it
  needs (for example "Tune to drop C# ..."), the tuner shows a line such as "“My Own Summer - Rhythm” is
  meant for Drop C#." with a **Use it** button that switches the tuner to that tuning. It does not retune
  the guitar for you - you still turn the pegs.

### Rhythm: metronome and drums

* **TEMPO** is one tempo for both the metronome and the drums.
* **METRONOME** clicks on every beat; **CLICK** sets its level. While the drums play, the click follows
  their beats.
* **DRUMS** starts and stops a drum beat; the level knob next to it sets its volume. The drums always
  start from the top of a bar. Ten patterns:

  | Pattern | What it is |
  |---|---|
  | Rock beat | Eighth-note hi-hat, snare on 2 and 4 - the everyday rock groove. |
  | Four on the floor | Kick on every beat, open hi-hat on the off-beats - punk and dance rock. |
  | Sixteenth groove | Sixteenth-note hi-hat with ghost notes - funk, alt-rock and nu-metal verses. |
  | Half-time | Snare on beat 3 only - heavy, slow-feeling grooves and breakdowns. |
  | Shuffle | Triplet swing feel - blues and boogie. |
  | 6/8 ballad | Six eighth notes per bar. Here the tempo counts eighth notes, not quarter notes. |
  | Thrash skank | Kick on the beat, snare on every off-beat - fast thrash metal. |
  | Gallop | An eighth and two sixteenths on the kick, ride on the beat - galloping metal riffs. |
  | Double kick | Sixteenth notes on two bass drums, snare on 2 and 4. |
  | Blast beat | Kick and snare alternating on sixteenths - extreme metal. |

* **FILLS** adds a drum fill at the end of every fourth bar and a crash cymbal on the bar after it.
* Changing the pattern while the drums play waits for the next bar, so the groove never stumbles.
* The lamps show the beat in the bar.
* The drums are a built-in, computer-generated kit - no recorded drum samples. They are **heard, not
  recorded**: neither a practice take nor a recording project contains them.
* The drums stop when you leave PRACTICE, and are stopped when you come back or start Byboby-lab.

### Looper

The looper records a few bars of your playing and repeats them, so you can play over them - like a looper
pedal. It records your guitar **after the effects** (what you hear from the rig, before the guitar volume
fader), up to **60 seconds**.

* **The main button** does what its label says, one step at a time:
  **● RECORD** - play your part - **▶ PLAY** closes the loop and plays it - **+ OVERDUB** records another
  layer on top while it plays - **▶ PLAY** ends the overdub and keeps playing - **+ OVERDUB** again, and
  so on.
* **Stop** stops playback (or finishes a recording); the loop is kept. Press the main button (**▶ PLAY**)
  to play it again from the start.
* **Clear** throws the loop away.
* **Undo** takes back the last overdub; pressed again (**Redo**) it puts it back. Only the last overdub
  can be taken back.
* **LEVEL** sets how loud the loop plays.
* **SYNC TO DRUMS** (on by default) matters while the drums run: recording and playback start on the next
  bar line ("WAITING FOR THE BAR"), and the loop is always a whole number of bars. If you close the loop a
  little late, it still closes at the bar line and the extra bit you played is laid over the start of the
  loop instead of being lost. Without drums, or with SYNC off, everything happens the moment you press.
* The first time you use the looper Byboby-lab sets aside its memory (about 46 MB at 48 kHz). If that fails,
  the panel says so.
* The loop is **not part of takes**: RECORD TAKE and RECORDING never contain it.
* Leaving PRACTICE stops playback but keeps the loop for when you come back.
* Changing the tempo later does not stretch a loop that is already recorded; record it again at the new
  tempo.

## 11. Saving and reopening recording projects

* A project is a folder in `Documents\Byboby-lab Projects\<name>\` containing `project.json`, `audio\` (your
  takes), `exports\`, `presets\` and `backups\`. The folder can be moved or copied as a whole.
* **Ctrl+S** saves. A dot next to the project name means unsaved changes; they are autosaved every minute
  and before every take.
* Every save keeps the previous `project.json` in `backups\`. If Byboby-lab was closed unexpectedly, opening the
  project offers to recover the newer autosave.
* **PROJECTS** lists your projects, most recent first: create, open, duplicate, rename, delete, open the
  folder, or add an existing project folder. With "Reopen the last project" enabled in SETTINGS > General,
  the last project is opened again at start-up.

## 12. Music player in brief

* **Import** files or folders (or drop them on the window). MP3, WAV, FLAC, AIFF, AAC / M4A and OGG are
  supported; your files stay where they are.
* Browse by All Songs, Albums, Artists, Genres, Favorites, Recently Played, Recently Added; search at the
  top; click a column to sort. Double-click plays. Right-click for play next, add to queue, add to
  playlist, edit tags, favourite.
* **Looking a song up on the web.** The search field first filters your own library. Press **Enter** and
  the text is searched on Google in your web browser. When nothing in your library matches what you typed
  (three characters or more), a blue bar says so and Byboby-lab opens the search by itself about two seconds
  after you stop typing - once per text. Every search is kept under **Web Searches** in the sidebar, the
  most recent first: double-click an entry (or **Open again**) to open it again, the cross forgets it,
  **Clear history** forgets all. On that page you also choose **Google** or **YouTube**, and the
  **AUTO SEARCH** switch turns the automatic search off, so that only Enter searches.
  Byboby-lab does not play or download anything from the web: it opens a page in your browser. The text you
  search is sent to Google or YouTube by that browser, as if you had typed it there.
* **Queue**, **Equalizer** (ten bands, presets such as Rock, Jazz, Bass Boost, and your own), **Lyrics**
  (put a `.lrc` or `.txt` file with the same name next to the track) and **Statistics** are in the PLAYER
  section of the sidebar.
* The bar under the list has favourite, shuffle, repeat, volume, the waveform seek bar and the spectrum
  display. The small window icon (or Ctrl+M) opens the **mini-player**.
* Space plays and pauses, Ctrl+Left / Right skip. All shortcuts are listed and can be changed in
  SETTINGS > Interface.
