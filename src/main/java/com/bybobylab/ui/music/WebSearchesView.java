package com.bybobylab.ui.music;

import com.bybobylab.library.WebSearchService;
import com.bybobylab.library.WebSearchService.Entry;
import com.bybobylab.library.WebSearchService.Site;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.util.List;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * The history of songs looked up on the web: the most recent search first, each one opened again in the
 * browser with a double-click. The page also holds the two choices that belong to web searches - the site
 * they are opened on, and whether a search that finds nothing in the library goes to the web by itself.
 */
final class WebSearchesView extends MusicView {
    private final MusicUi ui;
    private final ListView<Entry> list = new ListView<>();
    private final Label empty = new Label();
    private final Button clear = Controls.button("Clear history", Icons.TRASH);
    private final VBox root;
    private List<Entry> entries = List.of();
    private String filter = "";

    WebSearchesView(MusicUi ui) {
        this.ui = ui;
        setTitle("Web Searches");

        list.getStyleClass().add("web-search-list");
        list.setCellFactory(l -> new EntryCell());
        empty.setWrapText(true);
        list.setPlaceholder(empty);
        list.setOnKeyPressed(e -> {
            Entry selected = list.getSelectionModel().getSelectedItem();
            if (selected == null) return;
            if (e.getCode() == KeyCode.ENTER) ui.searchWeb(selected.query());
            else if (e.getCode() == KeyCode.DELETE) ui.change(() -> ui.webSearches.remove(selected.id()));
        });

        // --- which site
        Label with = new Label("SEARCH WITH");
        with.getStyleClass().add("status-label");
        HBox sites = new HBox();
        sites.getStyleClass().add("segmented");
        Site chosen = ui.webSearches.site();
        for (Site site : Site.values()) {
            ToggleButton button = new ToggleButton(site.label());
            button.setFocusTraversable(false);
            button.setSelected(site == chosen);
            button.setOnAction(e -> {
                ui.webSearches.setSite(site);
                // exactly one stays selected, also when the selected one is clicked again
                for (Node other : sites.getChildren()) ((ToggleButton) other).setSelected(other == button);
            });
            sites.getChildren().add(button);
        }

        // --- by itself or only on Enter
        ToggleButton automatic = Controls.ledToggle("AUTO SEARCH");
        automatic.setTooltip(new Tooltip("On: when you stop typing in the search field and nothing in your library matches, the text is searched on the web by itself.\n"
                + "Off: the web is only searched when you press Enter in the search field."));
        automatic.setSelected(ui.webSearches.automatic());
        automatic.selectedProperty().addListener((o, was, on) -> ui.webSearches.setAutomatic(on));

        clear.setOnAction(e -> {
            if (Dialogs.confirm(ui.shell.window(), "Clear history", "Forget " + (entries.size() == 1 ? "the one web search" : "all " + entries.size() + " web searches") + "?", "Clear")) ui.change(ui.webSearches::clear);
        });
        Label hint = Controls.caption("Double-click an entry to open it again.");
        hint.setMinWidth(0);
        // the stylesheet gives this kind of switch a small minimum width of its own, which a tight row would
        // squeeze it to: the box around it is what keeps its whole label
        HBox automaticBox = new HBox(automatic);
        automaticBox.setAlignment(Pos.CENTER_LEFT);
        HBox tools = new HBox(10, with, sites, automaticBox, Controls.spacer(), hint, clear);
        tools.setAlignment(Pos.CENTER_LEFT);
        for (Region r : new Region[] {with, sites, automaticBox, clear}) r.setMinWidth(Region.USE_PREF_SIZE);

        VBox.setVgrow(list, Priority.ALWAYS);
        root = new VBox(10, tools, list);
        // searches are recorded on a worker thread, by this page or by the search field
        ui.webSearches.addChangeListener(() -> Fx.run(this::refresh));
    }

    @Override Node node() { return root; }

