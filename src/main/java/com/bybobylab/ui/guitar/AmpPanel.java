package com.bybobylab.ui.guitar;

import com.bybobylab.amplifier.AmpCatalog;
import com.bybobylab.audio.EngineDescription.AmpModelDesc;
import com.bybobylab.audio.EngineDescription.ParamDesc;
import com.bybobylab.audio.Meters;
import com.bybobylab.guitar.RigTarget;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Knob;
import com.bybobylab.ui.controls.ParamControl;
import com.bybobylab.ui.controls.Theme;
import com.bybobylab.ui.util.Fx;
import com.bybobylab.ui.util.UiClock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javafx.beans.property.ObjectProperty;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

/**
 * The amplifier, laid out like the front panel of an amplifier head: a power switch with a jewel lamp
 * that follows the signal reaching the amplifier, the model selector by tonal category, and one control
 * per amplifier parameter of the engine description (Gain, Bass, Mid, Treble, Presence, Master, Depth and
 * the Bright switch).
 */
final class AmpPanel extends VBox {
    private static final PseudoClass SELECTED = PseudoClass.getPseudoClass("selected");
    private static final PseudoClass OFF = PseudoClass.getPseudoClass("off");

    private final RigTarget target;
    private final ToggleButton power = Controls.ledToggle("POWER");
    private final Led jewel = new Led("amber", 16);
    private final Label modelName = new Label();
    private final Label modelSummary = Controls.caption("");
    private final Map<String, ToggleButton> categoryButtons = new LinkedHashMap<>();
    private final Map<String, List<AmpModelDesc>> categories;
    private final ComboBox<AmpModelDesc> variants = new ComboBox<>();
    private final Map<String, ParamControl> controls = new LinkedHashMap<>();
    private final HBox faceplate = new HBox();
    private boolean updating;
    private double glow;

