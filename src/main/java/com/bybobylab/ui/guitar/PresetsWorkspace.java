package com.bybobylab.ui.guitar;

import com.bybobylab.app.AppContext;
import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.EngineDescription.ParamDesc;
import com.bybobylab.effects.EffectCatalog;
import com.bybobylab.guitar.RigService;
import com.bybobylab.guitar.RigSummary;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.presets.Preset;
import com.bybobylab.presets.PresetException;
import com.bybobylab.presets.PresetFile;
import com.bybobylab.presets.PresetService;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.Workspace;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.StringJoiner;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

/**
 * PRESETS: every preset - built-in and the user's own - with a category filter, favourites and search.
 * The detail pane shows what the selected preset contains (pedal chain, amplifier, cabinet) and offers
 * load, favourite, rename, duplicate, edit, export and delete; presets are imported from and exported
 * to {@code .bybobylabpreset} files.
 */
public final class PresetsWorkspace implements Workspace {
    private static final FileChooser.ExtensionFilter PRESET_FILES = new FileChooser.ExtensionFilter("Byboby-lab presets", "*" + PresetFile.EXTENSION, "*" + PresetFile.LEGACY_EXTENSION, "*.json");

    /** One entry of the filter list on the left. */
    private record Filter(String label, Kind kind, String category) {
        enum Kind { ALL, FAVOURITES, BUILT_IN, USER, CATEGORY }

        boolean accepts(Preset p) {
            return switch (kind) {
                case ALL -> true;
                case FAVOURITES -> p.favourite();
                case BUILT_IN -> p.builtIn();
                case USER -> !p.builtIn();
                case CATEGORY -> p.category().equalsIgnoreCase(category);
            };
        }
    }

    private final AppContext context;
    private final PresetService presets;
    private final RigService rig;
    private final EngineDescription d;
    private VBox root;
    private final ListView<Filter> filters = new ListView<>();
    private final ListView<Preset> list = new ListView<>();
    private final TextField search = new TextField();
    private final Label count = Controls.caption("");
    private final VBox detail = new VBox(10);
    private boolean refreshing;
    private Path lastDirectory;

    public PresetsWorkspace(AppContext context) {
        this.context = context;
        this.presets = context.get(PresetService.class);
        this.rig = context.get(RigService.class);
        this.d = context.engine().description();
    }

    @Override public String id() { return "presets"; }

    @Override public String title() { return "PRESETS"; }

    @Override public String iconPath() { return Icons.PRESETS; }

    @Override public int order() { return 500; }

    private Shell shell() { return context.get(Shell.class); }

