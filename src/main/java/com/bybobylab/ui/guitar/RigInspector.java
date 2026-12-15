package com.bybobylab.ui.guitar;

import com.bybobylab.amplifier.AmpCatalog;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.EngineDescription.AmpModelDesc;
import com.bybobylab.audio.EngineDescription.CabModelDesc;
import com.bybobylab.audio.EngineDescription.EffectDesc;
import com.bybobylab.audio.EngineDescription.ParamDesc;
import com.bybobylab.effects.EffectCatalog;
import com.bybobylab.guitar.RigService;
import com.bybobylab.guitar.RigSummary;
import com.bybobylab.guitar.RigTarget;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.presets.ImpulseResponseStore;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.util.Fx;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import javafx.beans.property.ObjectProperty;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * The right-hand inspector of the GUITAR workspace: for the selected block - a pedal, the amplifier or
 * the cabinet - what it is, where it sits in the signal path and what each of its controls does (with
 * the current value); below that, information about the rig as a whole.
 */
final class RigInspector extends VBox {
    private final RigTarget target;
    private final ObjectProperty<String> selection;
    private final EngineDescription d;
    private final Supplier<List<String[]>> shortcuts;
    private final Map<String, Label> values = new LinkedHashMap<>();
    private final Map<String, Function<RigModel, String>> readers = new LinkedHashMap<>();
    private String shownKey;

    /** @param shortcuts supplies {keys, description} pairs, listed while nothing is selected */
    RigInspector(RigTarget target, ObjectProperty<String> selection, Supplier<List<String[]>> shortcuts) {
        this.target = target;
        this.selection = selection;
        this.d = target.description();
        this.shortcuts = shortcuts;
        getStyleClass().add("rig-inspector");
        setSpacing(10);
        selection.addListener((o, was, is) -> update());
        target.addChangeListener(() -> Fx.run(this::update));
        update();
    }

    private void update() {
        RigModel rig = target.rig();
        String selected = selection.get();
        StringBuilder key = new StringBuilder(String.valueOf(selected));
        for (RigModel.Pedal p : rig.pedals) {
            key.append('|').append(p.id).append(p.post).append(p.enabled);
            if (p.hostsPlugin()) key.append(target.pluginProblem(p.id));  // the inspector shows whether the plugin runs
        }
        key.append('|').append(rig.amp.model).append(rig.amp.enabled).append('|').append(rig.cab.model).append(rig.cab.irPath).append(rig.cab.enabled)
                .append(rig.cab.micType);
        if (target instanceof RigService live) {
            key.append('|').append(live.currentName()).append(live.isModified()).append(live.activeSlot()).append(live.canUndo()).append(live.cabinetProblem());
        }
        if (!key.toString().equals(shownKey)) {
            shownKey = key.toString();
            rebuild(rig, selected);
        }
        readers.forEach((id, reader) -> {
            Label label = values.get(id);
            if (label != null) label.setText(reader.apply(rig));
        });
    }

    private void rebuild(RigModel rig, String selected) {
        values.clear();
        readers.clear();
        getChildren().clear();
        RigModel.Pedal pedal = selected == null ? null : rig.pedals.stream().filter(p -> p.id.equals(selected)).findFirst().orElse(null);
        if (pedal != null) pedalInfo(rig, pedal);
        else if (PedalboardView.AMP.equals(selected)) ampInfo(rig);
        else if (PedalboardView.CABINET.equals(selected)) cabinetInfo(rig);
        else getChildren().add(Controls.caption("Select a pedal, the amplifier or the cabinet to see what it does and what each control is for."));
        getChildren().add(divider());
        rigInfo(rig);
        List<String[]> keys = shortcuts.get();
        if (pedal == null && !PedalboardView.AMP.equals(selected) && !PedalboardView.CABINET.equals(selected) && !keys.isEmpty()) {
            getChildren().addAll(divider(), Controls.heading("Shortcuts"));
            for (String[] s : keys) getChildren().add(row(s[1], s[0]));
        }
    }

