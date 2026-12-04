package com.bybobylab.ui.guitar;

import com.bybobylab.guitar.RigService;
import com.bybobylab.guitar.RigService.Slot;
import com.bybobylab.presets.Preset;
import com.bybobylab.presets.PresetService;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javafx.geometry.Pos;
import javafx.geometry.Side;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * The bar above the pedalboard: the current preset with its modified marker, previous / next, save and
 * save as, the A/B compare switch with copy, and undo / redo.
 */
final class PresetBar extends HBox {
    /** Curved arrows for undo and redo. */
    static final String ICON_UNDO = "M12.5 8c-2.65 0-5.05.99-6.9 2.6L2 7v9h9l-3.62-3.62A7.47 7.47 0 0 1 12.5 10.5c3.54 0 6.55 2.31 7.6 5.5l2.37-.78C21.08 11.03 17.15 8 12.5 8z";
    static final String ICON_REDO = "M18.4 10.6A10.46 10.46 0 0 0 11.5 8c-4.65 0-8.58 3.03-9.96 7.22L3.9 16a8 8 0 0 1 7.6-5.5c1.95 0 3.73.72 5.12 1.88L13 16h9V7z";

    private final RigService rig;
    private final PresetService presets;
    private final Shell shell;
    private final Runnable browse;

    private final Button nameButton = new Button();
    private final Label nameLabel = new Label(), modifiedDot = new Label("●");
    private final Label kind = Controls.chip("", "");
    private final Label category = Controls.chip("", "accent");
    private final Button save = Controls.button("Save", Icons.SAVE);
    private final ToggleButton slotA = new ToggleButton("A"), slotB = new ToggleButton("B");
    private final Button copy = new Button();
    private final Button undo = Controls.iconButton(ICON_UNDO, "Undo the last rig edit"), redo = Controls.iconButton(ICON_REDO, "Redo");
    private final Label compare = new Label("COMPARE");
    private final HBox ab = new HBox(slotA, slotB);
    private final HBox abBox = new HBox(6, compare, ab, copy);

    /** The width the preset name keeps for as long as something less important can still give way. */
    private static final double NAME_COMFORT = 220;
    private boolean roomForChips = true, hasCategory;
    private double compareWidth, chipsWidth;

    /** @param browse opens the PRESETS workspace */
    PresetBar(RigService rig, PresetService presets, Shell shell, Runnable browse) {
        this.rig = rig;
        this.presets = presets;
        this.shell = shell;
        this.browse = browse;
        getStyleClass().addAll("panel", "preset-bar");
        setAlignment(Pos.CENTER_LEFT);
        setSpacing(8);

        Button previous = Controls.iconButton(Icons.CHEVRON_LEFT, "Previous preset", 18);
        previous.setOnAction(e -> rig.previousPreset());
        Button next = Controls.iconButton(Icons.CHEVRON_RIGHT, "Next preset", 18);
        next.setOnAction(e -> rig.nextPreset());

        nameLabel.getStyleClass().add("preset-name");
        modifiedDot.getStyleClass().add("preset-modified");
        modifiedDot.setTooltip(new Tooltip("The rig has changes that are not saved in the preset"));
        Label caption = new Label("PRESET");
        caption.getStyleClass().add("status-label");
        HBox nameRow = new HBox(7, nameLabel, modifiedDot, Icons.of(Icons.CHEVRON_DOWN, 13));
        nameRow.setAlignment(Pos.CENTER_LEFT);
        VBox nameBox = new VBox(0, caption, nameRow);
        nameButton.setGraphic(nameBox);
        nameButton.getStyleClass().add("preset-display");
        nameButton.setFocusTraversable(false);
        nameButton.setTooltip(new Tooltip("Choose a preset"));
        nameButton.setOnAction(e -> presetMenu().show(nameButton, Side.BOTTOM, 0, 2));
        nameButton.setMinWidth(104);
        nameButton.setPrefWidth(300);
        nameButton.setMaxWidth(380);
        HBox.setHgrow(nameButton, Priority.SOMETIMES);

        save.setOnAction(e -> PresetDialogs.save(rig, presets, shell));
        Button saveAs = Controls.button("Save as...", null);
        saveAs.setTooltip(new Tooltip("Store the rig as a new preset of your own"));
        saveAs.setOnAction(e -> PresetDialogs.saveAs(rig, presets, shell));

        for (ToggleButton b : new ToggleButton[] {slotA, slotB}) {
            b.setFocusTraversable(false);
            b.getStyleClass().add("ab-button");
        }
        slotA.setOnAction(e -> pick(Slot.A));
        slotB.setOnAction(e -> pick(Slot.B));
        ab.getStyleClass().add("segmented");
        copy.getStyleClass().add("ab-copy");
        copy.setFocusTraversable(false);
        copy.setOnAction(e -> {
            Slot from = rig.activeSlot();
            rig.copySlot(from, from.other());
            shell.toast("Rig " + from + " copied to " + from.other(), Shell.ToastKind.INFO);
        });
        compare.getStyleClass().add("status-label");
        abBox.setAlignment(Pos.CENTER);

        undo.setOnAction(e -> rig.undo());
        redo.setOnAction(e -> rig.redo());

        getChildren().addAll(previous, nameButton, next, kind, category, Controls.spacer(), save, saveAs, divider(), abBox, divider(), undo, redo);
        // The labels of the buttons are never cut short; fit() decides what a narrow bar leaves out instead.
        for (Region r : new Region[] {kind, category, save, saveAs, compare, copy, ab, abBox}) {
            r.setMinWidth(Region.USE_PREF_SIZE);
        }
        widthProperty().addListener((o, was, is) -> fit());
        Runnable refresh = () -> Fx.run(this::update);
        rig.addChangeListener(refresh);
        presets.addChangeListener(refresh);
        update();
    }

