package com.bybobylab.ui.recording;

import com.bybobylab.audio.AudioTypes.AudioStatus;
import com.bybobylab.export.ExportService;
import com.bybobylab.projects.Project;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.timeline.SessionBuilder;
import com.bybobylab.timeline.Timeline;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.RadioButton;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * The export dialog: mixdown of the whole project, the loop region or the time selection to WAV and / or MP3,
 * rendered offline by the engine through the same mixer that plays the session. Shows progress, can be
 * cancelled, and offers the folder afterwards.
 */
final class ExportPanel extends VBox {
    private final StudioUi ui;
    private final Runnable close;
    private final Label summary = Controls.caption("");
    private final ToggleGroup rangeGroup = new ToggleGroup();
    private final RadioButton whole = new RadioButton(), loop = new RadioButton(), selection = new RadioButton();
    private final CheckBox wav = new CheckBox("WAV"), mp3 = new CheckBox("MP3");
    private final ComboBox<String> depth = new ComboBox<>(), rate = new ComboBox<>(), bitrate = new ComboBox<>();
    private final Map<String, Integer> depths = new LinkedHashMap<>(), rates = new LinkedHashMap<>(), bitrates = new LinkedHashMap<>();
    private final TextField name = new TextField();
    private final Label folderLabel = Controls.caption("");
    private final ProgressBar progress = new ProgressBar(0);
    private final Label status = new Label("");
    private final Button export = Controls.primaryButton("Export", Icons.EXPORT), cancel = new Button("Close"), openFolder = Controls.button("Open folder", Icons.FOLDER_OPEN);
    private Path folder;
    private boolean running;

    ExportPanel(StudioUi ui, Runnable close) {
        this.ui = ui;
        this.close = close;
        getStyleClass().addAll("panel", "rec-dialog");
        setSpacing(12);
        setMaxSize(560, USE_PREF_SIZE);

        for (RadioButton r : new RadioButton[] {whole, loop, selection}) r.setToggleGroup(rangeGroup);
        depths.put("16-bit PCM", 16);
        depths.put("24-bit PCM", 24);
        depths.put("32-bit float", 32);
        depth.getItems().setAll(depths.keySet());
        depth.setValue("24-bit PCM");
        for (int k : ExportService.MP3_BITRATES) bitrates.put(k + " kbps", k);
        bitrate.getItems().setAll(bitrates.keySet());
        wav.setSelected(true);
        wav.setMinWidth(64);
        mp3.setMinWidth(64);
        depth.disableProperty().bind(wav.selectedProperty().not());
        rate.disableProperty().bind(wav.selectedProperty().not());
        bitrate.disableProperty().bind(mp3.selectedProperty().not());
        bitrate.valueProperty().addListener((o, a, v) -> { if (v != null) ui.settings.put(SettingKeys.EXPORT_MP3_KBPS, bitrates.get(v)); });

        HBox.setHgrow(name, Priority.ALWAYS);
        Button choose = new Button("Folder...");
        choose.setOnAction(e -> Dialogs.chooseDirectory(ui.window(), "Export to", folder).ifPresent(p -> {
            folder = p;
            folderLabel.setText(p.toString());
        }));
        progress.setMaxWidth(Double.MAX_VALUE);
        status.setWrapText(true);
        status.getStyleClass().add("caption");
        openFolder.setDisable(true);
        openFolder.setOnAction(e -> { if (folder != null) ui.showInExplorer(lastFile != null ? lastFile : folder); });
        export.setOnAction(e -> start());
        cancel.setOnAction(e -> {
            if (running) {
                ui.export.cancel();
                status.setText("Cancelling...");
            } else {
                close.run();
            }
        });
        HBox buttons = new HBox(8, openFolder, Controls.spacer(), cancel, export);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        getChildren().addAll(Controls.title("Export mixdown"), summary,
                Controls.heading("Range"), whole, loop, selection,
                Controls.heading("Format"), Controls.row(10, wav, depth, rate), Controls.row(10, mp3, bitrate,
                        Controls.caption("MP3 is encoded from the mixdown (44.1 or 48 kHz stereo).")),
                Controls.heading("Destination"), Controls.row(8, new Label("Name"), name, choose), folderLabel,
                progress, status, buttons);
        ui.clock.whileShowing(this, () -> { if (running) progress.setProgress(ui.export.progress()); });
    }

    private Path lastFile;