    // ------------------------------------------------------------------ selected block
    private void pedalInfo(RigModel rig, RigModel.Pedal pedal) {
        EffectDesc effect = d.effect(pedal.type).orElse(null);
        if (effect == null) return;
        if (pedal.hostsPlugin()) {
            pluginInfo(rig, pedal, effect);
            return;
        }
        getChildren().add(header(effect.name(), effect.color(), effect.category().toUpperCase(Locale.ROOT), pedal.enabled ? "ON" : "BYPASSED", pedal.enabled));
        getChildren().add(Controls.caption(EffectCatalog.about(effect)));

        List<RigModel.Pedal> section = rig.pedals.stream().filter(p -> p.post == pedal.post).toList();
        String where = "Pedal " + (section.indexOf(pedal) + 1) + " of " + section.size() + (pedal.post ? " after the cabinet" : " in front of the amplifier");
        int slot = target.engineSlotOf(pedal.id);
        getChildren().addAll(Controls.heading("Signal position"), Controls.caption(where + (slot >= 0 ? "  (engine slot " + (slot + 1) + ")" : "") + ".\n"
                + neighbours(rig, pedal)));

        getChildren().add(Controls.heading("Controls"));
        for (ParamDesc param : effect.params()) {
            String id = "p:" + param.id();
            getChildren().add(control(param.name(), id, EffectCatalog.paramHelp(effect.type(), param.id()), EffectCatalog.range(param)));
            readers.put(id, now -> {
                RigModel.Pedal live = now.pedals.stream().filter(p -> p.id.equals(pedal.id)).findFirst().orElse(null);
                Float v = live == null ? null : live.params.get(param.id());
                return v == null ? "" : EffectCatalog.format(param, v);
            });
        }
    }

    private void pluginInfo(RigModel rig, RigModel.Pedal pedal, EffectDesc effect) {
        RigModel.PluginRef plugin = pedal.plugin;
        getChildren().add(header(pedal.displayName(d), effect.color(), "VST3 PLUGIN", pedal.enabled ? "ON" : "BYPASSED", pedal.enabled));
        String vendor = plugin == null || plugin.vendor.isBlank() ? "" : "Made by " + plugin.vendor + ". ";
        getChildren().add(Controls.caption(vendor + "A plugin installed on this PC, running inside the rig. All its controls are in its own window; what you "
                + "set there is kept with the rig, in presets and in A / B."));
        String problem = target.isLive() ? target.pluginProblem(pedal.id) : "";
        if (!problem.isEmpty()) {
            Label why = Controls.caption(problem);
            why.getStyleClass().add("text-danger");
            javafx.scene.control.Button retry = Controls.button("Try it again", com.bybobylab.ui.controls.Icons.REFRESH);
            retry.setTooltip(new javafx.scene.control.Tooltip("Load the plugin again. If it crashes again, Byboby-lab closes and switches it off at the next start."));
            retry.setOnAction(e -> target.retryPlugin(pedal.id));
            getChildren().addAll(why, retry);
        } else if (target.isLive()) {
            javafx.scene.control.Button open = Controls.primaryButton("Open the plugin window", com.bybobylab.ui.controls.Icons.EDIT);
            open.setOnAction(e -> target.openPluginWindow(pedal.id));
            getChildren().add(open);
        } else {
            getChildren().add(Controls.caption("Plugins play only in the live guitar rig. Here the pedal passes the sound through unchanged."));
        }
        List<RigModel.Pedal> section = rig.pedals.stream().filter(p -> p.post == pedal.post).toList();
        String where = "Pedal " + (section.indexOf(pedal) + 1) + " of " + section.size() + (pedal.post ? " after the cabinet" : " in front of the amplifier");
        getChildren().addAll(Controls.heading("Signal position"), Controls.caption(where + ".\n" + neighbours(rig, pedal)
                + (rig.amp.enabled || rig.cab.enabled ? "\nAn amp simulator usually wants Byboby-lab's amplifier and cabinet switched off." : "")));
        if (plugin != null) {
            getChildren().add(Controls.heading("File"));
            Label file = Controls.caption(plugin.path);
            file.getStyleClass().add("faint");
            getChildren().add(file);
        }
    }

    private String neighbours(RigModel rig, RigModel.Pedal pedal) {
        int index = rig.pedals.indexOf(pedal);
        String before = index > 0 && rig.pedals.get(index - 1).post == pedal.post ? effectName(rig.pedals.get(index - 1)) : pedal.post ? "the cabinet" : "the guitar input";
        String after = index < rig.pedals.size() - 1 && rig.pedals.get(index + 1).post == pedal.post ? effectName(rig.pedals.get(index + 1))
                : pedal.post ? "the output" : "the amplifier";
        return "It receives " + before + " and feeds " + after + ".";
    }

