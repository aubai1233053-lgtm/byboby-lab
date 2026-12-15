package com.bybobylab.ui.guitar;

import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.audio.Meters;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.controls.Knob;
import com.bybobylab.ui.controls.LevelMeter;
import com.bybobylab.ui.util.Fx;
import com.bybobylab.ui.util.UiClock;
import java.util.Locale;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * The guitar input strip: which interface and channel the guitar comes from, input gain, the input
 * level with its dB readout, a signal-present lamp, a latching clip warning, monitoring on / off and
 * level, the level of the processed guitar, and the engine's sample rate, buffer and state.
 *
 * <p>Everything shown is what the engine reports through {@link UiClock}; the controls write through
 * {@link AudioDeviceService}, so they stay in step with the Settings page and are remembered.
 */
final class InputPanel extends HBox {
    private final AudioDeviceService devices;
    private final AudioEngine engine;
    private final UiClock clock;

    private final Label deviceName = new Label();
    private final Label channel = Controls.caption("");
    private final Button openSettings = Controls.button("Audio settings", Icons.SETTINGS);
    private final Led signalLed = new Led("green", 10);
    private final Label signalText = new Label("NO SIGNAL");
    private final Label clip = Controls.chip("CLIP", "danger");
    private final Label inputDb = Controls.readout("-∞ dBFS");
    private final Label sampleRate = value("--"), buffer = value("--"), engineState = value("STOPPED");
    private final ToggleButton tunerToggle = Controls.ledToggle("TUNER");
    private java.util.function.Consumer<Boolean> onTuner;
    private boolean clipLatched;
    private double signalLevel;
    private int quietFrames;

