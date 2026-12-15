package com.bybobylab.ui.guitar;

import com.bybobylab.amplifier.AmpCatalog;
import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.FileProbe;
import com.bybobylab.audio.EngineDescription.CabModelDesc;
import com.bybobylab.guitar.RigTarget;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.presets.ImpulseResponseStore;
import com.bybobylab.presets.PresetException;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.controls.Knob;
import com.bybobylab.ui.controls.Theme;
import com.bybobylab.ui.util.Fx;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;
import javafx.beans.property.ObjectProperty;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.RadialGradient;
import javafx.scene.paint.Stop;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;
import javafx.stage.Window;
import javafx.util.StringConverter;

/**
 * The cabinet section: on / off, the built-in cabinet models with their speaker configuration, the
 * microphone (type, position on the cone, distance), the output level, and user impulse responses.
 *
 * <p>Loading an impulse response copies the file into Byboby-lab's own folder first, so the rig stores a path
 * that stays valid. While an impulse response is active the built-in model and the microphone controls
 * do not apply (the engine ignores them) and are replaced by the name of the file and a way back.
 */
final class CabinetPanel extends VBox {
    private static final PseudoClass SELECTED = PseudoClass.getPseudoClass("selected");
    private static final PseudoClass OFF = PseudoClass.getPseudoClass("off");

    /**
     * What the panel needs from its surroundings.
     *
     * @param window  owner for the file chooser
     * @param store   where impulse responses are kept
     * @param engine  used to check that a chosen file is readable audio (skipped when the engine is unavailable)
     * @param io      executor for the file copy
     * @param message receives feedback for the user; the flag is true for errors
     * @param problem why the engine could not load the current impulse response, or ""
     */
    record Services(Supplier<Window> window, ImpulseResponseStore store, AudioEngine engine, ExecutorService io,
                    java.util.function.BiConsumer<String, Boolean> message, Supplier<String> problem) {}

    private final RigTarget target;
    private final Services services;
    private final ToggleButton power = Controls.ledToggle("CAB");
    private final Label name = new Label();
    private final ComboBox<CabModelDesc> model = new ComboBox<>();
    private final Label modelSummary = Controls.caption("");
    private final ComboBox<String> microphone = new ComboBox<>();
    private final Knob position, distance, level;
    private final Canvas picture = new Canvas(94, 84);
    private final VBox builtIn, impulse;
    private final Label irName = new Label(), irDetail = Controls.caption("");
    private final Label note = Controls.caption(AmpCatalog.IR_FORMATS);
    private final MenuButton stored = new MenuButton();
    private Path lastDirectory;
    private String shownKey;
    private boolean updating;

