# Audio drivers and the Swissonic Audio 2

Byboby-lab talks to audio hardware through three Windows driver models. Which one is best depends on the
driver that is installed for your interface - Byboby-lab enumerates what is actually present and never
assumes a device or a driver.

| Driver type | What it is | Latency | Notes |
|---|---|---|---|
| **ASIO** | The interface manufacturer's own low-latency driver | Lowest | One driver provides input and output together. Needs the manufacturer's driver. |
| **WASAPI Exclusive input, shared output** | Input reserved for Byboby-lab, output through the Windows mixer | Low in, medium out (about 10 ms) | Other programs (a browser, a tab player) can still be heard on the output. Tested 2026-12-05: Swissonic in at 48 kHz / Realtek out, 0 dropouts, while a second program played on the same output; in full exclusive mode that program got "device busy". |
| **WASAPI Exclusive** | Windows' native API with the device reserved for Byboby-lab | Low | Works with the standard Windows USB audio driver. Other programs are silent on that device while Byboby-lab runs. |
| **WASAPI Shared** | Windows' native API through the Windows mixer | Medium (about 10 ms per direction, driver dependent) | Other programs keep playing. Runs at the sample rate set in Windows. |
| **DirectSound** | Legacy API | High | Compatibility fallback only. |

## Swissonic Audio 2

What is known and what is not:

* The retailer's product information lists the Audio 2 as a 2-in / 2-out USB 2.0 interface, 24 bit /
  192 kHz, for Windows 10 or later with **ASIO 2.0, MME, WDM and DirectSound** support. A Windows driver is
  offered for download by the manufacturer.
* The Audio 2 was first connected to the development PC on 2026-12-04, **without its ASIO driver**: Windows
  runs it with its built-in USB audio driver and names it "Speakers (Swissonic Audio ASIO)" (output) and
  "Line (Swissonic Audio ASIO)" (input, 2 channels). "ASIO" there is only part of the name; the ASIO list
  in Byboby-lab shows the interface only after the manufacturer's driver is installed. Byboby-lab opened its input
  and output through WASAPI and DirectSound; no guitar was played into it yet. See "Verification status".

### Recommended setup

1. Install the Swissonic driver from the manufacturer's / retailer's download page for the Audio 2 and
   reboot if the installer asks for it.
2. Connect the interface directly to a USB port of the computer (avoid unpowered hubs).
3. Start Byboby-lab, open **SETTINGS > Audio** and press **Rescan devices**.
4. If a device whose name contains "Swissonic" is found, the panel says so and offers **Select it**.
   Otherwise pick the entries Windows shows for the interface (the names come from the driver).
5. Driver type:
   * **ASIO** if the Swissonic driver appears in the ASIO driver list - this is normally the lowest-latency
     choice. Use **ASIO Control Panel** to open the driver's own settings.
   * otherwise **WASAPI Exclusive input, shared output** with the Swissonic input and output selected
     (plain **WASAPI Exclusive** saves a few milliseconds but silences every other program on that output).
6. Choose the guitar input channel (the socket the guitar is plugged into; use the INST / Hi-Z input or
   switch if the interface has one), a sample rate (48 000 Hz is a good default) and a buffer preset
   (**Low Latency** first), then **Apply**.
7. Follow **Input test and calibration** on the same page.

If you prefer not to install the vendor driver, the interface may also work with Windows' built-in USB
audio driver (then it appears under WASAPI and DirectSound only). Whether the Audio 2 is fully class
compliant on Windows is not confirmed by the sources consulted - try it; Byboby-lab will list whatever
Windows exposes.

### Direct monitoring

Most small interfaces can route the input straight to the headphones ("direct monitor", sometimes a MIX
knob between INPUT and PLAYBACK / PC). For playing through Byboby-lab's amplifiers, turn that control fully
to the computer / playback side, otherwise you hear the dry guitar on top of the processed sound.

## Buffer size, sample rate and latency

* The buffer size is the block of audio the driver hands over at a time. Smaller = less delay between
  picking a string and hearing it, but more risk of crackles (drop-outs, shown as XRUN in the top bar).
* Presets: **Low Latency** for playing, **Balanced** for everyday use, **Stable** when you hear crackles
  or mix a large project. Manual sizes are available in the same list; for ASIO the list contains exactly
  the sizes the driver offers.
* Higher sample rates shorten the buffer in time but cost more CPU. 48 kHz is recommended.
* The status panel shows the buffer in samples and milliseconds, and the input / output latency **as
  reported by the driver**. Reported values are the driver's own claim; they are labelled as such and are
  not measurements.
* A real number is available from **Measure round-trip latency**: connect an output of the interface to
  the selected input with a cable, press the button, and Byboby-lab plays a short burst and times its return.
  The result is stored and used to line up recordings.
* What you will actually achieve depends on the interface driver, the Windows configuration (power plan,
  background software, USB port), the buffer size, the sample rate and the computer. Byboby-lab does not
  promise a figure.

## Device loss and reconnection

If the interface is unplugged or its driver resets, Byboby-lab shows **Device disconnected** and waits. It
does **not** switch to another device by itself. The banner offers **Retry**, **Audio Settings** and
**Use default output for music** (an explicit choice: music then plays through the Windows default output
while guitar input stays off). When the interface returns, Byboby-lab re-opens it automatically and restores
the rig, the session and the levels.

## ASIO licensing note

The ASIO backend is compiled against the Steinberg ASIO SDK, which is offered under a proprietary licence
or under GPLv3. `scripts\bootstrap.ps1` downloads the SDK from Steinberg; it is not redistributed in
this repository. If you distribute Byboby-lab binaries built with ASIO support, do so under terms compatible
with the licence option you use (GPLv3 unless you hold a Steinberg agreement). To build without ASIO, run
`scripts\bootstrap.ps1 -SkipAsio` before building - Byboby-lab then offers WASAPI and DirectSound only and
says so in the driver list. ASIO is a trademark of Steinberg Media Technologies GmbH.

## Verification status

| Area | Status |
|---|---|
| ASIO host: driver enumeration, open, duplex streaming, sample formats, driver-reported latency, clean close | Tested against the "Realtek ASIO" driver present on the development PC (2 in / 2 out, 48 kHz, 528-sample buffer) |
| WASAPI shared and exclusive, DirectSound: enumeration, open, streaming, close | Tested on the development PC's Realtek output (output-only streams) |
| Swissonic Audio 2 through WASAPI / DirectSound (2026-12-04, test `real_interface_input_opens`) | Found by name; input + output opened and ran 3 s each with 0 dropouts: WASAPI shared (44.1 kHz input format, so resampled), WASAPI exclusive 48 kHz / 128 frames (2.67 ms buffer, driver-reported 11.6 ms in + 10.7 ms out), WASAPI exclusive 44.1 kHz (device resamples from 48 kHz), DirectSound 48 kHz / 30 ms. Input with nothing played: about -54 to -61 dBFS peak |
| Swissonic with a guitar (2026-12-04, test `real_interface_listen`, WASAPI exclusive 48 kHz / 128) | Guitar on input 1: low E peaks -9.5 to -19 dBFS, input 2 silent (about -72 dBFS); pitch detector read E2 in 40 of 40 readings; 0 dropouts in 20 s |
| Swissonic: its ASIO driver, hearing the guitar through Byboby-lab, real round-trip latency, disconnect / reconnect | **Not verified** (the ASIO driver is not installed; monitoring was off during the checks) |


| Loopback latency measurement | Logic tested with a simulated cable; **not verified on hardware** |
