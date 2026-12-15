package com.bybobylab.ui.guitar;

import com.bybobylab.audio.EngineDescription.EffectDesc;
import com.bybobylab.audio.Meters;
import com.bybobylab.guitar.RigSummary;
import com.bybobylab.guitar.RigTarget;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.presets.ImpulseResponseStore;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.UiClock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.css.PseudoClass;
import javafx.geometry.Bounds;
import javafx.geometry.Point2D;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Polygon;

/**
 * The virtual pedalboard: the whole signal path drawn left to right -
 * INPUT &rarr; pedals in front of the amplifier &rarr; AMP &rarr; CAB &rarr; pedals after it &rarr; OUTPUT -
 * with a cable between every two stations.
 *
 * <p>Pedals are added through the {@link PedalBrowser}, removed, switched, moved with their arrow buttons
 * or dragged to another place (also across the amplifier). The view works on any {@link RigTarget}; with
 * a live target and a {@link UiClock} the signal LEDs follow the engine's per-slot activity meters.
 */
final class PedalboardView extends VBox implements PedalView.Host {
    /** Selection values for the two stations that are not pedals. */
    static final String AMP = "@amp", CABINET = "@cab";
    private static final PseudoClass SELECTED = PseudoClass.getPseudoClass("selected");
    private static final PseudoClass BYPASSED = PseudoClass.getPseudoClass("bypassed");
    /** A speaker in a box. */
    static final String ICON_CABINET = "M4 2h16a1 1 0 0 1 1 1v18a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V3a1 1 0 0 1 1-1zm8 6a5.5 5.5 0 1 0 0 11 5.5 5.5 0 0 0 0-11z"
            + "m0 3.5a2 2 0 1 1 0 4 2 2 0 0 1 0-4zM12 4a1.5 1.5 0 1 0 0 3 1.5 1.5 0 0 0 0-3z";
    /** A jack plug. */
    static final String ICON_JACK = "M10 2h4v5h1v4h-1v2.2a3 3 0 0 1-1 2.2V22h-2v-6.6a3 3 0 0 1-1-2.2V11H9V7h1z";

    private final RigTarget target;
    private final UiClock clock;
    private final ObjectProperty<String> selection;
    private final PedalBrowser browser;
    private final Consumer<String> notify;

    private final Label summary = Controls.caption("");
    private final HBox preRow = new HBox(), postRow = new HBox();
    private final Station inJack, outJack, ampNode, cabNode;
    private final HBox row = new HBox();
    private final Region marker = new Region();
    private final Pane overlay = new Pane(marker);
    private final StackPane surface = new StackPane(row, overlay);
    private final ScrollPane scroll = new ScrollPane(surface);
    private final AtomicBoolean syncQueued = new AtomicBoolean();
    private Map<String, PedalView> views = new LinkedHashMap<>();
    /** Engine slot index of every pedal shown (see RigModel.engineSlotOf), for the activity meters. */
    private Map<String, Integer> slots = Map.of();
    private String signature = null;
    private String reveal;
    private double inLevel, outLevel, ampLevel;

    /**
     * @param clock     source of the activity meters, or null (then no signal LEDs move)
     * @param selection shared selection: a pedal id, {@link #AMP}, {@link #CABINET} or null
     * @param notify    receives short messages for the user ("the board is full")
     */
    PedalboardView(RigTarget target, UiClock clock, ObjectProperty<String> selection, PedalBrowser browser, Consumer<String> notify) {
        this.target = target;
        this.clock = clock;
        this.selection = selection;
        this.browser = browser;
        this.notify = notify;
        inJack = new Station("INPUT", ICON_JACK, "Guitar input after the input gain", null);
        outJack = new Station("OUTPUT", Icons.VOLUME, "Processed guitar: to the monitor mix and the recorder", null);
        ampNode = new Station("AMP", Icons.AMP, "Amplifier - click to select it", AMP);
        cabNode = new Station("CAB", ICON_CABINET, "Cabinet and microphone - click to select it", CABINET);
        getStyleClass().addAll("panel", "pedalboard");
        setSpacing(6);

        Button add = Controls.primaryButton("Add pedal", Icons.PLUS);
        add.setOnAction(e -> openBrowser(PedalBrowser.Placement.AUTO));
        add.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);  // the hint beside it shortens instead
        Label hint = Controls.caption("Drag a pedal to move it  ·  right-click for more");
        hint.getStyleClass().add("faint");
        HBox header = new HBox(10, Controls.heading("Pedalboard"), summary, Controls.spacer(), hint, add);
        header.setAlignment(Pos.CENTER_LEFT);

