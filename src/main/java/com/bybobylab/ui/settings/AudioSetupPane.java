package com.bybobylab.ui.settings;

import com.bybobylab.app.AppContext;
import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.audio.AudioTypes.BackendInfo;
import com.bybobylab.audio.AudioTypes.DeviceConfig;
import com.bybobylab.audio.AudioTypes.DeviceInfo;
import com.bybobylab.audio.Meters;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.controls.Knob;
import com.bybobylab.ui.controls.LevelMeter;
import com.bybobylab.ui.util.Fx;
import com.bybobylab.ui.util.UiClock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import javafx.util.StringConverter;

/**
 * The audio configuration panel: driver type, devices, channels, sample rate, buffer size, levels,
 * monitoring, live meters, engine status, latency figures and the guided input test.
 *
 * <p>Nothing here guesses: the device lists are what the drivers enumerate, the rates and buffer sizes are
 * what the drivers report (or the standard set to try, where a driver does not say), and the status and
 * latency lines repeat what the opened stream reports. A latency figure is only called "measured" after
 * the loopback test has actually measured it.
 */
final class AudioSetupPane extends VBox {

    /** A driver type; {@code sharedOutput} (WASAPI exclusive only): the output stays shared with other applications. */
    private record Driver(String label, String backend, boolean exclusive, boolean sharedOutput) {
        Driver(String label, String backend, boolean exclusive) { this(label, backend, exclusive, false); }

        @Override public String toString() { return label; }
    }

    /** A device entry of a combo box; {@code info == null} is the "none" / "system default" entry. */
    private record DeviceChoice(String label, DeviceInfo info) {
        @Override public String toString() { return label; }
    }

    private record NumberChoice(String label, int value) {
        @Override public String toString() { return label; }
    }

    private static final int[] STANDARD_RATES = {44100, 48000, 88200, 96000, 176400, 192000};
    private static final int[] STANDARD_BUFFERS = {32, 64, 96, 128, 144, 192, 256, 384, 480, 512, 768, 960, 1024, 2048};

    private final AppContext context;
    private final AudioDeviceService devices;
    private final AudioEngine engine;
    private final UiClock clock;

    private final ComboBox<Driver> driver = new ComboBox<>();
    private final ComboBox<DeviceChoice> input = new ComboBox<>();
    private final ComboBox<DeviceChoice> output = new ComboBox<>();
    private final ComboBox<NumberChoice> inputChannel = new ComboBox<>();
    private final ComboBox<NumberChoice> outputPair = new ComboBox<>();
    private final ComboBox<NumberChoice> sampleRate = new ComboBox<>();
    private final ComboBox<NumberChoice> bufferSize = new ComboBox<>();
    private final HBox inputRow, presetRow = new HBox(6);
    private final Label outputLabelText = new Label();
    private final Label detection = Controls.caption("");
    private final Button selectDetected = new Button("Select it");
    private final Label result = new Label();
    private final Label statusLine = Controls.readout("");
    private final Label latencyLine = Controls.readout("");
    private final Label measuredLine = Controls.readout("");
    private final Label hint = new Label();
    private final Label inputDb = Controls.readout("-∞ dBFS");
    private final Button apply = Controls.primaryButton("Apply", Icons.CHECK);
    private final Button asioPanel = Controls.button("ASIO Control Panel", Icons.SETTINGS);
    private List<BackendInfo> backends = List.of();
    private boolean populating;