    private String effectName(RigModel.Pedal p) { return p.displayName(d); }

    private void ampInfo(RigModel rig) {
        AmpModelDesc model = RigSummary.ampModel(rig, d).orElse(null);
        getChildren().add(header(model == null ? rig.amp.model : model.name(), "#1ea7ff", model == null ? "AMPLIFIER" : model.category().toUpperCase(Locale.ROOT),
                rig.amp.enabled ? "ON" : "OFF", rig.amp.enabled));
        if (model != null) getChildren().add(Controls.caption(model.summary() + "."));
        getChildren().addAll(Controls.heading("Signal position"),
                Controls.caption("After the pedals in front of it, before the cabinet. Mono in, mono out. Switched off, the pedals feed the cabinet directly."));
        getChildren().add(Controls.heading("Controls"));
        for (ParamDesc param : d.amp().params()) {
            String id = "a:" + param.id();
            getChildren().add(control(param.name(), id, AmpCatalog.paramHelp(param.id()), EffectCatalog.range(param)));
            readers.put(id, now -> {
                Float v = now.amp.params.get(param.id());
                return v == null ? "" : EffectCatalog.format(param, v);
            });
        }
    }

    private void cabinetInfo(RigModel rig) {
        boolean ir = !rig.cab.irPath.isEmpty();
        CabModelDesc model = RigSummary.cabModel(rig, d).orElse(null);
        String name = ir ? ImpulseResponseStore.displayName(rig.cab.irPath) : model == null ? rig.cab.model : model.name();
        getChildren().add(header(name, "#2de2e6", ir ? "IMPULSE RESPONSE" : model == null ? "CABINET" : model.speakers().toUpperCase(Locale.ROOT),
                rig.cab.enabled ? "ON" : "OFF", rig.cab.enabled));
        if (ir) {
            getChildren().add(Controls.caption("Your own impulse response replaces the built-in cabinet and microphone. " + AmpCatalog.IR_FORMATS
                    + " The file is kept in Byboby-lab's impulse response folder."));
        } else if (model != null) {
            getChildren().add(Controls.caption(model.summary() + ". Rendered with the " + rig.cab.micType.toLowerCase(Locale.ROOT) + " microphone model."));
        }
        getChildren().addAll(Controls.heading("Signal position"),
                Controls.caption("After the amplifier, before the post-amp pedals. A convolution with no added latency. Without it a distorted amplifier sounds harsh and fizzy."));
        getChildren().add(Controls.heading("Controls"));
        if (!ir) {
            getChildren().add(control("Microphone", "c:mic", AmpCatalog.microphoneHelp(rig.cab.micType), String.join(" / ", d.cabinet().microphones())));
            readers.put("c:mic", now -> now.cab.micType);
            getChildren().add(control("Position", "c:pos", AmpCatalog.MIC_POSITION_HELP, "centre to edge"));
            readers.put("c:pos", now -> String.format(Locale.ROOT, "%.0f %%", now.cab.micPosition * 100));
            getChildren().add(control("Distance", "c:dist", AmpCatalog.MIC_DISTANCE_HELP, "0 to 30 cm"));
            readers.put("c:dist", now -> String.format(Locale.ROOT, "%.0f cm", AmpCatalog.micDistanceCm(now.cab.micDistance)));
        }
        getChildren().add(control("Level", "c:level", AmpCatalog.CAB_LEVEL_HELP, "-24 to 12 dB"));
        readers.put("c:level", now -> String.format(Locale.ROOT, "%+.1f dB", now.cab.levelDb));
        if (target instanceof RigService live && !live.cabinetProblem().isEmpty()) {
            Label problem = Controls.caption("The engine could not load this impulse response: " + live.cabinetProblem());
            problem.getStyleClass().add("text-danger");
            getChildren().add(problem);
        }
    }