        row.getStyleClass().add("board-row");
        row.setAlignment(Pos.CENTER);
        row.getChildren().addAll(inJack, cable(), section("BEFORE THE AMPLIFIER", preRow), cable(), ampNode, cable(), cabNode, cable(),
                section("AFTER THE CABINET", postRow), cable(), outJack);
        marker.getStyleClass().add("drop-marker");
        marker.setManaged(false);
        marker.setVisible(false);
        overlay.setMouseTransparent(true);
        overlay.setPickOnBounds(false);
        surface.getStyleClass().add("board-surface");
        surface.setMinWidth(Region.USE_PREF_SIZE);
        surface.setOnMouseClicked(e -> {
            if (e.getTarget() == surface || e.getTarget() == row) selection.set(null);  // a click on the empty board clears the selection
        });
        scroll.setFitToWidth(true);
        scroll.setFitToHeight(true);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("board-scroll");
        // the board never squeezes its pedals: it is as tall as they are (plus the scroll bar) and scrolls sideways
        surface.heightProperty().addListener((o, was, is) -> fitHeight());
        surface.needsLayoutProperty().addListener((o, was, needs) -> {
            if (!needs) fitHeight();
        });
        // a wheel turn over the board itself (not over a control, which uses it) pans the board
        scroll.setOnScroll(e -> {
            double range = surface.getWidth() - scroll.getViewportBounds().getWidth();
            if (range <= 0 || e.getDeltaY() == 0) return;
            scroll.setHvalue(Math.max(0, Math.min(1, scroll.getHvalue() - e.getDeltaY() * 1.5 / range)));
            e.consume();
        });
        VBox.setVgrow(scroll, Priority.ALWAYS);
        getChildren().addAll(header, scroll);

