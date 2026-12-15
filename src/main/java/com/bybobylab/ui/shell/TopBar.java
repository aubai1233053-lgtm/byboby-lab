package com.bybobylab.ui.shell;

import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.audio.Meters;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.UiClock;
import java.util.Locale;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * Top bar: Byboby-lab branding, the active workspace, and the live state of the audio engine - device,
 * sample rate, buffer size, engine status and CPU load - exactly as the engine reports them.
 */
final class TopBar extends HBox {
    private final Label workspace = new Label("MUSIC");
    private final Region deviceDot = new Region();
    private final Label deviceName = new Label("No audio device");
    private final Label deviceDetail = new Label("");
    private final Label sampleRate = value("--");
    private final Label buffer = value("--");
    private final Label engineState = value("STOPPED");
    private final Label cpu = value("0%");
    private final AudioDeviceService devices;

    TopBar(UiClock clock, AudioDeviceService devices, boolean engineAvailable, Runnable openAudioSettings, Runnable openSettings) {
        this.devices = devices;
        getStyleClass().add("top-bar");

        Region mark = new Region();
        mark.getStyleClass().add("brand-mark");
        mark.setMinSize(16, 16);
        mark.setMaxSize(16, 16);
        mark.setRotate(45);
        Label brand = new Label("Byboby-lab");
        brand.getStyleClass().add("brand");
        workspace.getStyleClass().add("workspace-name");
        HBox brandBox = new HBox(10, mark, brand, divider(), workspace);
        brandBox.setAlignment(Pos.CENTER_LEFT);

        deviceDot.getStyleClass().add("status-dot");
        deviceName.getStyleClass().add("status-value");
        deviceDetail.getStyleClass().add("status-label");
        VBox deviceText = new VBox(0, deviceName, deviceDetail);
        HBox deviceChip = new HBox(deviceDot, deviceText);
        deviceChip.getStyleClass().add("device-chip");
        deviceChip.setOnMouseClicked(e -> openAudioSettings.run());
        Tooltip.install(deviceChip, new Tooltip("Audio device - click to open the audio settings"));

        Button settings = Controls.iconButton(Icons.SETTINGS, "Settings", 18);
        settings.setOnAction(e -> openSettings.run());

        getChildren().addAll(brandBox, Controls.spacer(), deviceChip, item("SAMPLE RATE", sampleRate), item("BUFFER", buffer), item("ENGINE", engineState),
                item("CPU", cpu), settings);

        clock.statusProperty().addListener((obs, old, status) -> showStatus(status, clock.lastErrorProperty().get(), engineAvailable));
        clock.lastErrorProperty().addListener((obs, old, error) -> showStatus(clock.statusProperty().get(), error, engineAvailable));
        showStatus(clock.statusProperty().get(), clock.lastErrorProperty().get(), engineAvailable);
        clock.whileShowing(this, () -> {
            if (clock.frame() % 10 != 0) return;  // three times a second is plenty for a CPU readout
            float load = clock.meter(Meters.CPU_LOAD);
            cpu.setText(String.format(Locale.ROOT, "%d%%", Math.round(load * 100)));
            cpu.getStyleClass().removeAll("text-warn", "text-danger");
            if (load > 0.85f) cpu.getStyleClass().add("text-danger");
            else if (load > 0.6f) cpu.getStyleClass().add("text-warn");
        });
    }

    void setWorkspace(String title) { workspace.setText(title); }

    private void showStatus(AudioStatus s, String error, boolean engineAvailable) {
        deviceDot.getStyleClass().removeAll("ok", "warn", "danger");
        engineState.getStyleClass().removeAll("text-ok", "text-warn", "text-danger");
        if (!engineAvailable) {
            deviceName.setText("Audio engine unavailable");
            deviceDetail.setText("NATIVE LIBRARY NOT LOADED");
            deviceDot.getStyleClass().add("danger");
            engineState.setText("OFFLINE");
            engineState.getStyleClass().add("text-danger");
            sampleRate.setText("--");
            buffer.setText("--");
            return;
        }
        if (s.running()) {
            boolean fallback = devices.fallbackActive();
            String name = s.hasInput() && !s.inputName().equals(s.outputName()) ? s.inputName() + "  /  " + s.outputName() : s.outputName();
            deviceName.setText(name.isEmpty() ? "Audio device" : name);
            String mode = switch (s.backend()) {
                case "asio" -> "ASIO";
                case "dsound" -> "DIRECTSOUND";
                default -> s.exclusive() ? (s.sharedOutput() ? "WASAPI EXCL. IN / SHARED OUT" : "WASAPI EXCLUSIVE") : "WASAPI SHARED";
            };
            deviceDetail.setText(mode + (s.hasInput() ? "  •  " + s.inputChannels() + " IN / " + s.outputChannels() + " OUT" : "  •  OUTPUT ONLY")
                    + (fallback ? "  •  TEMPORARY" : ""));
            deviceDot.getStyleClass().add(fallback || !s.hasInput() ? "warn" : "ok");
            sampleRate.setText(String.format(Locale.ROOT, "%.1f kHz", s.sampleRate() / 1000.0));
            buffer.setText(String.format(Locale.ROOT, "%d / %.1f ms", s.bufferFrames(), s.bufferMs()));
            engineState.setText(s.dropouts() > 0 ? "RUNNING • " + s.dropouts() + " XRUN" : "RUNNING");
            engineState.getStyleClass().add(s.dropouts() > 0 ? "text-warn" : "text-ok");
        } else {
            String wanted = devices.wantedOutputName().isEmpty() ? devices.wantedInputName() : devices.wantedOutputName();
            deviceName.setText(s.lost() ? "Device disconnected" : (wanted.isEmpty() ? "No audio device" : wanted + " - not available"));
            deviceDetail.setText(error == null || error.isEmpty() ? (s.lost() ? "WAITING FOR THE DEVICE" : "CLICK TO CONFIGURE") : "CLICK FOR DETAILS");
            deviceDot.getStyleClass().add(s.lost() || !(error == null || error.isEmpty()) ? "danger" : "warn");
            sampleRate.setText("--");
            buffer.setText("--");
            engineState.setText(s.lost() ? "DISCONNECTED" : "STOPPED");
            engineState.getStyleClass().add(s.lost() ? "text-danger" : "text-warn");
        }
    }

    private static Label value(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("status-value");
        return l;
    }

    private static Node item(String caption, Label value) {
        Label c = new Label(caption);
        c.getStyleClass().add("status-label");
        VBox box = new VBox(0, c, value);
        box.setAlignment(Pos.CENTER_LEFT);
        box.setMinWidth(Region.USE_PREF_SIZE);
        return box;
    }

    private static Region divider() {
        Region r = new Region();
        r.getStyleClass().add("divider-v");
        r.setMinHeight(18);
        r.setMaxHeight(18);
        return r;
    }
}