    @Override
    public Node content() {
        if (root != null) return root;
        search.setPromptText("Search name, tag, effect, amplifier...");
        search.getStyleClass().add("search-field");
        search.setPrefWidth(300);
        search.textProperty().addListener((o, was, is) -> refreshList());
        search.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) search.clear();
            else if (e.getCode() == KeyCode.DOWN) list.requestFocus();
        });
        Button importButton = Controls.button("Import...", Icons.IMPORT);
        importButton.setTooltip(new Tooltip("Add presets from .bybobylabpreset files"));
        importButton.setOnAction(e -> importFiles());
        Button saveCurrent = Controls.button("Save current rig as...", Icons.SAVE);
        saveCurrent.setTooltip(new Tooltip("Store the rig that is live in the GUITAR workspace as a new preset"));
        saveCurrent.setOnAction(e -> PresetDialogs.saveAs(rig, presets, shell()));
        HBox header = new HBox(10, Controls.title("Presets"), count, Controls.spacer(), Icons.of(Icons.SEARCH, 15), search, importButton, saveCurrent);
        header.setAlignment(Pos.CENTER_LEFT);

        filters.getStyleClass().add("nav-list");
        filters.setCellFactory(v -> new ListCell<>() {
            @Override
            protected void updateItem(Filter item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setDisable(false);
                } else {
                    boolean heading = item.kind() == Filter.Kind.CATEGORY && item.category() == null;
                    setText(heading ? item.label() : item.label() + "   " + presets.all().stream().filter(item::accepts).count());
                    setDisable(heading);
                    getStyleClass().remove("filter-heading");
                    if (heading) getStyleClass().add("filter-heading");
                }
            }
        });
        filters.getSelectionModel().selectedItemProperty().addListener((o, was, is) -> {
            if (!refreshing) refreshList();
        });
        VBox left = new VBox(filters);
        left.getStyleClass().addAll("panel", "preset-filters");
        left.setMinWidth(180);
        left.setPrefWidth(190);
        VBox.setVgrow(filters, Priority.ALWAYS);

        list.getStyleClass().add("preset-list");
        list.setCellFactory(v -> new PresetCell());
        list.setPlaceholder(new Label("No preset matches. Clear the search or choose another category."));
        list.getSelectionModel().selectedItemProperty().addListener((o, was, is) -> {
            if (!refreshing) showDetail(is);
        });
        list.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2) selected().ifPresent(this::load);
        });
        list.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ENTER) selected().ifPresent(this::load);
        });
        HBox.setHgrow(list, Priority.ALWAYS);

        detail.getStyleClass().addAll("panel", "preset-detail");
        ScrollPane detailScroll = new ScrollPane(detail);
        detailScroll.setFitToWidth(true);
        detailScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        detailScroll.setMinWidth(330);
        detailScroll.setPrefWidth(350);
        detailScroll.setMaxWidth(350);

        HBox body = new HBox(10, left, list, detailScroll);
        VBox.setVgrow(body, Priority.ALWAYS);
        root = new VBox(12, header, body);
        root.getStyleClass().addAll("workspace", "presets-workspace");

        Runnable refresh = () -> Fx.run(this::refreshAll);
        presets.addChangeListener(refresh);
        rig.addChangeListener(refresh);
        refreshAll();
        filters.getSelectionModel().select(0);
        return root;
    }

    @Override
    public void onShown() {
        // start on the preset that is live, so the browser shows where you are
        String current = rig.currentPresetId();
        for (Preset p : list.getItems()) {
            if (p.id().equals(current)) {
                list.getSelectionModel().select(p);
                list.scrollTo(p);
                return;
            }
        }
        if (list.getSelectionModel().isEmpty() && !list.getItems().isEmpty()) list.getSelectionModel().select(0);
    }

    private Optional<Preset> selected() { return Optional.ofNullable(list.getSelectionModel().getSelectedItem()); }

    // ------------------------------------------------------------------ refresh
    private String liveKey = "";

    private void refreshAll() {
        // rig changes arrive for every knob move; only the things shown here matter
        String key = rig.currentPresetId() + "|" + rig.isModified() + "|" + presets.revision();
        if (key.equals(liveKey) && root != null && !filters.getItems().isEmpty()) return;
        liveKey = key;
        Filter chosen = filters.getSelectionModel().getSelectedItem();
        List<Filter> items = new ArrayList<>();
        items.add(new Filter("All presets", Filter.Kind.ALL, null));
        items.add(new Filter("Favourites", Filter.Kind.FAVOURITES, null));
        items.add(new Filter("Built-in", Filter.Kind.BUILT_IN, null));
        items.add(new Filter("My presets", Filter.Kind.USER, null));
        items.add(new Filter("CATEGORIES", Filter.Kind.CATEGORY, null));
        for (String category : presets.categories()) items.add(new Filter(category, Filter.Kind.CATEGORY, category));
        refreshing = true;
        try {
            filters.getItems().setAll(items);
            int index = chosen == null ? 0 : Math.max(0, items.indexOf(chosen));
            filters.getSelectionModel().select(index);
        } finally {
            refreshing = false;
        }
        refreshList();
    }

    private void refreshList() {
        Filter filter = filters.getSelectionModel().getSelectedItem();
        String keep = selected().map(Preset::id).orElse(null);
        List<Preset> shown = new ArrayList<>();
        for (Preset p : presets.search(search.getText(), null, false)) if (filter == null || filter.accepts(p)) shown.add(p);
        refreshing = true;
        try {
            list.getItems().setAll(shown);
            Preset again = keep == null ? null : shown.stream().filter(p -> p.id().equals(keep)).findFirst().orElse(null);
            if (again != null) list.getSelectionModel().select(again);
            else if (!shown.isEmpty()) list.getSelectionModel().select(0);
            else list.getSelectionModel().clearSelection();
        } finally {
            refreshing = false;
        }
        int total = presets.all().size();
        count.setText(shown.size() == total ? total + " presets" : shown.size() + " of " + total + " presets");
        showDetail(list.getSelectionModel().getSelectedItem());
    }

    // ------------------------------------------------------------------ detail pane
    private void showDetail(Preset p) {
        detail.getChildren().clear();
        if (p == null) {
            detail.getChildren().add(Controls.caption("Select a preset to see what it contains."));
            return;
        }
        RigModel r = p.rig();
        boolean live = p.id().equals(rig.currentPresetId());
        Label name = new Label(p.name());
        name.getStyleClass().add("preset-detail-name");
        name.setWrapText(true);
        HBox chips = new HBox(6);
        if (!p.category().isEmpty()) chips.getChildren().add(Controls.chip(p.category().toUpperCase(Locale.ROOT), "accent"));
        chips.getChildren().add(Controls.chip(p.builtIn() ? "BUILT-IN" : "USER", ""));
        if (live) chips.getChildren().add(Controls.chip(rig.isModified() ? "LOADED · MODIFIED" : "LOADED", "ok"));
        detail.getChildren().addAll(name, chips);
        if (!p.description().isEmpty()) detail.getChildren().add(Controls.caption(p.description()));
        if (!p.tags().isEmpty()) {
            FlowPane tags = new FlowPane(5, 5);
            for (String tag : p.tags()) tags.getChildren().add(Controls.chip("#" + tag, ""));
            detail.getChildren().add(tags);
        }

        Button load = Controls.primaryButton("Load into the rig", Icons.GUITAR);
        load.setMaxWidth(Double.MAX_VALUE);
        load.setTooltip(new Tooltip("Makes this preset the live guitar rig and opens GUITAR (double-click or Enter does the same)"));
        load.setOnAction(e -> load(p));
        Button favourite = Controls.button(p.favourite() ? "Favourite" : "Add to favourites", p.favourite() ? Icons.HEART : Icons.HEART_OUTLINE);
        favourite.setOnAction(e -> presets.setFavourite(p.id(), !p.favourite()));
        HBox.setHgrow(load, Priority.ALWAYS);
        detail.getChildren().add(new HBox(8, load, favourite));

        detail.getChildren().addAll(Controls.heading("Signal chain"), RigInspector.signalPath(r, d));
        detail.getChildren().addAll(Controls.heading("Amplifier"), Controls.caption(r.amp.enabled ? RigSummary.ampName(r, d) + "  ·  " + settings(d.amp().params(), r.amp.params)
                : "Off - the pedals feed the cabinet directly"));
        detail.getChildren().addAll(Controls.heading("Cabinet"), Controls.caption(RigSummary.cabinet(r, d) + (r.cab.enabled && r.cab.irPath.isEmpty()
                ? String.format(Locale.ROOT, "  ·  position %.0f %%  ·  distance %.0f cm", r.cab.micPosition * 100, r.cab.micDistance * 30) : "")
                + (r.cab.enabled ? String.format(Locale.ROOT, "  ·  level %+.1f dB", r.cab.levelDb) : "")));

        Button rename = Controls.button("Rename", Icons.EDIT);
        rename.setOnAction(e -> rename(p));
        Button edit = Controls.button("Details", Icons.LYRICS);
        edit.setTooltip(new Tooltip("Change category, description and tags"));
        edit.setOnAction(e -> editDetails(p));
        Button duplicate = Controls.button("Duplicate", Icons.COPY);
        duplicate.setOnAction(e -> duplicate(p));
        Button export = Controls.button("Export...", Icons.EXPORT);
        export.setOnAction(e -> export(p));
        Button delete = Controls.button("Delete", Icons.TRASH);
        delete.getStyleClass().add("danger");
        delete.setOnAction(e -> delete(p));
        for (Button b : new Button[] {rename, edit, delete}) {
            b.setDisable(p.builtIn());
            if (p.builtIn()) b.setTooltip(new Tooltip("Built-in presets are read-only. Duplicate it to get your own copy."));
        }
        FlowPane actions = new FlowPane(6, 6, duplicate, export, rename, edit, delete);
        detail.getChildren().addAll(Controls.heading("Manage"), actions);
        if (p.builtIn()) {
            Label hint = Controls.caption("Built-in presets cannot be changed. Duplicate one, or load it and use Save as, to make it yours.");
            hint.getStyleClass().add("faint");
            detail.getChildren().add(hint);
        }
    }

    private static String settings(List<ParamDesc> params, java.util.Map<String, Float> values) {
        StringJoiner joiner = new StringJoiner("  ·  ");
        for (ParamDesc param : params) {
            Float v = values.get(param.id());
            if (v == null || (param.isToggle() && v < 0.5f)) continue;
            joiner.add(param.isToggle() ? param.name() : param.name() + " " + EffectCatalog.format(param, v));
        }
        return joiner.toString();
    }

    // ------------------------------------------------------------------ actions
    private void load(Preset p) {
        if (!rig.loadPreset(p.id())) {
            shell().error("The preset no longer exists.");
            return;
        }
        shell().show("guitar");
        shell().toast("Loaded \"" + p.name() + "\" into rig " + rig.activeSlot() + ". Undo brings the previous rig back.", Shell.ToastKind.SUCCESS);
    }

    private void rename(Preset p) {
        Dialogs.prompt(shell().window(), "Rename preset", "New name:", p.name()).ifPresent(name -> attempt("The preset could not be renamed", () -> {
            Preset renamed = presets.rename(p.id(), name);
            select(renamed.id());
        }));
    }

    private void duplicate(Preset p) {
        Dialogs.prompt(shell().window(), "Duplicate preset", "Name of the copy:", presets.uniqueName(p.name() + " copy"))
                .ifPresent(name -> attempt("The preset could not be duplicated", () -> {
                    Preset copy = presets.duplicate(p.id(), name);
                    select(copy.id());
                    shell().toast("\"" + copy.name() + "\" is in My presets", Shell.ToastKind.SUCCESS);
                }));
    }

    private void editDetails(Preset p) {
        PresetDialogs.ask(shell().window(), "Preset details", "Apply", new PresetDialogs.Details(p.name(), p.category(), p.description(), p.tags()),
                presets.categories(), false).ifPresent(details -> attempt("The preset could not be changed",
                () -> presets.updateDetails(p.id(), details.category(), details.description(), details.tags())));
    }

    private void delete(Preset p) {
        if (!Dialogs.confirm(shell().window(), "Delete preset", "Delete \"" + p.name() + "\"? This cannot be undone."
                + (p.id().equals(rig.currentPresetId()) ? "\n\nIt is loaded right now: the live rig stays as it is, but is no longer linked to a preset." : ""), "Delete")) return;
        attempt("The preset could not be deleted", () -> presets.delete(p.id()));
    }

    private void attempt(String failureTitle, Runnable action) {
        try {
            action.run();
        } catch (PresetException e) {
            Dialogs.error(shell().window(), failureTitle, e.getMessage());
        }
    }

    private void select(String id) {
        refreshAll();
        for (Preset p : list.getItems()) {
            if (p.id().equals(id)) {
                list.getSelectionModel().select(p);
                list.scrollTo(p);
                return;
            }
        }
        // the new preset is hidden by the current filter: show everything
        search.clear();
        filters.getSelectionModel().select(0);
        for (Preset p : list.getItems()) if (p.id().equals(id)) list.getSelectionModel().select(p);
    }

    private void export(Preset p) {
        String suggested = p.name().replaceAll("[\\\\/:*?\"<>|]", "_") + PresetFile.EXTENSION;
        Dialogs.saveFile(shell().window(), "Export preset", lastDirectory, suggested, PRESET_FILES).ifPresent(chosen -> {
            Path file = chosen.getFileName().toString().contains(".") ? chosen : chosen.resolveSibling(chosen.getFileName() + PresetFile.EXTENSION);
            lastDirectory = file.getParent();
            Fx.then(context.executors().onIo(() -> {
                presets.exportPreset(p.id(), file);
                return file;
            }), written -> shell().toast("Exported \"" + p.name() + "\" to " + written.getFileName()
                    + (p.rig().cab.irPath.isEmpty() ? "" : ". The impulse response file is not part of the preset file."), Shell.ToastKind.SUCCESS),
                    error -> Dialogs.error(shell().window(), "The preset could not be exported", String.valueOf(error.getMessage())));
        });
    }

    private void importFiles() {
        List<Path> files = Dialogs.openFiles(shell().window(), "Import presets", lastDirectory, PRESET_FILES);
        if (files.isEmpty()) return;
        lastDirectory = files.get(0).getParent();
        record Outcome(List<PresetService.ImportResult> imported, List<String> failures) {}
        Fx.then(context.executors().onIo(() -> {
            Outcome outcome = new Outcome(new ArrayList<>(), new ArrayList<>());
            for (Path file : files) {
                try {
                    outcome.imported().add(presets.importPreset(file));
                } catch (Exception e) {
                    outcome.failures().add(file.getFileName() + ": " + e.getMessage());
                }
            }
            return outcome;
        }), outcome -> {
            StringBuilder report = new StringBuilder();
            for (PresetService.ImportResult r : outcome.imported()) {
                if (r.repairs().isEmpty()) continue;
                report.append("\"").append(r.preset().name()).append("\" was adjusted:\n");
                for (String repair : r.repairs()) report.append("   • ").append(repair).append('\n');
                report.append('\n');
            }
            if (!outcome.failures().isEmpty()) {
                report.append("Not imported:\n");
                for (String failure : outcome.failures()) report.append("   • ").append(failure).append('\n');
            }
            if (!outcome.imported().isEmpty()) {
                select(outcome.imported().get(outcome.imported().size() - 1).preset().id());
                shell().toast(outcome.imported().size() == 1 ? "Imported \"" + outcome.imported().get(0).preset().name() + "\""
                        : "Imported " + outcome.imported().size() + " presets", Shell.ToastKind.SUCCESS);
            }
            if (report.length() > 0) {
                if (outcome.imported().isEmpty()) Dialogs.error(shell().window(), "Nothing was imported", report.toString().trim());
                else Dialogs.info(shell().window(), "Import report", report.toString().trim());
            }
        }, error -> Dialogs.error(shell().window(), "The import failed", String.valueOf(error.getMessage())));
    }

    // ------------------------------------------------------------------ list cell
    private final class PresetCell extends ListCell<Preset> {
        private final Button star = new Button();
        private final Label name = new Label(), chain = new Label(), category = Controls.chip("", "accent"), kind = Controls.chip("", ""),
                loaded = Controls.chip("LOADED", "ok");
        private final HBox content;

        PresetCell() {
            star.getStyleClass().addAll("icon-button", "favourite-button");
            star.setFocusTraversable(false);
            star.setOnAction(e -> {
                Preset p = getItem();
                if (p != null) presets.setFavourite(p.id(), !p.favourite());
            });
            name.getStyleClass().add("preset-row-name");
            chain.getStyleClass().add("caption");
            chain.setMinWidth(0);
            name.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
            HBox top = new HBox(8, name, category, kind, loaded);
            top.setAlignment(Pos.CENTER_LEFT);
            VBox text = new VBox(2, top, chain);
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            content = new HBox(8, star, text);
            content.setAlignment(Pos.CENTER_LEFT);
            setPrefWidth(0);  // the row follows the list's width instead of the longest chain text
        }

        @Override
        protected void updateItem(Preset p, boolean empty) {
            super.updateItem(p, empty);
            if (empty || p == null) {
                setGraphic(null);
                return;
            }
            star.setGraphic(Icons.of(p.favourite() ? Icons.HEART : Icons.HEART_OUTLINE, 14));
            star.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("on"), p.favourite());
            star.setTooltip(new Tooltip(p.favourite() ? "Remove from favourites" : "Add to favourites"));
            name.setText(p.name());
            category.setText(p.category().toUpperCase(Locale.ROOT));
            Fx.setShown(category, !p.category().isEmpty());
            kind.setText(p.builtIn() ? "BUILT-IN" : "USER");
            Fx.setShown(loaded, p.id().equals(rig.currentPresetId()));
            chain.setText(RigSummary.chain(p.rig(), d));
            setGraphic(content);
        }
    }

    // ------------------------------------------------------------------ verification screenshots
    @Override
    public List<String> screenshotStates() { return List.of("search", "user-preset"); }

    @Override
    public void showScreenshotState(String state) {
        content();
        filters.getSelectionModel().select(0);
        if (state.equals("search")) {
            search.setText("delay");
        } else if (state.equals("user-preset")) {
            search.clear();
            for (Filter f : filters.getItems()) if (f.kind() == Filter.Kind.USER) filters.getSelectionModel().select(f);
            if (!list.getItems().isEmpty()) list.getSelectionModel().select(0);
        }
    }
}