    @Override
    void refresh() {
        ui.background(() -> ui.webSearches.history(1000), loaded -> {
            entries = loaded;
            show();
        });
    }

    @Override
    void setFilter(String query) {
        filter = query == null ? "" : query;
        show();
    }

    @Override int matchCount() { return list.getItems().size(); }

    private void show() {
        Entry selected = list.getSelectionModel().getSelectedItem();
        List<Entry> shown = entries.stream().filter(e -> WebSearchService.matches(e, filter)).toList();
        list.getItems().setAll(shown);
        if (selected != null) shown.stream().filter(e -> e.id() == selected.id()).findFirst().ifPresent(list.getSelectionModel()::select);
        empty.setText(entries.isEmpty()
                ? "No web searches yet.\nType a song in the search field above and press Enter: it is looked up in your browser and remembered here."
                : "No earlier search contains this text.\nPress Enter to search the web for it.");
        setSubtitle(entries.isEmpty() ? "Nothing searched yet"
                : filter.isBlank() ? searches(entries.size()) + ", the most recent first" : shown.size() + " of " + searches(entries.size()));
        clear.setDisable(entries.isEmpty());
    }

    private static String searches(int n) { return n == 1 ? "1 search" : n + " searches"; }

    private void copy(Entry entry) {
        ClipboardContent content = new ClipboardContent();
        content.putString(entry.query());
        Clipboard.getSystemClipboard().setContent(content);
        ui.shell.info("Copied \"" + entry.query() + "\"");
    }

    /** The searched text with a line saying when and how often, and the two buttons: open again, forget. */
    private final class EntryCell extends ListCell<Entry> {
        private final Label query = new Label(), detail = new Label();
        private final Button open = Controls.button("Open again", Icons.SEARCH), remove = Controls.iconButton(Icons.CLOSE, "Remove from the history (Delete)", 11);
        private final HBox box;

        EntryCell() {
            query.getStyleClass().add("queue-title");
            detail.getStyleClass().add("caption");
            VBox text = new VBox(1, query, detail);
            text.setAlignment(Pos.CENTER_LEFT);
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            Node icon = Icons.of(Icons.SEARCH, 15);
            icon.getStyleClass().add("dim");
            open.setFocusTraversable(false);
            open.setMinWidth(Region.USE_PREF_SIZE);
            box = new HBox(12, icon, text, open, remove);
            box.setAlignment(Pos.CENTER_LEFT);

            open.setOnAction(e -> ui.searchWeb(getItem().query()));
            remove.setOnAction(e -> {
                long id = getItem().id();
                ui.change(() -> ui.webSearches.remove(id));
            });
            setOnMouseClicked(e -> {
                if (!isEmpty() && e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2) ui.searchWeb(getItem().query());
            });
            setOnContextMenuRequested(e -> {
                if (isEmpty()) return;
                Entry entry = getItem();
                ContextMenu menu = new ContextMenu();
                for (Site site : Site.values()) menu.getItems().add(TrackActions.item("Search on " + site.label(), Icons.SEARCH, () -> ui.searchWeb(entry.query(), site)));
                menu.getItems().addAll(new SeparatorMenuItem(), TrackActions.item("Copy the text", null, () -> copy(entry)),
                        TrackActions.item("Remove from the history", Icons.CLOSE, () -> ui.change(() -> ui.webSearches.remove(entry.id()))));
                menu.show(this, e.getScreenX(), e.getScreenY());
                e.consume();
            });
        }

        @Override
        protected void updateItem(Entry entry, boolean isEmpty) {
            super.updateItem(entry, isEmpty);
            if (isEmpty || entry == null) {
                setGraphic(null);
                return;
            }
            query.setText(entry.query());
            detail.setText((entry.times() == 1 ? "Searched once" : "Searched " + entry.times() + " times") + "  ·  last on " + MusicUi.date(entry.lastSearchedAt()));
            setGraphic(box);
        }
    }
}
