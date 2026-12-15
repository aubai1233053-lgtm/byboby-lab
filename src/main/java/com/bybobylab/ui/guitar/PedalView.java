package com.bybobylab.ui.guitar;

import com.bybobylab.audio.EngineDescription.EffectDesc;
import com.bybobylab.audio.EngineDescription.ParamDesc;
import com.bybobylab.effects.EffectCatalog;
import com.bybobylab.guitar.RigTarget;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.controls.Knob;
import com.bybobylab.ui.controls.ParamControl;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;

/**
 * One pedal on the board: an enclosure in the effect's colour with a control plate holding a working
 * control for every parameter the engine describes, a state LED, a signal LED, a footswitch and the
 * buttons that move it along the signal chain.
 *
 * <p>Controls are built from the {@link EffectDesc} with {@link ParamControl}. Two layouts are special:
 * an effect whose parameters are numbered bands (the parametric EQ) gets one column per band, and the
 * wah's "position" parameter is a rocker pedal ({@link WahRocker}) instead of a knob.
 */
final class PedalView extends VBox {
    private static final PseudoClass SELECTED = PseudoClass.getPseudoClass("selected");
    private static final PseudoClass BYPASSED = PseudoClass.getPseudoClass("bypassed");
    private static final PseudoClass DRAGGING = PseudoClass.getPseudoClass("dragging");
    private static final Pattern BAND = Pattern.compile("band(\\d+)_\\w+");
    /** Two opposite arrows: move to the other side of the amplifier. */
    static final String ICON_SWAP = "M6.99 11 3 15l3.99 4v-3H14v-2H6.99zM21 9l-3.99-4v3H10v2h7.01v3z";
    private static final double CELL = 56, BAND_CELL = 52;

    /** What a pedal asks of the board it sits on. */
    interface Host {
        void select(String pedalId);

        /** Moves the pedal one place towards the input (-1) or the output (+1), crossing the amplifier if needed. */
        void step(String pedalId, int direction);

        /** Moves the pedal to the other side of the amplifier. */
        void toOtherSection(String pedalId);

        void remove(String pedalId);

        void duplicate(String pedalId);

        /** The pedal is being dragged; {@code sceneX} is the pointer position. */
        void dragMoved(PedalView pedal, double sceneX);

        /** The drag ended; {@code commit} is false when it was abandoned. */
        void dragFinished(PedalView pedal, double sceneX, boolean commit);
    }

    private final Host host;
    private final RigTarget target;
    private final EffectDesc effect;
    private final String pedalId;
    private final Map<String, ParamControl> controls = new LinkedHashMap<>();
    private WahRocker rocker;
    private String rockerParam;
    private final Led power = new Led("cyan", 11), signal = new Led("green", 7);
    private final Button swap = tool(ICON_SWAP, "");
    private final Color accent;
    private final boolean plugin;
    /** Under the OPEN button of a plugin pedal: where its controls are, or that its plugin is not running. */
    private final Label pluginHint = new Label();
    private boolean enabled = true, post, dragging;
    private double pressSceneX, activity;