    AmpPanel(RigTarget target, UiClock clock, ObjectProperty<String> selection) {
        this.target = target;
        this.categories = AmpCatalog.byCategory(target.description());
        getStyleClass().addAll("panel", "amp-panel");
        setSpacing(6);

        power.getStyleClass().add("amp-power");
        power.setTooltip(new Tooltip("Amplifier on / off. Off sends the pedals straight to the cabinet."));
        power.selectedProperty().addListener((o, was, on) -> {
            if (!updating) target.setAmpEnabled(on);
        });
        Tooltip.install(jewel, new Tooltip("Glows with the signal reaching the amplifier"));
        modelName.getStyleClass().add("amp-model-name");
        modelSummary.setWrapText(false);
        modelSummary.setMinWidth(0);
        HBox.setHgrow(modelSummary, Priority.ALWAYS);
        variants.setConverter(new StringConverter<>() {
            @Override public String toString(AmpModelDesc m) { return m == null ? "" : m.name(); }

            @Override public AmpModelDesc fromString(String s) { return null; }
        });
        variants.valueProperty().addListener((o, was, model) -> {
            if (!updating && model != null) target.setAmpModel(model.id());
        });
        Label heading = Controls.heading("Amplifier");
        for (Region fixed : new Region[] {power, heading, modelName}) fixed.setMinWidth(Region.USE_PREF_SIZE);
        HBox top = new HBox(10, power, jewel, heading, modelName, variants, modelSummary);
        top.setAlignment(Pos.CENTER_LEFT);

        HBox selector = new HBox();
        selector.getStyleClass().addAll("segmented", "amp-categories");
        for (Map.Entry<String, List<AmpModelDesc>> category : categories.entrySet()) {
            ToggleButton b = new ToggleButton(category.getKey().toUpperCase(Locale.ROOT));
            b.setFocusTraversable(false);
            AmpModelDesc first = category.getValue().get(0);
            b.setTooltip(new Tooltip(category.getValue().size() == 1 ? first.name() + " - " + first.summary()
                    : category.getValue().size() + " models: " + String.join(", ", category.getValue().stream().map(AmpModelDesc::name).toList())));
            b.setOnAction(e -> {
                b.setSelected(true);  // a category cannot be switched off, only replaced
                if (!category.getKey().equals(currentCategory())) target.setAmpModel(first.id());
            });
            HBox.setHgrow(b, Priority.ALWAYS);
            b.setMaxWidth(Double.MAX_VALUE);
            categoryButtons.put(category.getKey(), b);
            selector.getChildren().add(b);
        }

        faceplate.getStyleClass().add("amp-faceplate");
        faceplate.setAlignment(Pos.CENTER);
        RigModel rig = target.rig();
        List<Node> knobs = new ArrayList<>(), switches = new ArrayList<>();
        for (ParamDesc param : target.description().amp().params()) {
            float value = rig.amp.params.getOrDefault(param.id(), param.def());
            ParamControl control = new ParamControl(param, value, v -> target.setAmpParam(param.id(), v), Theme.ACCENT, 42);
            controls.put(param.id(), control);
            String help = AmpCatalog.paramHelp(param.id());
            if (control.node() instanceof Knob knob) {
                if (knob.lookup(".knob-title") instanceof Label title) title.setText(param.name().toUpperCase(Locale.ROOT));
                if (!help.isEmpty()) knob.tooltip(help);
                knobs.add(knob);
            } else {
                if (!help.isEmpty()) Tooltip.install(control.node(), new Tooltip(help));
                switches.add(control.node());
            }
        }
        for (Node knob : knobs) {
            Region gap = new Region();
            HBox.setHgrow(gap, Priority.ALWAYS);
            faceplate.getChildren().addAll(knob, gap);
        }
        if (!switches.isEmpty()) {
            VBox column = new VBox(6);
            column.setAlignment(Pos.CENTER);
            column.getChildren().addAll(switches);
            faceplate.getChildren().add(column);
        } else if (!faceplate.getChildren().isEmpty()) {
            faceplate.getChildren().remove(faceplate.getChildren().size() - 1);
        }

        getChildren().addAll(top, selector, faceplate);
        addEventFilter(MouseEvent.MOUSE_PRESSED, e -> selection.set(PedalboardView.AMP));
        selection.addListener((o, was, is) -> pseudoClassStateChanged(SELECTED, PedalboardView.AMP.equals(is)));
        Runnable unsubscribe = target.addChangeListener(() -> Fx.run(this::update));
        getProperties().put("unsubscribe", unsubscribe);
        if (clock != null && target.isLive()) {
            clock.whileShowing(this, () -> {
                glow = Led.brightness(clock.meter(Meters.AMP_ACTIVITY), glow);
                jewel.setLevel(power.isSelected() ? 0.25 + 0.75 * glow : 0);
            });
        }
        update();
    }

    void dispose() {
        if (getProperties().remove("unsubscribe") instanceof Runnable r) r.run();
    }

    private String currentCategory() {
        String model = target.rig().amp.model;
        return target.description().amp().models().stream().filter(m -> m.id().equals(model)).map(AmpModelDesc::category).findFirst().orElse("");
    }

    private void update() {
        RigModel rig = target.rig();
        updating = true;
        try {
            power.setSelected(rig.amp.enabled);
            pseudoClassStateChanged(OFF, !rig.amp.enabled);
            AmpModelDesc model = target.description().amp().models().stream().filter(m -> m.id().equals(rig.amp.model)).findFirst().orElse(null);
            modelName.setText(model == null ? rig.amp.model : model.name());
            modelSummary.setText(model == null ? "" : model.summary());
            String category = model == null ? "" : model.category();
            categoryButtons.forEach((name, button) -> button.setSelected(name.equals(category)));
            List<AmpModelDesc> inCategory = categories.getOrDefault(category, List.of());
            boolean choice = inCategory.size() > 1;   // several models in one category: pick with the drop-down
            Fx.setShown(variants, choice);
            if (choice) {
                if (!variants.getItems().equals(inCategory)) variants.getItems().setAll(inCategory);
                variants.setValue(model);
            }
            for (Map.Entry<String, ParamControl> c : controls.entrySet()) {
                Float v = rig.amp.params.get(c.getKey());
                if (v != null) c.getValue().setValue(v);
            }
            if (target.isLive() == false) jewel.setLevel(rig.amp.enabled ? 0.6 : 0);
        } finally {
            updating = false;
        }
    }
}