    // ------------------------------------------------------------------ the rig
    private void rigInfo(RigModel rig) {
        getChildren().add(Controls.heading("Rig"));
        if (target instanceof RigService live) {
            String name = live.currentName();
            getChildren().add(row("Preset", (name.isEmpty() ? "Unsaved rig" : name) + (live.isModified() ? "  (modified)" : "")));
            getChildren().add(row("Compare slot", live.activeSlot() + " is playing"));
        }
        long on = rig.pedals.stream().filter(p -> p.enabled).count();
        getChildren().add(row("Pedals", rig.pedals.size() + " of " + d.maxSlots() + "  ·  " + on + " on"));
        getChildren().add(row("Amplifier", RigSummary.amp(rig, d)));
        getChildren().add(row("Cabinet", RigSummary.cabinet(rig, d)));
        getChildren().addAll(Controls.heading("Signal path"), signalPath(rig, d));
    }

    /** The whole signal path of a rig as a vertical list, one coloured dot per station (also used by the preset browser). */
    static Node signalPath(RigModel rig, EngineDescription d) {
        VBox path = new VBox(2);
        path.getStyleClass().add("signal-path");
        path.getChildren().add(step("Guitar input", "#93a1b3", true));
        for (RigModel.Pedal p : rig.pedals) if (!p.post) path.getChildren().add(step(p.displayName(d), colour(d, p), p.enabled));
        path.getChildren().add(step("Amp: " + RigSummary.ampName(rig, d), "#1ea7ff", rig.amp.enabled));
        path.getChildren().add(step(rig.cab.irPath.isEmpty() ? "Cab: " + RigSummary.cabModel(rig, d).map(CabModelDesc::name).orElse(rig.cab.model)
                : "IR: " + ImpulseResponseStore.displayName(rig.cab.irPath), "#2de2e6", rig.cab.enabled));
        for (RigModel.Pedal p : rig.pedals) if (p.post) path.getChildren().add(step(p.displayName(d), colour(d, p), p.enabled));
        path.getChildren().add(step("Output  (monitor and recorder)", "#93a1b3", true));
        return path;
    }

    private static String colour(EngineDescription d, RigModel.Pedal p) { return d.effect(p.type).map(EffectDesc::color).orElse("#93a1b3"); }

    // ------------------------------------------------------------------ building blocks
    private static Node header(String title, String colour, String chipText, String state, boolean on) {
        Region swatch = new Region();
        swatch.getStyleClass().add("inspector-swatch");
        swatch.setStyle("-fx-background-color: " + colour + ";");
        Label name = new Label(title);
        name.getStyleClass().add("inspector-title");
        name.setWrapText(true);
        HBox top = new HBox(8, swatch, name);
        top.setAlignment(Pos.CENTER_LEFT);
        HBox chips = new HBox(6, Controls.chip(chipText, "accent"), Controls.chip(state, on ? "ok" : "warn"));
        return new VBox(6, top, chips);
    }

    private Node control(String name, String valueId, String help, String range) {
        Label title = new Label(name);
        title.getStyleClass().add("inspector-control");
        Label value = Controls.readout("");
        values.put(valueId, value);
        HBox head = new HBox(6, title, Controls.spacer(), value);
        head.setAlignment(Pos.BASELINE_LEFT);
        VBox box = new VBox(1, head);
        if (help != null && !help.isEmpty()) box.getChildren().add(Controls.caption(help));
        Label limits = Controls.caption(range);
        limits.getStyleClass().add("faint");
        box.getChildren().add(limits);
        box.getStyleClass().add("inspector-item");
        return box;
    }

    private static Node row(String label, String value) {
        Label l = new Label(label);
        l.getStyleClass().add("form-label");
        l.setMinWidth(Region.USE_PREF_SIZE);
        Label v = new Label(value);
        v.setWrapText(true);
        v.setAlignment(Pos.CENTER_RIGHT);
        v.setTextAlignment(javafx.scene.text.TextAlignment.RIGHT);
        v.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(v, Priority.ALWAYS);
        HBox row = new HBox(10, l, v);
        row.setAlignment(Pos.TOP_LEFT);
        return row;
    }

    private static Node step(String text, String colour, boolean on) {
        Region dot = new Region();
        dot.getStyleClass().add("path-dot");
        dot.setStyle("-fx-background-color: " + colour + ";");
        Label label = new Label(text + (on ? "" : "  (off)"));
        label.getStyleClass().add(on ? "path-step" : "faint");
        HBox row = new HBox(8, dot, label);
        row.setAlignment(Pos.CENTER_LEFT);
        if (!on) dot.setOpacity(0.35);
        return row;
    }

    private static Region divider() {
        Region r = new Region();
        r.getStyleClass().add("divider-h");
        return r;
    }
}