    InputPanel(AudioDeviceService devices, AudioEngine engine, UiClock clock, SettingsService settings, Runnable showAudioSettings) {
        this.devices = devices;
        this.engine = engine;
        this.clock = clock;
        getStyleClass().addAll("panel", "input-panel");
        setAlignment(Pos.CENTER_LEFT);
        setSpacing(12);

        // --- source
        deviceName.getStyleClass().add("input-device");
        deviceName.setMinWidth(0);
        channel.setMinWidth(0);
        channel.setMaxHeight(30);  // two lines at most; the full text is in the tooltip
        Tooltip channelTip = new Tooltip();
        channelTip.textProperty().bind(channel.textProperty());
        channel.setTooltip(channelTip);
        openSettings.setOnAction(e -> showAudioSettings.run());
        openSettings.setMinWidth(Region.USE_PREF_SIZE);
        openSettings.setTooltip(new Tooltip("Open the audio settings"));
        Label sourceTitle = Controls.heading("Guitar input");
        sourceTitle.setMinWidth(Region.USE_PREF_SIZE);
        HBox sourceHead = new HBox(8, sourceTitle, Controls.spacer(), openSettings);
        sourceHead.setAlignment(Pos.CENTER_LEFT);
        sourceHead.setMinHeight(20);
        VBox source = new VBox(1, sourceHead, deviceName, channel);
        source.setAlignment(Pos.CENTER_LEFT);
        source.setMinWidth(210);
        source.setPrefWidth(220);
        HBox.setHgrow(source, Priority.SOMETIMES);

        // --- input gain and level
        Knob inputGain = new Knob("INPUT GAIN", -24, 36, 0, 30).unit("dB").decimals(1)
                .tooltip("Digital gain after the interface. Set the real level with the gain knob on the interface first; this cannot undo clipping there.");
        inputGain.setValue(devices.inputGainDb());
        inputGain.setOnUserChange(devices::setInputGainDb);
        inputGain.setMinWidth(Region.USE_PREF_SIZE);

        LevelMeter inputMeter = new LevelMeter(Orientation.HORIZONTAL);
        inputMeter.setPrefSize(150, 11);
        inputMeter.setMinWidth(90);
        Tooltip.install(inputMeter, new Tooltip("Guitar input after the input gain. Aim for peaks between -18 and -6 dBFS."));
        signalText.getStyleClass().add("signal-text");
        HBox signal = new HBox(5, signalLed, signalText);
        signal.setAlignment(Pos.CENTER_LEFT);
        Tooltip.install(signal, new Tooltip("Lights up when the selected input channel carries a signal"));
        clip.setOpacity(0.25);
        clip.setTooltip(new Tooltip("The input reached full scale. Turn the gain down, then click to clear."));
        clip.setOnMouseClicked(e -> {
            clipLatched = false;
            clip.setOpacity(0.25);
        });
        inputDb.setMinWidth(78);
        HBox indicators = new HBox(8, signal, Controls.spacer(), clip);
        indicators.setAlignment(Pos.CENTER_LEFT);
        HBox meterRow = new HBox(8, inputMeter, inputDb);
        meterRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(inputMeter, Priority.ALWAYS);
        VBox level = new VBox(5, Controls.heading("Input level"), meterRow, indicators);
        level.setAlignment(Pos.CENTER_LEFT);
        level.setMinWidth(170);
        HBox.setHgrow(level, Priority.SOMETIMES);

        // --- monitoring
        ToggleButton monitoring = Controls.ledToggle("MONITOR");
        monitoring.setTooltip(new Tooltip("Hear the processed guitar through the output. Off: the guitar is still processed, metered and recordable."));
        monitoring.setSelected(devices.monitoring());
        monitoring.selectedProperty().addListener((o, was, on) -> {
            if (on != devices.monitoring()) devices.setMonitoring(on);
        });
        Knob monitorVolume = new Knob("MONITOR VOL", -40, 12, 0, 30).unit("dB").decimals(1)
                .tooltip("Level of the processed guitar in the output. Does not change what is recorded.");
        monitorVolume.setValue(devices.guitarVolumeDb());
        monitorVolume.setOnUserChange(devices::setGuitarVolumeDb);
        monitorVolume.setMinWidth(Region.USE_PREF_SIZE);
        LevelMeter outL = new LevelMeter(Orientation.VERTICAL), outR = new LevelMeter(Orientation.VERTICAL);
        for (LevelMeter m : new LevelMeter[] {outL, outR}) {
            m.setPrefSize(8, 42);
            m.setMaxHeight(42);
        }
        HBox outMeters = new HBox(3, outL, outR);
        outMeters.setAlignment(Pos.CENTER);
        Tooltip.install(outMeters, new Tooltip("Processed guitar after the monitor volume (left / right)"));
        VBox out = new VBox(3, Controls.heading("Out"), outMeters);
        out.setAlignment(Pos.CENTER);
        out.setMinWidth(Region.USE_PREF_SIZE);
        tunerToggle.setTooltip(new Tooltip("Show the tuner over the page"));
        tunerToggle.setMinWidth(Region.USE_PREF_SIZE);
        tunerToggle.setMaxWidth(Double.MAX_VALUE);
        tunerToggle.setOnAction(e -> {
            if (onTuner != null) onTuner.accept(tunerToggle.isSelected());
        });
        monitoring.setMaxWidth(Double.MAX_VALUE);
        VBox monitorBox = new VBox(6, monitoring, tunerToggle);
        monitorBox.setAlignment(Pos.CENTER);
        monitorBox.setMinWidth(Region.USE_PREF_SIZE);
        monitoring.setMinWidth(Region.USE_PREF_SIZE);

        // --- engine
        VBox status = new VBox(3, item("SAMPLE RATE", sampleRate), item("BUFFER", buffer), item("ENGINE", engineState));
        status.setAlignment(Pos.CENTER_LEFT);
        status.setMinWidth(Region.USE_PREF_SIZE);

        Region statusDivider = divider();
        getChildren().addAll(source, divider(), inputGain, level, divider(), monitorBox, monitorVolume, out, statusDivider, status);
        // A narrow strip gives things up in two steps. First the rate / buffer / engine column, which the top
        // bar shows too, and the words on the settings button; then the output meters. The page never makes
        // the strip narrower than its content, so "no room" shows as "exactly at the minimum width"; a step is
        // taken back once there is clearly room again.
        int[] tight = {0};
        double[] stepWidth = new double[2];
        widthProperty().addListener((o, was, is) -> {
            double width = is.doubleValue();
            int now = tight[0], next = now;
            if (now < 2) stepWidth[now] = minWidth(-1);
            if (now < 2 && width <= stepWidth[now] + 0.5) next = now + 1;
            else if (now > 0 && width >= stepWidth[now - 1] + 24) next = now - 1;
            if (next == now) return;
            tight[0] = next;
            boolean roomy = next == 0;
            Fx.setShown(status, roomy);
            Fx.setShown(statusDivider, roomy);
            openSettings.setText(roomy ? "Audio settings" : "");
            source.setMinWidth(roomy ? 210 : 130);
            setSpacing(roomy ? 12 : 8);
            Fx.setShown(out, next < 2);
        });

        settings.addListener((key, v) -> {
            switch (key) {
                case SettingKeys.AUDIO_INPUT_GAIN_DB -> Fx.run(() -> inputGain.setValue(devices.inputGainDb()));
                case SettingKeys.AUDIO_GUITAR_VOLUME_DB -> Fx.run(() -> monitorVolume.setValue(devices.guitarVolumeDb()));
                case SettingKeys.AUDIO_MONITORING -> Fx.run(() -> monitoring.setSelected(devices.monitoring()));
                case SettingKeys.AUDIO_INPUT_CHANNEL -> Fx.run(() -> showStatus(clock.statusProperty().get()));
                default -> { }
            }
        });
        clock.statusProperty().addListener((o, was, s) -> showStatus(s));
        clock.lastErrorProperty().addListener((o, was, s) -> showStatus(clock.statusProperty().get()));
        showStatus(clock.statusProperty().get());

        clock.whileShowing(this, () -> {
            float peak = clock.meter(Meters.INPUT_PEAK);
            inputMeter.update(peak);
            outL.update(clock.meter(Meters.GUITAR_L));
            outR.update(clock.meter(Meters.GUITAR_R));
            if (clock.meter(Meters.INPUT_CLIP) > 0.5f) {
                inputMeter.flagClip();
                if (!clipLatched) {
                    clipLatched = true;
                    clip.setOpacity(1.0);
                }
            }
            signalLevel = Led.brightness(peak, signalLevel);
            signalLed.setLevel(signalLevel);
            boolean present = Meters.toDb(peak) > -55.0;
            quietFrames = present ? 0 : quietFrames + 1;
            if (clock.frame() % 4 == 0) {
                String text = quietFrames < 20 ? "SIGNAL" : "NO SIGNAL";
                if (!text.equals(signalText.getText())) {
                    signalText.setText(text);
                    signalText.getStyleClass().remove("text-ok");
                    if (quietFrames < 20) signalText.getStyleClass().add("text-ok");
                }
                double hold = inputMeter.peakHoldDb();
                inputDb.setText(hold <= -100 ? "-∞ dBFS" : String.format(Locale.ROOT, "%.1f dBFS", hold));
            }
        });
    }