    CabinetPanel(RigTarget target, ObjectProperty<String> selection, Services services) {
        this.target = target;
        this.services = services;
        getStyleClass().addAll("panel", "cab-panel");
        setSpacing(6);

        power.setTooltip(new Tooltip("Cabinet on / off. Off is the raw amplifier signal - harsh on its own, right for an external IR loader."));
        power.selectedProperty().addListener((o, was, on) -> {
            if (!updating) target.editCabinet(null, c -> c.enabled = on);
        });
        name.getStyleClass().add("cab-name");
        name.setMinWidth(0);
        Button load = Controls.button("Load impulse response...", Icons.FOLDER_OPEN);
        load.setTooltip(new Tooltip("Use your own cabinet impulse response instead of a built-in cabinet"));
        load.setOnAction(e -> chooseImpulseResponse());
        stored.setGraphic(Icons.of(Icons.QUEUE, 14));
        stored.setTooltip(new Tooltip("Impulse responses loaded earlier (kept in Byboby-lab's impulse response folder)"));
        power.getStyleClass().add("cab-power");
        stored.setFocusTraversable(false);
        stored.setOnShowing(e -> fillStored());
        fillStored();
        for (javafx.scene.layout.Region fixed : new javafx.scene.layout.Region[] {power, load, stored}) fixed.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        HBox top = new HBox(8, power, name, Controls.spacer(), load, stored);
        top.setAlignment(Pos.CENTER_LEFT);

        // built-in cabinets
        model.getItems().addAll(target.description().cabinet().models());
        model.setMaxWidth(Double.MAX_VALUE);
        model.setConverter(new StringConverter<>() {
            @Override public String toString(CabModelDesc m) { return m == null ? "" : m.name(); }

            @Override public CabModelDesc fromString(String s) { return null; }
        });
        model.valueProperty().addListener((o, was, m) -> {
            if (!updating && m != null) target.editCabinet(null, c -> c.model = m.id());
        });
        microphone.getItems().addAll(target.description().cabinet().microphones());
        microphone.setMaxWidth(Double.MAX_VALUE);
        microphone.setConverter(new StringConverter<>() {
            @Override public String toString(String mic) { return mic == null ? "" : mic + " mic"; }

            @Override public String fromString(String s) { return null; }
        });
        microphone.valueProperty().addListener((o, was, mic) -> {
            if (!updating && mic != null) target.editCabinet(null, c -> c.micType = mic);
        });
        modelSummary.setWrapText(false);
        modelSummary.setMinWidth(0);
        builtIn = new VBox(5, model, microphone, modelSummary);
        builtIn.setFillWidth(true);
        builtIn.setMinWidth(0);

        // user impulse response
        Label irHeading = Controls.heading("Impulse response");
        irName.getStyleClass().add("ir-name");
        irName.setMinWidth(0);
        Button back = Controls.button("Built-in cabinets", Icons.CHEVRON_LEFT);
        back.setOnAction(e -> target.editCabinet(null, c -> c.irPath = ""));
        impulse = new VBox(4, irHeading, irName, irDetail, back);
        HBox.setHgrow(builtIn, Priority.ALWAYS);
        HBox.setHgrow(impulse, Priority.ALWAYS);

        position = new Knob("POSITION", 0, 1, 0.3, 36).format(v -> v <= 0.04 ? "centre" : v >= 0.96 ? "edge" : String.format(Locale.ROOT, "%.0f %%", v * 100))
                .tooltip(AmpCatalog.MIC_POSITION_HELP);
        position.setOnUserChange(v -> target.editCabinet("micPosition", c -> c.micPosition = (float) v));
        distance = new Knob("DISTANCE", 0, 1, 0.2, 36).format(v -> String.format(Locale.ROOT, "%.0f cm", AmpCatalog.micDistanceCm(v)))
                .tooltip(AmpCatalog.MIC_DISTANCE_HELP);
        distance.setOnUserChange(v -> target.editCabinet("micDistance", c -> c.micDistance = (float) v));
        level = new Knob("LEVEL", -24, 12, 0, 36).unit("dB").decimals(1).tooltip(AmpCatalog.CAB_LEVEL_HELP);
        level.setOnUserChange(v -> target.editCabinet("level", c -> c.levelDb = (float) v));
        HBox knobs = new HBox(5, position, distance, level);
        knobs.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        knobs.setAlignment(Pos.CENTER);

        HBox body = new HBox(10, picture, builtIn, impulse, knobs);
        body.setAlignment(Pos.CENTER_LEFT);
        body.getStyleClass().add("cab-body");
        note.setWrapText(true);
        note.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        getChildren().addAll(top, body, note);

        addEventFilter(MouseEvent.MOUSE_PRESSED, e -> selection.set(PedalboardView.CABINET));
        selection.addListener((o, was, is) -> pseudoClassStateChanged(SELECTED, PedalboardView.CABINET.equals(is)));
        Runnable unsubscribe = target.addChangeListener(() -> Fx.run(this::update));
        getProperties().put("unsubscribe", unsubscribe);
        update();
    }

    void dispose() {
        if (getProperties().remove("unsubscribe") instanceof Runnable r) r.run();
    }

    private void update() {
        RigModel.Cabinet cab = target.rig().cab;
        // rig changes arrive for every knob move anywhere on the board; only repaint when the cabinet is concerned
        String key = cab.enabled + "|" + cab.model + "|" + cab.irPath + "|" + cab.micType + "|" + cab.micPosition + "|" + cab.micDistance + "|" + cab.levelDb
                + "|" + services.problem().get();
        if (key.equals(shownKey)) return;
        shownKey = key;
        boolean ir = !cab.irPath.isEmpty();
        CabModelDesc desc = target.description().cabinet().models().stream().filter(m -> m.id().equals(cab.model)).findFirst().orElse(null);
        updating = true;
        try {
            power.setSelected(cab.enabled);
            pseudoClassStateChanged(OFF, !cab.enabled);
            Fx.setShown(builtIn, !ir);
            Fx.setShown(impulse, ir);
            model.setValue(desc);
            modelSummary.setText(desc == null ? "" : desc.summary());
            microphone.setValue(cab.micType);
            microphone.setTooltip(new Tooltip(AmpCatalog.microphoneHelp(cab.micType)));
            model.setTooltip(new Tooltip(desc == null ? "" : desc.summary()));
            position.setValue(cab.micPosition);
            distance.setValue(cab.micDistance);
            level.setValue(cab.levelDb);
            position.setDisable(ir);
            distance.setDisable(ir);
            name.setText(ir ? "User IR" : desc == null ? cab.model : desc.name());
            String problem = ir ? services.problem().get() : "";
            if (ir) {
                irName.setText(ImpulseResponseStore.displayName(cab.irPath));
                boolean missing = !exists(cab.irPath);
                irDetail.setText(missing ? "The file is missing: " + cab.irPath : "Microphone controls do not apply.");
                if (problem.isEmpty() && missing) problem = "the file no longer exists";
            }
            note.getStyleClass().removeAll("text-danger");
            if (problem.isEmpty()) {
                note.setText(AmpCatalog.IR_FORMATS);
            } else {
                note.setText("This impulse response could not be loaded (" + problem + "). The engine keeps using a built-in cabinet sound.");
                note.getStyleClass().add("text-danger");
            }
        } finally {
            updating = false;
        }
        draw(cab, desc);
    }