    AudioSetupPane(AppContext context) {
        this.context = context;
        this.devices = context.devices();
        this.engine = context.engine();
        this.clock = context.get(UiClock.class);
        setSpacing(14);
        getStyleClass().add("settings-page");

        driver.getItems().addAll(new Driver("ASIO  (lowest latency, uses the interface's own driver)", "asio", false),
                new Driver("WASAPI Exclusive input, shared output  (low latency, other apps can still play)", "wasapi", true, true),
                new Driver("WASAPI Exclusive  (low latency, takes the output for Byboby-lab only)", "wasapi", true),
                new Driver("WASAPI Shared  (other applications keep playing)", "wasapi", false),
                new Driver("DirectSound  (compatibility, high latency)", "dsound", false));
        for (ComboBox<?> c : new ComboBox<?>[] {driver, input, output, inputChannel, outputPair, sampleRate, bufferSize}) c.setMaxWidth(460);
        driver.setPrefWidth(460);
        input.setPrefWidth(460);
        output.setPrefWidth(460);
        input.setCellFactory(v -> deviceCell());
        output.setCellFactory(v -> deviceCell());

        inputRow = Controls.formRow("Input device", input);
        HBox outputRow = Controls.formRow("Output device", output);
        outputLabelText.textProperty().addListener((o, a, b) -> ((Label) outputRow.getChildren().get(0)).setText(b));

        selectDetected.setOnAction(e -> selectSwissonic());
        Fx.setShown(selectDetected, false);
        HBox detectRow = new HBox(10, Icons.of(Icons.INFO, 14), detection, selectDetected);
        detectRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(detection, Priority.ALWAYS);

        Button rescan = Controls.button("Rescan devices", Icons.REFRESH);
        rescan.setOnAction(e -> refresh());
        Button stop = Controls.button("Stop engine", Icons.STOP);
        stop.setOnAction(e -> devices.stop());
        apply.setOnAction(e -> applySelection());
        asioPanel.setOnAction(e -> {
            if (!engine.showAsioControlPanel()) shell().toast("The running driver has no control panel (only ASIO drivers do).", Shell.ToastKind.INFO);
        });
        result.setWrapText(true);
        result.setMaxWidth(760);

        VBox deviceBox = Controls.panel("Audio device", detectRow, Controls.formRow("Driver type", driver), inputRow, outputRow,
                Controls.formRow("Guitar input channel", inputChannel), Controls.formRow("Output channels", outputPair),
                Controls.formRow("Sample rate", sampleRate), Controls.formRow("Buffer size", bufferSize), Controls.formRow("Buffer preset", presetRow),
                Controls.row(8, apply, rescan, asioPanel, stop), result);

        getChildren().addAll(deviceBox, buildLevels(), buildStatus(), buildInputTest(), buildNotes());

        driver.valueProperty().addListener((o, a, b) -> { if (!populating) populateDevices(null); });
        input.valueProperty().addListener((o, a, b) -> { if (!populating) populateDetails(null); });
        output.valueProperty().addListener((o, a, b) -> { if (!populating) populateDetails(null); });
        sampleRate.valueProperty().addListener((o, a, b) -> { if (!populating) buildPresets(); });
        inputChannel.valueProperty().addListener((o, a, b) -> { if (!populating && b != null) devices.setInputChannel(b.value()); });
        outputPair.valueProperty().addListener((o, a, b) -> { if (!populating && b != null) devices.setOutputChannels(b.value(), b.value() + 1); });

        clock.statusProperty().addListener((o, a, s) -> showStatus(s));
        context.events().subscribe(AudioDeviceService.DevicesChanged.class, Fx.onFx(e -> {
            backends = e.backends();
            populateAll();
        }));
        showStatus(clock.statusProperty().get());
        backends = devices.devices();
        populateAll();
        if (engine.isAvailable()) refresh();
        else setDisable(true);
    }

    private Shell shell() { return context.get(Shell.class); }