    PedalView(Host host, RigTarget target, EffectDesc effect, RigModel.Pedal pedal) {
        this.host = host;
        this.target = target;
        this.effect = effect;
        this.pedalId = pedal.id;
        Color colour = colour(effect);
        this.accent = colour.interpolate(Color.WHITE, 0.3);
        double luminance = 0.2126 * colour.getRed() + 0.7152 * colour.getGreen() + 0.0722 * colour.getBlue();
        setStyle("-pedal-color: " + web(colour) + "; -pedal-ink: " + (luminance > 0.5 ? "#0b0e12" : "#f6f9fc") + ";");
        getStyleClass().add("pedal");
        setAlignment(Pos.TOP_CENTER);

        this.plugin = pedal.hostsPlugin();
        Label name = new Label(pedal.displayName(target.description()).toUpperCase(Locale.ROOT));
        name.getStyleClass().add("pedal-name");
        name.setMinWidth(0);
        Button remove = tool(Icons.CLOSE, "Remove this pedal from the board");
        remove.setOnAction(e -> host.remove(pedalId));
        signal.setVisible(target.isLive());
        Tooltip.install(signal, new Tooltip("Signal arriving at this pedal"));
        Tooltip.install(power, new Tooltip("Lit while the pedal is on"));
        HBox header = new HBox(5, power, name, Controls.spacer(), signal, remove);
        header.getStyleClass().add("pedal-header");
        header.setAlignment(Pos.CENTER_LEFT);

        Node plate = plugin ? pluginPlate(pedal)
                : BAND.matcher(effect.params().isEmpty() ? "" : effect.params().get(0).id()).matches() && allBands() ? bandPlate(pedal) : genericPlate(pedal);
        StackPane plateHolder = new StackPane(plate);
        plateHolder.getStyleClass().add("pedal-plate");
        VBox.setVgrow(plateHolder, javafx.scene.layout.Priority.ALWAYS);  // every pedal on the board is as tall as the tallest: footswitches line up

        Button left = tool(Icons.CHEVRON_LEFT, "Move towards the input");
        left.setOnAction(e -> host.step(pedalId, -1));
        Button right = tool(Icons.CHEVRON_RIGHT, "Move towards the output");
        right.setOnAction(e -> host.step(pedalId, 1));
        swap.setOnAction(e -> host.toOtherSection(pedalId));
        Button more = tool(Icons.MORE, "More actions");
        more.setOnAction(e -> menu().show(more, Side.TOP, 0, 0));
        Button footswitch = new Button();
        footswitch.getStyleClass().add("footswitch");
        footswitch.setFocusTraversable(false);
        footswitch.setTooltip(new Tooltip("Switch " + effect.name() + " on / off"));
        footswitch.setOnAction(e -> target.setPedalEnabled(pedalId, !enabled));
        HBox footer = new HBox(1, left, more, Controls.spacer(), footswitch, Controls.spacer(), swap, right);
        footer.setAlignment(Pos.CENTER);
        footer.getStyleClass().add("pedal-footer");

        getChildren().addAll(header, plateHolder, footer);
        Tooltip.install(name, new Tooltip(plugin ? pedal.displayName(target.description()) + " - a VST3 plugin" + (pedal.plugin == null ? "" : " (" + pedal.plugin.path + ")")
                + "\nDouble-click to open its window. Drag the pedal to reorder it."
                : effect.name() + " - " + effect.summary() + "\nDrag the pedal to reorder it."));
        if (plugin) {
            addEventHandler(MouseEvent.MOUSE_CLICKED, e -> {
                if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2 && !dragging) target.openPluginWindow(pedalId);
            });
        }

