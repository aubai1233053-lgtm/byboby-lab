package com.bybobylab.ui.controls;

import com.bybobylab.audio.EngineDescription.ParamDesc;
import java.util.function.Consumer;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;

/**
 * The control for one engine parameter, chosen from its description: a knob for continuous values, a
 * lit switch for toggles, a drop-down for choices. Used for pedals, the amplifier and track effects, so
 * every parameter the engine exposes gets a working control and nothing else does.
 */
public final class ParamControl {
    private final ParamDesc desc;
    private final Node node;
    private Knob knob;
    private ToggleButton toggle;
    private ComboBox<String> combo;
    private boolean updating;

    /**
     * @param onUserChange receives the new value whenever the user moves the control (not for {@link #setValue})
     * @param accent       colour of the value arc, or null for the default blue
     */
    public ParamControl(ParamDesc desc, float initial, Consumer<Float> onUserChange, Color accent, double knobSize) {
        this.desc = desc;
        if (desc.isToggle()) {
            toggle = Controls.ledToggle(desc.name());
            toggle.setSelected(initial > 0.5f);
            toggle.selectedProperty().addListener((o, was, is) -> {
                if (!updating) onUserChange.accept(is ? 1f : 0f);
            });
            VBox box = new VBox(toggle);
            box.setAlignment(Pos.CENTER);
            node = box;
        } else if (desc.isChoice()) {
            combo = new ComboBox<>();
            combo.getItems().addAll(desc.choices());
            combo.getSelectionModel().select(Math.max(0, Math.min(desc.choices().size() - 1, Math.round(initial))));
            combo.getSelectionModel().selectedIndexProperty().addListener((o, was, is) -> {
                if (!updating && is.intValue() >= 0) onUserChange.accept(is.floatValue());
            });
            combo.getStyleClass().add("param-combo");
            Label label = new Label(desc.name());
            label.getStyleClass().add("knob-title");
            VBox box = new VBox(3, label, combo);
            box.setAlignment(Pos.TOP_CENTER);
            node = box;
        } else {
            boolean whole = "st".equals(desc.unit());
            knob = new Knob(desc.name(), desc.min(), desc.max(), desc.def(), knobSize).skew(desc.skew()).unit(desc.unit()).integer(whole).accent(accent);
            knob.setValue(initial);
            knob.setOnUserChange(v -> onUserChange.accept((float) v));
            node = knob;
        }
    }

    public ParamControl(ParamDesc desc, float initial, Consumer<Float> onUserChange) { this(desc, initial, onUserChange, null, 46); }

    public Node node() { return node; }

    public ParamDesc description() { return desc; }

    /** Updates the display without notifying the change handler. */
    public void setValue(float v) {
        updating = true;
        try {
            if (knob != null) knob.setValue(v);
            else if (toggle != null) toggle.setSelected(v > 0.5f);
            else if (combo != null) combo.getSelectionModel().select(Math.max(0, Math.min(desc.choices().size() - 1, Math.round(v))));
        } finally {
            updating = false;
        }
    }

    public float value() {
        if (knob != null) return (float) knob.getValue();
        if (toggle != null) return toggle.isSelected() ? 1f : 0f;
        return combo.getSelectionModel().getSelectedIndex();
    }
}