    /** Fills the dialog from the project as it is now; called each time it is opened. */
    void prepare() {
        Timeline tl = ui.timeline();
        if (tl == null) return;
        Project p = tl.project();
        AudioStatus device = ui.clock.statusProperty().get();
        String deviceRate = device.running() && device.sampleRate() > 0 ? String.format(Locale.ROOT, "Device rate (%s kHz)", trim(device.sampleRate() / 1000.0)) : "Device rate";
        String chosen = rate.getValue();
        rates.clear();
        rates.put(deviceRate, 0);
        rates.put("44.1 kHz", 44100);
        rates.put("48 kHz", 48000);
        rate.getItems().setAll(rates.keySet());
        rate.setValue(chosen != null && rates.containsKey(chosen) ? chosen : deviceRate);
        int kbps = ui.settings.getInt(SettingKeys.EXPORT_MP3_KBPS, 192);
        bitrate.setValue(bitrates.containsKey(kbps + " kbps") ? kbps + " kbps" : "192 kbps");

        summary.setText(p.name + "  -  " + p.tracks.size() + " track(s), " + Fx.timeMillis(p.length()) + ". The mix is rendered offline exactly as it plays: faders, pan, mute / solo, "
                + "clip gains and fades, insert effects and the output limiter.");
        whole.setText("Whole project  (0:00.000 - " + Fx.timeMillis(p.length()) + ", plus effect tails)");
        loop.setText(p.loop.valid() ? "Loop region  (" + Fx.timeMillis(p.loop.start) + " - " + Fx.timeMillis(p.loop.end) + ")" : "Loop region  (none set)");
        loop.setDisable(!p.loop.valid());
        boolean range = tl.selection().hasRange();
        selection.setText(range ? "Time selection  (" + Fx.timeMillis(tl.selection().rangeStart()) + " - " + Fx.timeMillis(tl.selection().rangeEnd()) + ")" : "Time selection  (none)");
        selection.setDisable(!range);
        if (rangeGroup.getSelectedToggle() == null || ((RadioButton) rangeGroup.getSelectedToggle()).isDisable()) whole.setSelected(true);
        if (range && !running) selection.setSelected(true);
        if (!running) {
            name.setText(p.name);
            folder = p.exportsDir();
            folderLabel.setText(folder.toString());
            progress.setProgress(0);
            status.setText(ui.engine.isAvailable() ? "" : "The audio engine is not available, so nothing can be rendered: " + ui.engine.unavailableReason());
            openFolder.setDisable(true);
        }
    }

    private static String trim(double v) { return v == Math.rint(v) ? Long.toString((long) v) : String.format(Locale.ROOT, "%.1f", v); }

    private void start() {
        Timeline tl = ui.timeline();
        if (tl == null || running) return;
        Project p = tl.project();
        if (!wav.isSelected() && !mp3.isSelected()) {
            status.setText("Choose WAV, MP3 or both.");
            return;
        }
        double from = 0, to = 0;
        String suffix = "";
        if (loop.isSelected()) {
            from = p.loop.start;
            to = p.loop.end;
            suffix = " (loop)";
        } else if (selection.isSelected()) {
            from = tl.selection().rangeStart();
            to = tl.selection().rangeEnd();
            suffix = " (selection)";
        } else if (p.length() <= 0) {
            status.setText("The project is empty: there is nothing to export.");
            return;
        }
        String base = (name.getText().isBlank() ? p.name : name.getText().trim()) + suffix;
        Path target = folder == null ? p.exportsDir() : folder;
        Path wavFile = wav.isSelected() ? ExportService.uniqueTarget(target, base, "wav") : null;
        Path mp3File = mp3.isSelected() ? ExportService.uniqueTarget(target, base, "mp3") : null;
        ExportService.Request request = new ExportService.Request(SessionBuilder.json(p, ui.engine.description()), wavFile, mp3File, depths.get(depth.getValue()),
                rates.getOrDefault(rate.getValue(), 0), bitrates.getOrDefault(bitrate.getValue(), 192), from, to);
        setRunning(true);
        status.setText("Rendering...");
        Fx.then(ui.context.executors().onIo(() -> ui.export.export(request)), result -> {
            setRunning(false);
            if (result.ok()) {
                progress.setProgress(1);
                lastFile = result.wav() != null ? result.wav() : result.mp3();
                status.setText("Exported " + Fx.timeMillis(result.seconds()) + " to " + (result.wav() != null ? result.wav().getFileName() : "")
                        + (result.wav() != null && result.mp3() != null ? " and " : "") + (result.mp3() != null ? result.mp3().getFileName() : "")
                        + (result.warnings().isBlank() ? "" : "\nNote: " + result.warnings()));
                openFolder.setDisable(false);
                ui.shell().toast("Export finished", Shell.ToastKind.SUCCESS);
            } else {
                progress.setProgress(0);
                lastFile = result.wav();
                openFolder.setDisable(result.wav() == null);
                status.setText(result.error());
            }
        }, error -> {
            setRunning(false);
            status.setText("The export failed: " + StudioUi.message(error));
        });
    }

    private void setRunning(boolean now) {
        running = now;
        export.setDisable(now);
        cancel.setText(now ? "Cancel" : "Close");
        for (javafx.scene.Node n : new javafx.scene.Node[] {whole, loop, selection, wav, mp3, name}) n.setDisable(now);
        if (!now) prepareDisabledStates();
    }

    private void prepareDisabledStates() {
        Timeline tl = ui.timeline();
        if (tl == null) return;
        loop.setDisable(!tl.project().loop.valid());
        selection.setDisable(!tl.selection().hasRange());
    }

    boolean running() { return running; }
}