    /**
     * A bar that is narrower than its content drops the word COMPARE first, then the two chips; only after
     * that does the preset name narrow below a comfortable width. What is shown depends on the width alone,
     * never on what is currently hidden, so the bar cannot flip back and forth.
     */
    private void fit() {
        double width = getWidth();
        if (width <= 0) return;
        // a hidden node may not have a size yet: measure things while they are in the row
        if (compare.isManaged()) compareWidth = compare.prefWidth(-1) + abBox.getSpacing();
        if (kind.isManaged()) chipsWidth = kind.prefWidth(-1) + getSpacing() + (category.isManaged() ? category.prefWidth(-1) + getSpacing() : 0);
        double rest = snappedLeftInset() + snappedRightInset() + NAME_COMFORT;
        int gaps = -1;
        for (javafx.scene.Node n : getChildren()) {
            if (n == kind || n == category) continue;
            gaps++;
            if (n == nameButton) continue;
            rest += n == abBox ? ab.prefWidth(-1) + abBox.getSpacing() + copy.prefWidth(-1) : n.prefWidth(-1);
        }
        rest += gaps * getSpacing();
        boolean showCompare = width >= rest + chipsWidth + compareWidth;
        boolean showChips = width >= rest + chipsWidth;
        if (compare.isManaged() != showCompare) Fx.setShown(compare, showCompare);
        if (roomForChips != showChips) {
            roomForChips = showChips;
            showChips();
        }
    }

    private void showChips() {
        Fx.setShown(kind, roomForChips);
        Fx.setShown(category, roomForChips && hasCategory);
    }

    private void pick(Slot slot) {
        rig.switchTo(slot);
        shownKey = null;
        update();  // keeps exactly one of the two buttons selected even when the active one was clicked
    }

    private String shownKey;

    private void update() {
        String name = rig.currentName();
        // rig changes arrive for every knob move; the bar only shows these things
        String key = name + '|' + rig.currentPresetId() + '|' + rig.isModified() + '|' + rig.activeSlot() + '|' + rig.canUndo() + '|' + rig.canRedo() + '|'
                + rig.slotName(Slot.A) + '|' + rig.slotName(Slot.B) + '|' + presets.revision();
        if (key.equals(shownKey)) return;
        shownKey = key;
        Optional<Preset> preset = presets.find(rig.currentPresetId());
        nameLabel.setText(name.isEmpty() ? "Unsaved rig" : name);
        Fx.setShown(modifiedDot, rig.isModified());
        kind.getStyleClass().removeAll("ok", "warn");
        if (preset.isEmpty()) {
            kind.setText("NOT SAVED");
            kind.getStyleClass().add("warn");
        } else {
            kind.setText(preset.get().builtIn() ? "BUILT-IN" : "USER");
        }
        String cat = preset.map(Preset::category).orElse("");
        category.setText(cat.toUpperCase());
        hasCategory = !cat.isEmpty();
        showChips();
        fit();
        boolean own = preset.isPresent() && !preset.get().builtIn();
        save.setDisable(own && !rig.isModified());
        save.setTooltip(new Tooltip(own ? "Store the changes in \"" + name + "\"" : "Built-in presets are read-only: saves the rig as a new preset of your own"));
        Slot active = rig.activeSlot();
        slotA.setSelected(active == Slot.A);
        slotB.setSelected(active == Slot.B);
        slotA.setTooltip(new Tooltip("Rig A: " + describe(Slot.A)));
        slotB.setTooltip(new Tooltip("Rig B: " + describe(Slot.B)));
        copy.setText(active + " → " + active.other());
        copy.setTooltip(new Tooltip("Copy the rig you hear (" + active + ") over rig " + active.other()));
        undo.setDisable(!rig.canUndo());
        redo.setDisable(!rig.canRedo());
    }

    private String describe(Slot slot) {
        String name = rig.slotName(slot);
        return (name.isEmpty() ? "unsaved rig" : name) + (slot == rig.activeSlot() ? "  (playing)" : "");
    }

    /** All presets grouped by category, for a quick change without leaving the board. */
    private ContextMenu presetMenu() {
        ContextMenu menu = new ContextMenu();
        Map<String, Menu> groups = new LinkedHashMap<>();
        List<Preset> all = presets.all();
        List<Preset> favourites = all.stream().filter(Preset::favourite).toList();
        if (!favourites.isEmpty()) {
            Menu fav = new Menu("Favourites");
            for (Preset p : favourites) fav.getItems().add(item(p));
            menu.getItems().addAll(fav, new SeparatorMenuItem());
        }
        for (Preset p : all) {
            String key = p.category().isEmpty() ? "Other" : p.category();
            groups.computeIfAbsent(key, Menu::new).getItems().add(item(p));
        }
        menu.getItems().addAll(groups.values());
        MenuItem browseAll = new MenuItem("Browse all presets...");
        browseAll.setOnAction(e -> browse.run());
        menu.getItems().addAll(new SeparatorMenuItem(), browseAll);
        return menu;
    }

    private MenuItem item(Preset p) {
        MenuItem item = new MenuItem(p.name() + (p.builtIn() ? "" : "   (yours)"));
        item.setOnAction(e -> rig.loadPreset(p.id()));
        return item;
    }

    private static Region divider() {
        Region r = new Region();
        r.getStyleClass().add("divider-v");
        r.setMinHeight(22);
        r.setMaxHeight(22);
        return r;
    }
}