        selection.addListener((o, was, is) -> showSelection());
        Runnable unsubscribe = target.addChangeListener(this::requestSync);
        sceneProperty().addListener((o, was, is) -> {
            if (is != null) sync();  // back on screen: catch up with whatever changed meanwhile
        });
        if (clock != null && target.isLive()) clock.whileShowing(this, this::meters);
        getProperties().put("unsubscribe", unsubscribe);
        sync();
    }

    /** Stops following the target (for views that are thrown away, like the editor dialog's). */
    void dispose() {
        if (getProperties().remove("unsubscribe") instanceof Runnable r) r.run();
    }

    void openBrowser(PedalBrowser.Placement placement) {
        browser.open(placement, (effect, where) -> {
            String id = switch (where) {
                case BEFORE_AMP -> target.addPedal(effect.type(), false, -1);
                case AFTER_CAB -> target.addPedal(effect.type(), true, -1);
                default -> target.addPedal(effect.type());
            };
            if (id == null) {
                notify.accept("The board is full: the engine runs at most " + target.description().maxSlots() + " pedals.");
            } else {
                reveal = id;
                selection.set(id);
                sync();
            }
        }, target.supportsPlugins() ? this::addPlugin : null);
    }

    /** Puts a VST3 plugin on the board (in front of the amplifier unless asked otherwise) and opens its window. */
    private void addPlugin(com.bybobylab.audio.AudioTypes.PluginInfo plugin, PedalBrowser.Placement where, boolean replaceAmpAndCab) {
        RigModel.PluginRef ref = new RigModel.PluginRef();
        ref.path = plugin.path();
        ref.classId = plugin.classId();
        ref.name = plugin.name();
        ref.vendor = plugin.vendor();
        String id = target.addPluginPedal(ref, where == PedalBrowser.Placement.AFTER_CAB, -1);
        if (id == null) {
            notify.accept("The board is full: the engine runs at most " + target.description().maxSlots() + " pedals.");
            return;
        }
        if (replaceAmpAndCab) {
            RigModel rig = target.rig();
            if (rig.amp.enabled || rig.cab.enabled) {
                if (rig.amp.enabled) target.setAmpEnabled(false);
                if (rig.cab.enabled) target.editCabinet(null, c -> c.enabled = false);
                notify.accept(plugin.name() + " brings its own amplifier and cabinet, so Byboby-lab's are switched off. Click AMP or CAB on the board to "
                        + "switch them on again.");
            }
        }
        reveal = id;
        selection.set(id);
        sync();
        target.openPluginWindow(id);
    }

    private void fitHeight() {
        double wanted = Math.ceil(surface.prefHeight(-1)) + 14;
        if (Math.abs(scroll.getMinHeight() - wanted) > 0.5) scroll.setMinHeight(wanted);
    }

    /** Scrolls to the output end of the board. */
    void scrollToEnd() { scroll.setHvalue(scroll.getHmax()); }

    // ------------------------------------------------------------------ following the rig
    private void requestSync() {
        if (Platform.isFxApplicationThread()) {
            sync();
        } else if (syncQueued.compareAndSet(false, true)) {
            Platform.runLater(() -> {
                syncQueued.set(false);
                sync();
            });
        }
    }

    private void sync() {
        RigModel rig = target.rig();
        StringBuilder sb = new StringBuilder();
        for (RigModel.Pedal p : rig.pedals) sb.append(p.id).append(p.post ? '+' : '-').append(p.type).append('|');
        if (!sb.toString().equals(signature)) {
            signature = sb.toString();
            rebuild(rig);
        }
        int on = 0, pre = 0;
        for (RigModel.Pedal p : rig.pedals) {
            PedalView view = views.get(p.id);
            if (view != null) view.update(p);
            if (p.enabled) on++;
            if (!p.post) pre++;
        }
        int total = rig.pedals.size();
        summary.setText(total == 0 ? "No pedals - the guitar goes straight into the amplifier"
                : total + (total == 1 ? " pedal" : " pedals") + "  ·  " + on + " on  ·  " + pre + " before the amp, " + (total - pre) + " after");
        ampNode.show(RigSummary.ampName(rig, target.description()), rig.amp.enabled);
        cabNode.show(rig.cab.irPath.isEmpty() ? RigSummary.cabModel(rig, target.description()).map(m -> m.name()).orElse(rig.cab.model)
                : "IR " + ImpulseResponseStore.displayName(rig.cab.irPath), rig.cab.enabled);
        showSelection();
        if (reveal != null) {
            Node node = views.get(reveal);
            reveal = null;
            if (node != null) Platform.runLater(() -> scrollTo(node));
        }
    }

    private void rebuild(RigModel rig) {
        for (PedalView view : views.values()) view.cancelDrag();
        Map<String, PedalView> next = new LinkedHashMap<>();
        Map<String, Integer> engineSlots = new LinkedHashMap<>();
        preRow.getChildren().clear();
        postRow.getChildren().clear();
        for (RigModel.Pedal p : rig.pedals) {
            EffectDesc effect = target.description().effect(p.type).orElse(null);
            if (effect == null) continue;
            PedalView view = views.get(p.id);
            if (view == null) view = new PedalView(this, target, effect, p);
            next.put(p.id, view);
            engineSlots.put(p.id, target.engineSlotOf(p.id));
            HBox section = p.post ? postRow : preRow;
            if (!section.getChildren().isEmpty()) section.getChildren().add(cable());
            section.getChildren().add(view);
        }
        views = next;
        slots = engineSlots;
        finishSection(preRow, PedalBrowser.Placement.BEFORE_AMP, "Add a pedal in front of the amplifier");
        finishSection(postRow, PedalBrowser.Placement.AFTER_CAB, "Add a pedal after amplifier and cabinet");
    }

    private void finishSection(HBox section, PedalBrowser.Placement placement, String tooltip) {
        boolean empty = section.getChildren().isEmpty();
        Button add = new Button(empty ? "ADD" : "");
        add.setGraphic(Icons.of(Icons.PLUS, 14));
        add.getStyleClass().add("add-tile");
        if (empty) add.getStyleClass().add("empty");
        add.setFocusTraversable(false);
        add.setTooltip(new Tooltip(tooltip));
        add.setOnAction(e -> openBrowser(placement));
        if (!empty) {
            Region gap = new Region();
            gap.setMinWidth(8);
            section.getChildren().add(gap);
        }
        section.getChildren().add(add);
    }

    private void showSelection() {
        String selected = selection.get();
        for (PedalView view : views.values()) view.setSelected(view.pedalId().equals(selected));
        ampNode.pseudoClassStateChanged(SELECTED, AMP.equals(selected));
        cabNode.pseudoClassStateChanged(SELECTED, CABINET.equals(selected));
    }

    private void meters() {
        for (Map.Entry<String, Integer> slot : slots.entrySet()) {
            PedalView view = views.get(slot.getKey());
            if (view != null && slot.getValue() >= 0) view.setActivity(clock.meter(Meters.SLOT_ACTIVITY + slot.getValue()));
        }
        inLevel = Led.brightness(clock.meter(Meters.INPUT_PEAK), inLevel);
        ampLevel = Led.brightness(clock.meter(Meters.AMP_ACTIVITY), ampLevel);
        outLevel = Led.brightness(Math.max(clock.meter(Meters.GUITAR_L), clock.meter(Meters.GUITAR_R)), outLevel);
        inJack.signal.setLevel(inLevel);
        ampNode.signal.setLevel(ampLevel);
        outJack.signal.setLevel(outLevel);
    }

    private void scrollTo(Node node) {
        double content = surface.getWidth(), viewport = scroll.getViewportBounds().getWidth();
        if (content <= viewport || node.getScene() == null) return;
        Bounds b = node.localToScene(node.getBoundsInLocal());
        double x = b.getMinX() - surface.localToScene(0, 0).getX();
        scroll.setHvalue(Math.max(0, Math.min(1, (x + b.getWidth() / 2 - viewport / 2) / (content - viewport))));
    }

    // ------------------------------------------------------------------ PedalView.Host
    @Override
    public void select(String pedalId) { selection.set(pedalId); }

    @Override
    public void step(String pedalId, int direction) {
        RigModel rig = target.rig();
        RigModel.Pedal pedal = rig.pedals.stream().filter(p -> p.id.equals(pedalId)).findFirst().orElse(null);
        if (pedal == null) return;
        List<RigModel.Pedal> section = rig.pedals.stream().filter(p -> p.post == pedal.post).toList();
        int index = section.indexOf(pedal);
        if (direction < 0) {
            if (index > 0) target.movePedal(pedalId, pedal.post, index - 1);
            else if (pedal.post) target.movePedal(pedalId, false, -1);      // first after the cabinet -> last before the amplifier
        } else {
            if (index < section.size() - 1) target.movePedal(pedalId, pedal.post, index + 1);
            else if (!pedal.post) target.movePedal(pedalId, true, 0);       // last before the amplifier -> first after the cabinet
        }
        reveal = pedalId;
        sync();
    }

    @Override
    public void toOtherSection(String pedalId) {
        PedalView view = views.get(pedalId);
        if (view == null) return;
        if (view.isPost()) target.movePedal(pedalId, false, -1);
        else target.movePedal(pedalId, true, 0);
        reveal = pedalId;
        sync();
    }

    @Override
    public void remove(String pedalId) {
        if (pedalId.equals(selection.get())) selection.set(null);
        target.removePedal(pedalId);
    }

    @Override
    public void duplicate(String pedalId) {
        String copy = target.duplicatePedal(pedalId);
        if (copy == null) {
            notify.accept("The board is full: the engine runs at most " + target.description().maxSlots() + " pedals.");
            return;
        }
        reveal = copy;
        selection.set(copy);
        sync();
    }

    /** Where a dragged pedal would land. */
    private record Drop(boolean post, int index, double markerSceneX) {}

    private Drop dropAt(PedalView dragged, double sceneX) {
        boolean post = sceneX > (sceneBounds(ampNode).getMaxX() + sceneBounds(cabNode).getMinX()) / 2;
        List<PedalView> section = new ArrayList<>();
        for (PedalView view : views.values()) if (view != dragged && view.isPost() == post) section.add(view);
        int index = 0;
        for (PedalView view : section) if (sceneX > sceneBounds(view).getCenterX()) index++;
        double x;
        if (index < section.size()) x = sceneBounds(section.get(index)).getMinX() - 10;
        else if (!section.isEmpty()) x = sceneBounds(section.get(section.size() - 1)).getMaxX() + 6;
        else x = sceneBounds(post ? postRow : preRow).getMinX() + 4;
        return new Drop(post, index, x);
    }

    private static Bounds sceneBounds(Node node) { return node.localToScene(node.getLayoutBounds()); }

    @Override
    public void dragMoved(PedalView pedal, double sceneX) {
        Drop drop = dropAt(pedal, sceneX);
        Bounds rowBounds = sceneBounds(preRow);
        Point2D at = overlay.sceneToLocal(drop.markerSceneX(), rowBounds.getMinY());
        marker.resizeRelocate(at.getX(), at.getY(), 4, Math.max(40, pedal.getHeight()));
        marker.setVisible(true);
        Bounds viewport = scroll.localToScene(scroll.getLayoutBounds());
        if (sceneX > viewport.getMaxX() - 48) scroll.setHvalue(Math.min(scroll.getHmax(), scroll.getHvalue() + 0.02));
        else if (sceneX < viewport.getMinX() + 48) scroll.setHvalue(Math.max(scroll.getHmin(), scroll.getHvalue() - 0.02));
    }

    @Override
    public void dragFinished(PedalView pedal, double sceneX, boolean commit) {
        marker.setVisible(false);
        if (!commit) return;
        Drop drop = dropAt(pedal, sceneX);
        target.movePedal(pedal.pedalId(), drop.post(), drop.index());
    }

    // ------------------------------------------------------------------ pieces of the board
    private static Node section(String title, HBox pedals) {
        Label label = new Label(title);
        label.getStyleClass().add("section-label");
        pedals.setAlignment(Pos.CENTER_LEFT);
        pedals.getStyleClass().add("section-pedals");
        VBox box = new VBox(4, label, pedals);
        box.getStyleClass().add("board-section");
        VBox.setVgrow(pedals, Priority.ALWAYS);
        return box;
    }

    /** A patch cable with an arrow head showing the direction of the signal. */
    private static Node cable() {
        Region line = new Region();
        line.getStyleClass().add("cable-line");
        Polygon head = new Polygon(0, 0, 6, 4, 0, 8);
        head.getStyleClass().add("cable-head");
        HBox cable = new HBox(line, head);
        cable.setAlignment(Pos.CENTER);
        cable.getStyleClass().add("cable");
        cable.setMinWidth(Region.USE_PREF_SIZE);
        return cable;
    }

    /** A fixed point of the signal path: the input and output jacks, the amplifier and the cabinet. */
    private final class Station extends VBox {
        private final Led power = new Led("cyan", 9), signal = new Led("green", 7);
        private final Label name = new Label();

        Station(String caption, String icon, String tooltip, String selectionValue) {
            getStyleClass().add("station");
            setAlignment(Pos.CENTER);
            setSpacing(5);
            Label title = new Label(caption);
            title.getStyleClass().add("station-caption");
            name.getStyleClass().add("station-name");
            name.setWrapText(true);
            name.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
            name.setAlignment(Pos.CENTER);
            Node graphic = Icons.of(icon, 22);
            HBox leds = new HBox(5, power, signal);
            leds.setAlignment(Pos.CENTER);
            boolean selectable = selectionValue != null;
            power.setVisible(selectable);
            power.setManaged(selectable);
            signal.setVisible(clock != null && target.isLive() && !CABINET.equals(selectionValue));
            signal.setManaged(signal.isVisible());
            getChildren().addAll(leds, graphic, title);
            if (selectable) {
                getChildren().add(name);
                getStyleClass().add("selectable");
                setOnMouseClicked(e -> selection.set(selectionValue));
            }
            Tooltip.install(this, new Tooltip(tooltip));
        }

        void show(String text, boolean enabled) {
            name.setText(text);
            power.setOn(enabled);
            pseudoClassStateChanged(BYPASSED, !enabled);
        }
    }
}