    /** Called with true / false when the TUNER switch is pressed. */
    void setOnTuner(java.util.function.Consumer<Boolean> handler) { onTuner = handler; }

    /** Keeps the TUNER switch in step with the overlay (closed by its own button, Esc or a click outside). */
    void setTunerShown(boolean shown) { tunerToggle.setSelected(shown); }

    private void showStatus(AudioStatus s) {

        deviceName.getStyleClass().removeAll("text-warn", "text-danger");
        engineState.getStyleClass().removeAll("text-ok", "text-warn", "text-danger");
        boolean needsSetup = true;
        if (!engine.isAvailable()) {
            deviceName.setText("Audio engine not available");
            deviceName.getStyleClass().add("text-danger");
            channel.setText("Guitar processing is disabled.");
            engineState.setText("OFFLINE");
            engineState.getStyleClass().add("text-danger");
            sampleRate.setText("--");
            buffer.setText("--");
        } else if (s.hasInput()) {
            needsSetup = false;
            deviceName.setText(s.inputName().isEmpty() ? "Audio interface" : s.inputName());
            int index = devices.inputChannel();
            String name = index < s.inputChannelNames().size() ? s.inputChannelNames().get(index) : "Input " + (index + 1);
            channel.setText("Channel " + (index + 1) + (name.equalsIgnoreCase("Input " + (index + 1)) ? "" : "  ·  " + name) + "  ·  "
                    + backend(s));
        } else if (s.running()) {
            deviceName.setText("No input device is open");
            deviceName.getStyleClass().add("text-warn");
            channel.setText("Output only (" + (s.outputName().isEmpty() ? "default output" : s.outputName()) + "). Select your interface as input.");
        } else {
            String error = clock.lastErrorProperty().get();
            deviceName.setText(s.lost() ? "Audio device disconnected" : "No input device is open");
            deviceName.getStyleClass().add(s.lost() ? "text-danger" : "text-warn");
            channel.setText(s.lost() ? "Waiting for the device to return." : error == null || error.isEmpty() ? "The audio engine is stopped. Select your interface."
                    : error);
        }
        Fx.setShown(openSettings, needsSetup);
        if (engine.isAvailable()) {
            if (s.running()) {
                sampleRate.setText(String.format(Locale.ROOT, "%.1f kHz", s.sampleRate() / 1000.0));
                buffer.setText(String.format(Locale.ROOT, "%d / %.1f ms", s.bufferFrames(), s.bufferMs()));
                engineState.setText(s.dropouts() > 0 ? "RUNNING · " + s.dropouts() + " XRUN" : "RUNNING");
                engineState.getStyleClass().add(s.dropouts() > 0 ? "text-warn" : "text-ok");
            } else {
                sampleRate.setText("--");
                buffer.setText("--");
                engineState.setText(s.lost() ? "DISCONNECTED" : "STOPPED");
                engineState.getStyleClass().add(s.lost() ? "text-danger" : "text-warn");
            }
        }
    }

    private static String backend(AudioStatus s) {
        return switch (s.backend()) {
            case "asio" -> "ASIO";
            case "dsound" -> "DirectSound";
            default -> s.exclusive() ? (s.sharedOutput() ? "WASAPI exclusive in, shared out" : "WASAPI exclusive") : "WASAPI shared";
        };
    }

    private static Label value(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("status-value");
        return l;
    }

    private static Node item(String caption, Label value) {
        Label c = new Label(caption);
        c.getStyleClass().add("status-label");
        c.setMinWidth(74);
        HBox row = new HBox(6, c, value);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private static Region divider() {
        Region r = new Region();
        r.getStyleClass().add("divider-v");
        r.setMinHeight(44);
        r.setMaxHeight(60);
        return r;
    }
}