    private ListCell<DeviceChoice> deviceCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(DeviceChoice item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : item.label());
                setDisable(item != null && item.info() != null && !item.info().available());
            }
        };
    }

    // ------------------------------------------------------------------ sections
    private Node buildLevels() {
        Knob inputGain = new Knob("INPUT GAIN", -24, 36, 0, 52).unit("dB").decimals(1)
                .tooltip("Digital gain applied after the interface. Set the real recording level with the gain knob on the interface first.");
        inputGain.setValue(devices.inputGainDb());
        inputGain.setOnUserChange(devices::setInputGainDb);
        Knob outputGain = new Knob("OUTPUT GAIN", -60, 6, -6, 52).unit("dB").decimals(1).tooltip("Master output level (same control as the transport bar)");
        outputGain.setValue(Math.max(-60, devices.outputGainDb()));
        outputGain.setOnUserChange(devices::setOutputGainDb);
        context.settings().addListener((key, value) -> {
            if (SettingKeys.AUDIO_OUTPUT_GAIN_DB.equals(key)) Fx.run(() -> outputGain.setValue(Math.max(-60, devices.outputGainDb())));
        });
        Knob guitarVolume = new Knob("GUITAR MONITOR", -40, 12, 0, 52).unit("dB").decimals(1).tooltip("Level of the processed guitar in the output. Does not change recordings.");
        guitarVolume.setValue(devices.guitarVolumeDb());
        guitarVolume.setOnUserChange(devices::setGuitarVolumeDb);
        ToggleButton monitoring = Controls.ledToggle("MONITORING");
        monitoring.setSelected(devices.monitoring());
        monitoring.selectedProperty().addListener((o, a, on) -> devices.setMonitoring(on));
        VBox monitorBox = new VBox(6, monitoring, Controls.caption("Hear the processed guitar\nthrough the output."));
        monitorBox.setAlignment(Pos.CENTER_LEFT);

        LevelMeter inMeter = new LevelMeter(Orientation.VERTICAL), outL = new LevelMeter(Orientation.VERTICAL), outR = new LevelMeter(Orientation.VERTICAL);
        for (LevelMeter m : new LevelMeter[] {inMeter, outL, outR}) m.setPrefSize(12, 110);
        Label clip = Controls.chip("CLIP", "danger");
        clip.setOpacity(0.25);
        VBox inBox = new VBox(4, Controls.heading("Input"), new HBox(8, inMeter, new VBox(6, inputDb, clip)));
        VBox outBox = new VBox(4, Controls.heading("Output"), new HBox(3, outL, outR));
        clock.whileShowing(inMeter, () -> {
            inMeter.update(clock.meter(Meters.INPUT_PEAK));
            outL.update(clock.meter(Meters.MASTER_L));
            outR.update(clock.meter(Meters.MASTER_R));
            if (clock.meter(Meters.INPUT_CLIP) > 0.5f) inMeter.flagClip();
            clip.setOpacity(inMeter.clipped() ? 1.0 : 0.25);
            inputDb.setText(inMeter.peakHoldDb() <= -100 ? "-∞ dBFS" : String.format(Locale.ROOT, "%.1f dBFS", inMeter.peakHoldDb()));
        });
        HBox row = new HBox(26, inputGain, outputGain, guitarVolume, monitorBox, Controls.spacer(), inBox, outBox);
        row.setAlignment(Pos.CENTER_LEFT);
        return Controls.panel("Levels and monitoring", row);
    }

    private Node buildStatus() {
        Button measure = Controls.button("Measure round-trip latency", Icons.CLOCK);
        measure.setOnAction(e -> runLatencyTest(measure));
        double stored = context.settings().getDouble(SettingKeys.AUDIO_MEASURED_LATENCY_MS, -1);
        measuredLine.setText(stored > 0 ? String.format(Locale.ROOT, "Measured round trip (loopback test): %.1f ms", stored) : "Measured round trip: not measured yet");
        Label how = Controls.caption("To measure: connect a cable from interface output 1 to the selected input, set the interface's direct-monitor "
                + "control fully to the computer side, then press the button. A short burst is played and timed on its way back. "
                + "Without the cable no figure is shown.");
        return Controls.panel("Engine status and latency", statusLine, latencyLine, measuredLine, Controls.row(10, measure), how);
    }

    private Node buildInputTest() {
        LevelMeter raw = new LevelMeter(Orientation.HORIZONTAL);
        raw.setPrefSize(520, 16);
        raw.setMaxWidth(520);
        hint.getStyleClass().add("level-hint");
        clock.whileShowing(raw, () -> {
            raw.update(clock.meter(Meters.RAW_INPUT_PEAK));
            if (clock.frame() % 6 != 0) return;
            AudioStatus s = clock.statusProperty().get();
            double peak = raw.peakHoldDb();
            hint.getStyleClass().removeAll("text-ok", "text-warn", "text-danger", "faint");
            if (!s.running()) {
                hint.setText("The audio engine is not running. Apply a device above.");
                hint.getStyleClass().add("faint");
            } else if (!s.hasInput()) {
                hint.setText("No input device is open. Select the interface as input device and press Apply.");
                hint.getStyleClass().add("text-warn");
            } else if (raw.clipped() || peak > -1.0) {
                hint.setText("Clipping - turn the GAIN knob on the interface down.");
                hint.getStyleClass().add("text-danger");
            } else if (peak > -6.0) {
                hint.setText("Hot - fine for the loudest strums, but back the interface gain off slightly.");
                hint.getStyleClass().add("text-warn");
            } else if (peak > -30.0) {
                hint.setText("Good level. The loudest playing should peak between -18 and -6 dBFS.");
                hint.getStyleClass().add("text-ok");
            } else if (peak > -55.0) {
                hint.setText("Signal detected but weak - turn the GAIN knob on the interface up.");
                hint.getStyleClass().add("text-warn");
            } else {
                hint.setText("No signal on this channel. Check the cable, the selected input channel and the INST / Hi-Z switch.");
                hint.getStyleClass().add("faint");
            }
        });
        VBox steps = new VBox(8, step(1, "Plug the guitar into input 1 of the interface and switch that input to INST / Hi-Z if it has such a switch."),
                step(2, "Above, choose the interface as input and output device, select the input channel the guitar is plugged into, and press Apply."),
                step(3, "Play as hard as you ever will. Turn the GAIN knob on the interface until the meter below peaks between -18 and -6 dBFS and never shows CLIP."),
                step(4, "Leave INPUT GAIN at 0 dB unless the interface cannot deliver enough level; it is digital gain and cannot undo clipping at the converter."),
                step(5, "Turn MONITORING on and open the GUITAR workspace to hear the processed sound. If you hear the dry guitar doubled, turn the interface's direct-monitor control to the computer side."));
        Label caption = Controls.heading("Interface input level (before input gain)");
        return Controls.panel("Input test and calibration", steps, caption, raw, hint);
    }

    private Node buildNotes() {
        return Controls.panel("Drivers and troubleshooting",
                Controls.caption("ASIO: needs the ASIO driver supplied for your interface (for the Swissonic Audio 2: the driver from the manufacturer's download page). "
                        + "Once installed it appears in the driver list after Rescan. One driver provides both input and output."),
                Controls.caption("WASAPI Exclusive input, shared output: the guitar input is Byboby-lab's alone (low delay); the output goes through the Windows mixer, "
                        + "so a browser, a tab player or a video can still be heard. The output adds a little delay compared with full exclusive mode."),
                Controls.caption("WASAPI Exclusive: works with the standard Windows driver. Byboby-lab takes the device for itself; other applications are silent on it. "
                        + "Sound enhancers that pass all Windows sound to that output (FxSound, SteelSeries Sonar and the like) lose it and may stay silent "
                        + "until they are restarted, even after Byboby-lab lets go."),
                Controls.caption("WASAPI Shared: runs at the sample rate set in Windows (Sound settings > device > Properties > Advanced)."),
                Controls.caption("Crackles or XRUN counts in the top bar: choose a larger buffer (Balanced or Stable). Too much delay while playing: choose a smaller one. "
                        + "What is achievable depends on the driver, the Windows configuration, the sample rate and this computer. See docs\\TROUBLESHOOTING.md."));
    }

    private static Node step(int n, String text) {
        Label number = new Label(Integer.toString(n));
        number.getStyleClass().add("step-number");
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMaxWidth(760);
        HBox row = new HBox(number, label);
        row.getStyleClass().add("instruction-step");
        return row;
    }

    // ------------------------------------------------------------------ population
    private void refresh() {
        result.setText("Scanning audio devices...");
        result.getStyleClass().removeAll("text-danger", "text-ok");
        Fx.then(devices.refreshDevices(), list -> result.setText(""), error -> {
            result.setText("Device scan failed: " + error.getMessage());
            result.getStyleClass().add("text-danger");
        });
    }

    private Optional<BackendInfo> backend(String id) { return backends.stream().filter(b -> b.id().equals(id)).findFirst(); }

    private void populateAll() {
        populating = true;
        try {
            Optional<DeviceConfig> wanted = devices.wantedConfig();
            Driver choice = null;
            if (wanted.isPresent()) {
                for (Driver d : driver.getItems())
                    if (d.backend().equals(wanted.get().backend()) && d.exclusive() == wanted.get().exclusive() && d.sharedOutput() == wanted.get().sharedOutput()) choice = d;
            }
            if (choice == null) {
                // nothing configured yet: prefer ASIO when a usable driver exists, otherwise exclusive WASAPI input with a
                // shared output (other applications stay audible)
                boolean asio = backend("asio").map(b -> b.devices().stream().anyMatch(DeviceInfo::available)).orElse(false);
                choice = driver.getItems().get(asio ? 0 : 1);
            }
            driver.setValue(choice);
        } finally {
            populating = false;
        }
        populateDevices(devices.wantedConfig().orElse(null));
        updateDetection();
    }

    private void populateDevices(DeviceConfig select) {
        populating = true;
        try {
            Driver d = driver.getValue();
            if (d == null) return;
            boolean asio = "asio".equals(d.backend());
            Fx.setShown(inputRow, !asio);
            outputLabelText.setText(asio ? "ASIO driver" : "Output device");
            asioPanel.setDisable(!asio);
            List<DeviceInfo> list = backend(d.backend()).map(BackendInfo::devices).orElse(List.of());
            List<DeviceChoice> ins = new ArrayList<>(), outs = new ArrayList<>();
            ins.add(new DeviceChoice("None (playback only)", null));
            if (!asio) outs.add(new DeviceChoice("System default output", null));
            for (DeviceInfo info : list) {
                String label = info.name() + (info.available() ? "" : "  -  not available" + (info.status().isEmpty() ? "" : " (" + info.status() + ")"));
                if (info.isInput() && !asio) ins.add(new DeviceChoice(label + (info.isDefaultInput() ? "  (Windows default)" : ""), info));
                if (info.isOutput()) outs.add(new DeviceChoice(label + (info.isDefaultOutput() ? "  (Windows default)" : ""), info));
            }
            input.getItems().setAll(ins);
            output.getItems().setAll(outs);
            input.setValue(pick(ins, select == null ? null : select.inputId(), false));
            output.setValue(pick(outs, select == null ? null : select.outputId(), asio));
            if (outs.isEmpty()) {
                String why = backend(d.backend()).map(BackendInfo::error).orElse("");
                result.setText(asio ? (engine.description().asioCompiled() ? "No ASIO driver is installed. Install the driver for your interface, then press Rescan."
                        : "This build of Byboby-lab was made without ASIO support.") : (why.isEmpty() ? "No devices found for this driver type." : why));
            } else if (!result.getText().startsWith("Scanning")) {
                result.setText("");
            }
        } finally {
            populating = false;
        }
        populateDetails(select);
    }

    private static DeviceChoice pick(List<DeviceChoice> choices, String id, boolean preferFirstDevice) {
        if (id != null && !id.isEmpty()) for (DeviceChoice c : choices) if (c.info() != null && c.info().id().equals(id)) return c;
        if (preferFirstDevice) for (DeviceChoice c : choices) if (c.info() != null && c.info().available()) return c;
        return choices.isEmpty() ? null : choices.get(0);
    }

    private void populateDetails(DeviceConfig select) {
        populating = true;
        try {
            Driver d = driver.getValue();
            if (d == null) return;
            boolean asio = "asio".equals(d.backend());
            DeviceInfo out = output.getValue() == null ? null : output.getValue().info();
            DeviceInfo in = asio ? out : (input.getValue() == null ? null : input.getValue().info());

            List<NumberChoice> channels = new ArrayList<>();
            int inCount = in == null ? 0 : in.inputChannels();
            for (int c = 0; c < Math.max(inCount, 1); c++) {
                String name = in != null && c < in.inputChannelNames().size() ? in.inputChannelNames().get(c) : "Input " + (c + 1);
                channels.add(new NumberChoice(name, c));
            }
            inputChannel.getItems().setAll(channels);
            inputChannel.setValue(channels.get(Math.min(devices.inputChannel(), channels.size() - 1)));
            inputChannel.setDisable(in == null);

            List<NumberChoice> pairs = new ArrayList<>();
            int outCount = out == null ? 2 : Math.max(2, out.outputChannels());
            for (int c = 0; c + 1 < outCount; c += 2) pairs.add(new NumberChoice("Outputs " + (c + 1) + " / " + (c + 2), c));
            outputPair.getItems().setAll(pairs);
            NumberChoice pair = pairs.get(0);
            for (NumberChoice p : pairs) if (p.value() == devices.outputLeft()) pair = p;
            outputPair.setValue(pair);

            TreeSet<Integer> rates = new TreeSet<>();
            boolean sharedMix = "wasapi".equals(d.backend()) && !d.exclusive();
            if (out != null) rates.addAll(out.sampleRates());
            if (in != null && asio) rates.addAll(in.sampleRates());
            if (rates.isEmpty() || ("wasapi".equals(d.backend()) && d.exclusive())) for (int r : STANDARD_RATES) rates.add(r);
            List<NumberChoice> rateChoices = new ArrayList<>();
            rateChoices.add(new NumberChoice(sharedMix ? "Windows mix rate (device default)" : "Device default", 0));
            for (int r : rates) rateChoices.add(new NumberChoice(String.format(Locale.ROOT, "%,d Hz", r), r));
            sampleRate.getItems().setAll(rateChoices);
            int wantRate = select != null ? select.sampleRate() : context.settings().getInt(SettingKeys.AUDIO_SAMPLE_RATE, 0);
            sampleRate.setValue(rateChoices.stream().filter(c -> c.value() == wantRate).findFirst().orElse(rateChoices.get(0)));

            TreeSet<Integer> sizes = new TreeSet<>();
            if (out != null && !out.bufferSizes().isEmpty()) sizes.addAll(out.bufferSizes());
            else for (int b : STANDARD_BUFFERS) sizes.add(b);
            List<NumberChoice> sizeChoices = new ArrayList<>();
            sizeChoices.add(new NumberChoice("Driver default", 0));
            for (int b : sizes) sizeChoices.add(new NumberChoice(b + " samples", b));
            bufferSize.getItems().setAll(sizeChoices);
            int wantBuffer = select != null ? select.bufferFrames() : context.settings().getInt(SettingKeys.AUDIO_BUFFER_FRAMES, 0);
            bufferSize.setValue(sizeChoices.stream().filter(c -> c.value() == wantBuffer).findFirst().orElse(sizeChoices.get(0)));
            bufferSize.setConverter(new StringConverter<>() {
                @Override
                public String toString(NumberChoice c) {
                    if (c == null) return "";
                    int rate = sampleRate.getValue() == null || sampleRate.getValue().value() == 0 ? 48000 : sampleRate.getValue().value();
                    return c.value() == 0 ? c.label() : String.format(Locale.ROOT, "%d samples  (%.1f ms at %.1f kHz)", c.value(), 1000.0 * c.value() / rate, rate / 1000.0);
                }

                @Override public NumberChoice fromString(String s) { return null; }
            });
        } finally {
            populating = false;
        }
        buildPresets();
    }

    private void buildPresets() {
        presetRow.getChildren().clear();
        Driver d = driver.getValue();
        if (d == null) return;
        DeviceInfo out = output.getValue() == null ? null : output.getValue().info();
        int rate = sampleRate.getValue() == null ? 0 : sampleRate.getValue().value();
        for (Map.Entry<String, Integer> p : AudioDeviceService.bufferPresets(d.backend(), d.exclusive(), rate == 0 ? 48000 : rate, out).entrySet()) {
            Button b = new Button(p.getKey());
            b.setOnAction(e -> {
                NumberChoice best = null;
                for (NumberChoice c : bufferSize.getItems()) {
                    if (c.value() == 0) continue;
                    if (best == null || Math.abs(c.value() - p.getValue()) < Math.abs(best.value() - p.getValue())) best = c;
                }
                if (best != null) bufferSize.setValue(best);
            });
            presetRow.getChildren().add(b);
        }
        presetRow.getChildren().add(Controls.caption("Low Latency for playing, Stable when you hear crackles."));
        presetRow.setAlignment(Pos.CENTER_LEFT);
    }

    private void updateDetection() {
        List<DeviceInfo> matches = backends.stream().flatMap(b -> b.devices().stream()).filter(x -> x.name().toLowerCase().contains("swissonic")).toList();
        if (matches.isEmpty()) {
            detection.setText("No connected device reports the name \"Swissonic\" right now. Connect the Swissonic Audio 2 and press Rescan - "
                    + "or pick your interface from the lists by the name Windows shows for it.");
            Fx.setShown(selectDetected, false);
        } else {
            TreeSet<String> names = new TreeSet<>();
            matches.forEach(m -> names.add(m.name()));
            detection.setText("Swissonic interface found: " + String.join(", ", names));
            Fx.setShown(selectDetected, true);
        }
    }

    /** Selects the Swissonic entries for the current driver type, switching driver type if needed. */
    private void selectSwissonic() {
        Driver current = driver.getValue();
        List<Driver> order = new ArrayList<>();
        if (current != null) order.add(current);
        order.addAll(driver.getItems());
        for (Driver d : order) {
            Optional<DeviceInfo> out = AudioDeviceService.findSwissonic(backends, d.backend(), false);
            if (out.isEmpty()) continue;
            Optional<DeviceInfo> in = AudioDeviceService.findSwissonic(backends, d.backend(), true);
            driver.setValue(d);
            populateDevices(new DeviceConfig(d.backend(), in.map(DeviceInfo::id).orElse(""), out.get().id(), d.exclusive(), 0, 0, d.sharedOutput()));
            result.setText("Swissonic selected. Check the input channel, then press Apply.");
            return;
        }
    }

    // ------------------------------------------------------------------ actions
    private void applySelection() {
        Driver d = driver.getValue();
        if (d == null) return;
        boolean asio = "asio".equals(d.backend());
        DeviceInfo out = output.getValue() == null ? null : output.getValue().info();
        DeviceInfo in = input.getValue() == null ? null : input.getValue().info();
        if (asio && out == null) {
            result.setText("Select an ASIO driver first.");
            return;
        }
        String outId = out == null ? "" : out.id();
        String inId = asio ? outId : (in == null ? "" : in.id());
        DeviceConfig cfg = new DeviceConfig(d.backend(), inId, outId, d.exclusive(), sampleRate.getValue() == null ? 0 : sampleRate.getValue().value(),
                bufferSize.getValue() == null ? 0 : bufferSize.getValue().value(), d.sharedOutput());
        apply.setDisable(true);
        result.getStyleClass().removeAll("text-danger", "text-ok");
        result.setText("Opening the device...");
        Fx.then(devices.apply(cfg), r -> {
            apply.setDisable(false);
            if (r.ok()) {
                AudioStatus s = devices.status();
                result.setText("Running." + (s.note().isEmpty() ? "" : " " + s.note()) + (cfg.hasInput() ? "" : " No input selected: guitar and recording are unavailable."));
                result.getStyleClass().add("text-ok");
                if (inputChannel.getValue() != null) devices.setInputChannel(inputChannel.getValue().value());
                if (outputPair.getValue() != null) devices.setOutputChannels(outputPair.getValue().value(), outputPair.getValue().value() + 1);
            } else {
                result.setText(r.error() + "  Nothing else was opened in its place.");
                result.getStyleClass().add("text-danger");
            }
        }, error -> {
            apply.setDisable(false);
            result.setText("Opening the device failed: " + error.getMessage());
            result.getStyleClass().add("text-danger");
        });
    }

    private void showStatus(AudioStatus s) {
        if (!engine.isAvailable()) {
            statusLine.setText("Audio engine unavailable: " + engine.unavailableReason());
            latencyLine.setText("");
            return;
        }
        if (!s.running()) {
            statusLine.setText(s.lost() ? "Engine: device disconnected" + (s.lostReason().isEmpty() ? "" : " (" + s.lostReason() + ")") : "Engine: stopped");
            latencyLine.setText("Latency: -");
            return;
        }
        statusLine.setText(String.format(Locale.ROOT, "Engine: running   %s   %,.0f Hz   buffer %d samples (%.1f ms)   in %d / out %d   drop-outs %d",
                s.backend().toUpperCase(Locale.ROOT) + (s.exclusive() ? (s.sharedOutput() ? " exclusive in / shared out" : " exclusive") : ""), s.sampleRate(),
                s.bufferFrames(), s.bufferMs(), s.inputChannels(),
                s.outputChannels(), s.dropouts()));
        String in = s.inputLatencyMs() >= 0 ? String.format(Locale.ROOT, "%.1f ms", s.inputLatencyMs()) : "not reported";
        String out = s.outputLatencyMs() >= 0 ? String.format(Locale.ROOT, "%.1f ms", s.outputLatencyMs()) : "not reported";
        String total = s.inputLatencyMs() >= 0 && s.outputLatencyMs() >= 0
                ? String.format(Locale.ROOT, "   reported round trip %.1f ms", s.inputLatencyMs() + s.outputLatencyMs()) : "";
        latencyLine.setText("Driver-reported latency (not measured):  input " + in + "   output " + out + total);
    }

    private void runLatencyTest(Button button) {
        AudioStatus s = clock.statusProperty().get();
        if (!s.hasInput()) {
            measuredLine.setText("Measured round trip: needs a running device with an input.");
            return;
        }
        button.setDisable(true);
        measuredLine.setText("Measuring...");
        engine.startLatencyTest();
        Timeline poll = new Timeline();
        poll.getKeyFrames().add(new KeyFrame(Duration.millis(100), e -> {
            double r = engine.latencyTestResultMs();
            if (r == -1) return;
            poll.stop();
            button.setDisable(false);
            if (r > 0) {
                measuredLine.setText(String.format(Locale.ROOT, "Measured round trip (loopback test): %.1f ms", r));
                context.settings().put(SettingKeys.AUDIO_MEASURED_LATENCY_MS, r);
            } else {
                measuredLine.setText("Measured round trip: no signal came back. Connect an output to the selected input with a cable and try again.");
            }
        }));
        poll.setCycleCount(60);
        poll.setOnFinished(e -> button.setDisable(false));
        poll.play();
    }
}