        // selection on any press (also on a knob); dragging only from the enclosure itself
        addEventFilter(MouseEvent.MOUSE_PRESSED, e -> host.select(pedalId));
        setOnMousePressed(e -> {
            pressSceneX = e.getSceneX();
            dragging = false;
        });
        setOnMouseDragged(e -> {
            if (e.getButton() != MouseButton.PRIMARY) return;
            if (!dragging && Math.abs(e.getSceneX() - pressSceneX) > 8) {
                dragging = true;
                pseudoClassStateChanged(DRAGGING, true);
                setViewOrder(-1);
            }
            if (dragging) {
                setTranslateX(e.getSceneX() - pressSceneX);
                host.dragMoved(this, e.getSceneX());
            }
        });
        setOnMouseReleased(e -> {
            if (!dragging) return;
            endDrag();
            host.dragFinished(this, e.getSceneX(), true);
        });
        setOnContextMenuRequested(e -> {
            menu().show(this, e.getScreenX(), e.getScreenY());
            e.consume();
        });
        update(pedal);
    }

    String pedalId() { return pedalId; }

    EffectDesc effect() { return effect; }

    boolean isPost() { return post; }

    boolean isDragging() { return dragging; }

    /** Drops an unfinished drag (the board was rebuilt underneath it). */
    void cancelDrag() {
        if (!dragging) return;
        endDrag();
        host.dragFinished(this, 0, false);
    }

    private void endDrag() {
        dragging = false;
        pseudoClassStateChanged(DRAGGING, false);
        setViewOrder(0);
        setTranslateX(0);
    }

    void setSelected(boolean selected) { pseudoClassStateChanged(SELECTED, selected); }

    /** Shows the pedal's current state; never notifies the target. */
    void update(RigModel.Pedal pedal) {
        enabled = pedal.enabled;
        post = pedal.post;
        power.setOn(enabled);
        pseudoClassStateChanged(BYPASSED, !enabled);
        String swapHint = post ? "Move in front of the amplifier" : "Move after the cabinet";
        if (swap.getTooltip() == null || !swapHint.equals(swap.getTooltip().getText())) swap.setTooltip(new Tooltip(swapHint));
        if (plugin && target.isLive()) {
            String problem = target.pluginProblem(pedalId);
            pluginHint.setText(problem.isEmpty() ? "controls in its window" : "NOT RUNNING - see inspector");
            pluginHint.getStyleClass().remove("text-danger");
            if (!problem.isEmpty()) pluginHint.getStyleClass().add("text-danger");
            Tooltip tip = problem.isEmpty() ? null : new Tooltip(problem);
            if (tip != null) tip.setWrapText(true);
            pluginHint.setTooltip(tip);
        }
        for (Map.Entry<String, ParamControl> c : controls.entrySet()) {
            Float v = pedal.params.get(c.getKey());
            if (v != null) c.getValue().setValue(v);
        }
        if (rocker != null) {
            Float v = pedal.params.get(rockerParam);
            if (v != null) rocker.setValue(v);
        }
    }

    /** Feeds the signal LED with the peak arriving at the pedal (linear, as the engine meters it). */
    void setActivity(float linearPeak) {
        activity = Led.brightness(linearPeak, activity);
        signal.setLevel(activity);
    }

    // ------------------------------------------------------------------ control plate
    private boolean allBands() { return effect.params().stream().allMatch(p -> BAND.matcher(p.id()).matches()); }

    private ParamControl control(ParamDesc param, RigModel.Pedal pedal, double knobSize, String label) {
        float value = pedal.params.getOrDefault(param.id(), param.def());
        ParamControl control = new ParamControl(param, value, v -> target.setPedalParam(pedalId, param.id(), v), accent, knobSize);
        controls.put(param.id(), control);
        String help = EffectCatalog.paramHelp(effect.type(), param.id());
        String tip = param.name() + "  (" + EffectCatalog.range(param) + ")" + (help.isEmpty() ? "" : "\n" + help);
        if (control.node() instanceof Knob knob) {
            if (knob.lookup(".knob-title") instanceof Label title) title.setText(label.toUpperCase(Locale.ROOT));
            knob.tooltip(tip + "\nDrag up / down, Shift for fine, double-click for the default.");
        } else {
            Tooltip.install(control.node(), new Tooltip(tip));
        }
        return control;
    }

    /** Knobs in centred rows, switches and selectors in a row below, the wah rocker at the bottom. */
    private Node genericPlate(RigModel.Pedal pedal) {
        List<ParamDesc> knobs = new ArrayList<>(), extras = new ArrayList<>();
        ParamDesc rockerDesc = null;
        for (ParamDesc p : effect.params()) {
            if (effect.type().equals("wah") && p.id().equals("position")) rockerDesc = p;
            else if (p.isToggle() || p.isChoice()) extras.add(p);
            else knobs.add(p);
        }
        boolean lowerRow = !extras.isEmpty() || rockerDesc != null;
        int maxRows = lowerRow ? 2 : 3;
        int columns = Math.max(2, (int) Math.ceil(knobs.size() / (double) maxRows));
        int rows = (int) Math.ceil(knobs.size() / (double) columns);
        double size = rows >= 3 || rockerDesc != null ? 28 : rows == 2 ? (lowerRow ? 32 : 38) : 40;

        VBox plate = new VBox(rows >= 3 ? 1 : 3);
        plate.setAlignment(Pos.CENTER);
        for (int r = 0; r < rows; r++) {
            HBox row = new HBox();
            row.setAlignment(Pos.CENTER);
            for (int i = r * columns; i < Math.min(knobs.size(), (r + 1) * columns); i++) {
                ParamDesc p = knobs.get(i);
                row.getChildren().add(cell(control(p, pedal, size, EffectCatalog.shortLabel(p)).node(), CELL));
            }
            plate.getChildren().add(row);
        }
        if (!extras.isEmpty()) {
            HBox row = new HBox(6);
            row.setAlignment(Pos.BOTTOM_CENTER);
            for (ParamDesc p : extras) row.getChildren().add(control(p, pedal, size, p.name()).node());
            plate.getChildren().add(row);
        }
        if (rockerDesc != null) {
            ParamDesc p = rockerDesc;
            rockerParam = p.id();
            rocker = new WahRocker(p, pedal.params.getOrDefault(p.id(), p.def()), v -> target.setPedalParam(pedalId, p.id(), v), accent);
            plate.getChildren().add(rocker);
        }
        plate.setMinWidth(columns * CELL);
        return plate;
    }

    /** A VST3 plugin: its maker and a button for its own window, where all its controls are. */
    private Node pluginPlate(RigModel.Pedal pedal) {
        String vendor = pedal.plugin == null || pedal.plugin.vendor.isBlank() ? "VST3 plugin" : pedal.plugin.vendor;
        Label maker = new Label(vendor.toUpperCase(Locale.ROOT));
        maker.getStyleClass().add("pedal-plugin-vendor");
        Button open = new Button("OPEN");
        open.getStyleClass().add("pedal-plugin-open");
        open.setFocusTraversable(false);
        open.setDisable(!target.isLive());
        open.setTooltip(new Tooltip(target.isLive() ? "Open the plugin's own window - all its controls are there" : "Plugins play only in the live guitar rig"));
        open.setOnAction(e -> target.openPluginWindow(pedalId));
        Label hint = pluginHint;
        hint.setText(target.isLive() ? "controls in its window" : "live rig only");
        hint.getStyleClass().addAll("caption", "faint");
        VBox plate = new VBox(6, maker, open, hint);
        plate.setAlignment(Pos.CENTER);
        plate.setMinWidth(2 * CELL + 8);
        return plate;
    }

    /** One column per numbered band: its switch on top, its knobs below (the parametric EQ's 16 controls). */
    private Node bandPlate(RigModel.Pedal pedal) {
        Map<Integer, List<ParamDesc>> bands = new TreeMap<>();
        for (ParamDesc p : effect.params()) {
            Matcher m = BAND.matcher(p.id());
            if (m.matches()) bands.computeIfAbsent(Integer.parseInt(m.group(1)), k -> new ArrayList<>()).add(p);
        }
        HBox plate = new HBox();
        plate.setAlignment(Pos.CENTER);
        for (Map.Entry<Integer, List<ParamDesc>> band : bands.entrySet()) {
            VBox column = new VBox(2);
            column.setAlignment(Pos.TOP_CENTER);
            column.getStyleClass().add("pedal-band");
            for (ParamDesc p : band.getValue()) if (p.isToggle()) column.getChildren().add(cell(control(p, pedal, 24, p.name()).node(), BAND_CELL));
            for (ParamDesc p : band.getValue()) {
                if (p.isToggle()) continue;
                String label = p.name().replaceAll("\\s*" + band.getKey() + "$", "");  // "Freq 1" -> "Freq": the column says which band
                column.getChildren().add(cell(control(p, pedal, 24, label).node(), BAND_CELL));
            }
            plate.getChildren().add(column);
        }
        return plate;
    }

    private static Node cell(Node content, double width) {
        StackPane cell = new StackPane(content);
        cell.setMinWidth(width);
        cell.setPrefWidth(width);
        cell.setMaxWidth(width);
        return cell;
    }

    // ------------------------------------------------------------------ helpers
    private ContextMenu menu() {
        MenuItem toggle = new MenuItem(enabled ? "Switch off (bypass)" : "Switch on");
        toggle.setOnAction(e -> target.setPedalEnabled(pedalId, !enabled));
        MenuItem move = new MenuItem(post ? "Move in front of the amplifier" : "Move after the cabinet");
        move.setOnAction(e -> host.toOtherSection(pedalId));
        MenuItem duplicate = new MenuItem("Duplicate");
        duplicate.setOnAction(e -> host.duplicate(pedalId));
        MenuItem reset = new MenuItem("Reset controls to their defaults");
        reset.setOnAction(e -> target.resetPedal(pedalId));
        MenuItem remove = new MenuItem("Remove from the board");
        remove.setOnAction(e -> host.remove(pedalId));
        if (plugin) {
            MenuItem open = new MenuItem("Open the plugin window");
            open.setDisable(!target.isLive());
            open.setOnAction(e -> target.openPluginWindow(pedalId));
            return new ContextMenu(open, new SeparatorMenuItem(), toggle, move, duplicate, new SeparatorMenuItem(), remove);
        }
        return new ContextMenu(toggle, move, duplicate, reset, new SeparatorMenuItem(), remove);
    }

    private static Button tool(String icon, String tooltip) {
        Button b = new Button();
        b.setGraphic(Icons.of(icon, 11));
        b.getStyleClass().addAll("icon-button", "pedal-tool");
        b.setFocusTraversable(false);
        if (!tooltip.isEmpty()) b.setTooltip(new Tooltip(tooltip));
        return b;
    }

    /** The effect's colour from the engine description; a neutral metal when it is missing or unreadable. */
    static Color colour(EffectDesc effect) {
        try {
            return Color.web(effect.color());
        } catch (RuntimeException e) {
            return Color.web("#4a5462");
        }
    }

    static String web(Color c) {
        return String.format(Locale.ROOT, "#%02x%02x%02x", Math.round(c.getRed() * 255), Math.round(c.getGreen() * 255), Math.round(c.getBlue() * 255));
    }
}