    private static boolean exists(String path) {
        try {
            return Files.isRegularFile(Path.of(path));
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ impulse responses
    private void fillStored() {
        List<Path> files = services.store().list();
        stored.getItems().clear();
        // Files in subfolders of the store (an IR library: cabinet \ microphone \ file) go into matching submenus.
        java.util.Map<String, Menu> menus = new java.util.HashMap<>();
        for (Path file : files) {
            MenuItem item = new MenuItem(ImpulseResponseStore.displayName(file.toString()));
            item.setMnemonicParsing(false);
            item.setOnAction(e -> target.editCabinet(null, c -> {
                c.irPath = file.toString();
                c.enabled = true;
            }));
            javafx.collections.ObservableList<MenuItem> parent = stored.getItems();
            String key = "";
            for (String folder : services.store().folders(file)) {
                key = key + "\\" + folder;
                Menu menu = menus.get(key);
                if (menu == null) {
                    menu = new Menu(folder);
                    menu.setMnemonicParsing(false);
                    menus.put(key, menu);
                    parent.add(menu);
                }
                parent = menu.getItems();
            }
            parent.add(item);
        }
        if (files.isEmpty()) {
            MenuItem none = new MenuItem("No impulse responses loaded yet");
            none.setDisable(true);
            stored.getItems().add(none);
        }
    }

    private void chooseImpulseResponse() {
        Dialogs.openFile(services.window().get(), "Load impulse response", lastDirectory, Dialogs.IR_FILES).ifPresent(file -> {
            lastDirectory = file.getParent();
            loadImpulseResponse(file);
        });
    }

    /** Checks, copies and activates an impulse response file. The work runs on the I/O executor. */
    void loadImpulseResponse(Path file) {
        record Loaded(Path stored, FileProbe probe) {}
        CompletableFuture<Loaded> job = new CompletableFuture<>();
        services.io().execute(() -> {
            try {
                FileProbe probe = null;
                if (services.engine() != null && services.engine().isAvailable()) {
                    probe = services.engine().probe(file);
                    if (!probe.ok()) {
                        throw new PresetException("\"" + file.getFileName() + "\" cannot be read as audio" + (probe.error().isEmpty() ? "." : ": " + probe.error()));
                    }
                }
                job.complete(new Loaded(services.store().importFile(file), probe));
            } catch (Exception e) {
                job.completeExceptionally(e);
            }
        });
        Fx.then(job, loaded -> {
            target.editCabinet(null, c -> {
                c.irPath = loaded.stored().toString();
                c.enabled = true;
            });
            String details = "";
            if (loaded.probe() != null) {
                FileProbe p = loaded.probe();
                details = String.format(Locale.ROOT, " (%.1f kHz, %s, %.2f s%s)", p.sampleRate() / 1000.0, p.channels() == 1 ? "mono" : p.channels() + " channels mixed to mono",
                        p.seconds(), p.seconds() > 0.5 ? " - the first 0.5 s are used" : "");
            }
            services.message().accept("Impulse response loaded: " + ImpulseResponseStore.displayName(loaded.stored().toString()) + details, false);
        }, error -> services.message().accept(error instanceof PresetException ? error.getMessage()
                : "The impulse response could not be loaded: " + error.getMessage(), true));
    }

    // ------------------------------------------------------------------ picture
    /** Draws the front of the cabinet with the microphone where the controls put it. */
    private void draw(RigModel.Cabinet cab, CabModelDesc desc) {
        double w = picture.getWidth(), h = picture.getHeight();
        GraphicsContext g = picture.getGraphicsContext2D();
        g.clearRect(0, 0, w, h);
        g.setGlobalAlpha(cab.enabled ? 1.0 : 0.4);
        g.setFill(new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE, new Stop(0, Color.web("#2b323d")), new Stop(1, Color.web("#12161c"))));
        g.fillRoundRect(0.5, 0.5, w - 1, h - 1, 9, 9);
        g.setStroke(Theme.METAL_HI);
        g.setLineWidth(1);
        g.strokeRoundRect(0.5, 0.5, w - 1, h - 1, 9, 9);
        g.setFill(Theme.BG0);
        g.fillRoundRect(6, 6, w - 12, h - 12, 5, 5);
        g.setStroke(Color.color(1, 1, 1, 0.045));                       // grille cloth
        for (double x = 8; x < w - 6; x += 3) g.strokeLine(x, 7, x, h - 7);

        if (!cab.irPath.isEmpty()) {
            g.setStroke(Theme.CYAN);
            g.setLineWidth(1.6);
            double mid = h / 2, x0 = 14;
            g.setStroke(Theme.LINE);
            g.strokeLine(x0, mid, w - 12, mid);
            g.setStroke(Theme.CYAN);
            for (int i = 0; i < 28; i++) {                              // a decaying impulse
                double x = x0 + i * 3.1, a = (h / 2 - 12) * Math.exp(-i / 6.5) * (i % 2 == 0 ? 1 : -0.7);
                g.strokeLine(x, mid, x, mid - a);
            }
            label(g, "IR", w - 22, 20, Theme.CYAN);
            g.setGlobalAlpha(1.0);
            return;
        }
        int[] layout = AmpCatalog.speakerLayout(desc == null ? "" : desc.speakers());
        double areaX = 9, areaY = 9, areaW = w - 18, areaH = h - 18;
        if (layout[0] == 0) {                                           // the acoustic body filter: a sound hole and strings
            double cx = w / 2, cy = h / 2, r = 22;
            g.setStroke(Theme.TEXT_FAINT);
            g.setLineWidth(1);
            for (double ring = r + 3; ring <= r + 9; ring += 3) g.strokeOval(cx - ring, cy - ring, ring * 2, ring * 2);
            g.setFill(Color.web("#020304"));
            g.fillOval(cx - r, cy - r, r * 2, r * 2);
            g.setStroke(Theme.TEXT_DIM);
            for (int s = -2; s <= 3; s++) g.strokeLine(areaX + 2, cy + s * 4 - 2, areaX + areaW - 2, cy + s * 4 - 2);
            label(g, "BODY", w / 2, h - 12, Theme.TEXT_DIM);
            g.setGlobalAlpha(1.0);
            return;
        }
        int columns = layout[0], rows = layout[1];
        double cellW = areaW / columns, cellH = areaH / rows, radius = Math.min(cellW, cellH) / 2 - 2.5;
        double micX = 0, micY = 0, micRadius = 0;
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                double cx = areaX + cellW * (column + 0.5), cy = areaY + cellH * (row + 0.5);
                g.setFill(new RadialGradient(0, 0, cx, cy, radius, false, CycleMethod.NO_CYCLE, new Stop(0, Color.web("#1d232c")), new Stop(0.75, Color.web("#262d38")),
                        new Stop(1, Color.web("#3a4452"))));
                g.fillOval(cx - radius, cy - radius, radius * 2, radius * 2);
                g.setStroke(Color.web("#0a0d11"));
                g.strokeOval(cx - radius * 0.72, cy - radius * 0.72, radius * 1.44, radius * 1.44);
                g.setFill(Color.web("#0d1014"));
                g.fillOval(cx - radius * 0.3, cy - radius * 0.3, radius * 0.6, radius * 0.6);     // dust cap
                if (row == 0 && column == 0) {
                    micX = cx + radius * 0.92 * cab.micPosition;
                    micY = cy;
                    micRadius = radius;
                }
            }
        }
        // the microphone: moves from the dust cap to the edge with POSITION, shrinks as it backs away with DISTANCE
        double size = 4.6 - 2.2 * cab.micDistance;
        Color mic = switch (cab.micType) {
            case "Condenser" -> Theme.OK;
            case "Ribbon" -> Theme.WARN;
            default -> Theme.CYAN;
        };
        g.setFill(mic.deriveColor(0, 1, 1, 0.22));
        double halo = size + 3 + 5 * cab.micDistance;
        g.fillOval(micX - halo, micY - halo, halo * 2, halo * 2);
        g.setFill(mic);
        g.fillOval(micX - size, micY - size, size * 2, size * 2);
        g.setStroke(Theme.BG0);
        g.strokeOval(micX - size, micY - size, size * 2, size * 2);
        if (micRadius > 0 && desc != null) label(g, desc.speakers(), w - 20, h - 11, Theme.TEXT_DIM);
        g.setGlobalAlpha(1.0);
    }

    private static void label(GraphicsContext g, String text, double x, double y, Color colour) {
        g.setFont(Font.font(Theme.FONT_UI, FontWeight.BOLD, 9));
        g.setTextAlign(TextAlignment.CENTER);
        g.setFill(Color.color(0, 0, 0, 0.75));
        double width = text.length() * 5.6 + 6;
        g.fillRoundRect(x - width / 2, y - 9, width, 12, 4, 4);
        g.setFill(colour);
        g.fillText(text, x, y);
    }
}
