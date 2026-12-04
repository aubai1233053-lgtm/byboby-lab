package com.bybobylab.ui.recording;

import com.bybobylab.app.AppContext;
import com.bybobylab.projects.ProjectInfo;
import com.bybobylab.projects.ProjectService;
import com.bybobylab.recording.Studio;
import com.bybobylab.ui.Shell;
import com.bybobylab.ui.Workspace;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Dialogs;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.util.Fx;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.function.Function;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * PROJECTS: the browser of recording projects - search, sort, create, open (which switches to RECORDING),
 * duplicate, rename, delete, show the folder, and add a project folder that was copied from elsewhere.
 * Projects whose folder has disappeared stay listed as "missing" until the user removes them.
 */
public final class ProjectsWorkspace implements Workspace {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH).withZone(ZoneId.systemDefault());

    private final AppContext context;
    private final StudioUi ui;
    private final ProjectService projects;
    private VBox root;
    private VBox inspector;
    private final TableView<ProjectInfo> table = new TableView<>();
    private final TextField search = new TextField();
    private final ComboBox<String> sort = new ComboBox<>();
    private final Label count = Controls.caption("");
    private boolean showing;
    private long requests;

    public ProjectsWorkspace(AppContext context) {
        this.context = context;
        this.ui = new StudioUi(context);
        this.projects = ui.projects;
        context.events().subscribe(ProjectService.ListChanged.class, Fx.onFx(e -> { if (showing) reload(); }));
        context.events().subscribe(ProjectService.CurrentChanged.class, Fx.onFx(e -> { if (showing) reload(); }));
    }

    @Override public String id() { return "projects"; }

    @Override public String title() { return "PROJECTS"; }

    @Override public String iconPath() { return Icons.PROJECTS; }

    @Override public int order() { return 600; }

    @Override
    public void onShown() {
        showing = true;
        reload();
    }

    @Override public void onHidden() { showing = false; }

    @Override
    public Node inspector() {
        content();
        return inspector;
    }

    @Override
    public Node content() {
        if (root != null) return root;
        Button create = Controls.primaryButton("New project", Icons.PLUS);
        create.setOnAction(e -> ui.newProject());
        Button add = Controls.button("Add existing folder...", Icons.FOLDER_OPEN);
        add.setTooltip(new javafx.scene.control.Tooltip("Add a project folder that was copied from another computer or a backup to the list"));
        add.setOnAction(e -> Dialogs.chooseDirectory(ui.window(), "Choose a Byboby-lab project folder", projects.projectsFolder())
                .ifPresent(folder -> run(() -> projects.addExisting(folder), info -> ui.shell().toast("Added " + info.name(), Shell.ToastKind.SUCCESS), "The folder could not be added")));
        search.setPromptText("Search projects");
        search.getStyleClass().add("search-field");
        search.setPrefWidth(220);
        search.textProperty().addListener((o, a, b) -> reload());
        sort.getItems().setAll("Recently opened", "Name", "Last modified");
        sort.setValue("Recently opened");
        sort.valueProperty().addListener((o, a, b) -> reload());
        HBox bar = new HBox(10, Controls.title("Projects"), count, Controls.spacer(), search, sort, add, create);
        bar.setAlignment(Pos.CENTER_LEFT);

        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setPlaceholder(new Label("No projects yet. Create one with \"New project\" - it is stored in " + projects.projectsFolder() + "."));
        table.getColumns().add(nameColumn());
        table.getColumns().add(column("Last opened", 150, p -> p.lastOpened() <= 0 ? "never" : DATE.format(Instant.ofEpochMilli(p.lastOpened()))));
        table.getColumns().add(column("Modified", 150, p -> p.modified() <= 0 ? "" : DATE.format(Instant.ofEpochMilli(p.modified()))));
        table.getColumns().add(column("Length", 80, p -> Fx.time(p.lengthSeconds())));
        table.getColumns().add(column("Tracks", 60, p -> Integer.toString(p.trackCount())));
        table.getColumns().add(column("Location", 320, p -> p.folder().getParent() == null ? p.folder().toString() : p.folder().getParent().toString()));
        table.getStyleClass().add("rec-projects-table");
        table.setRowFactory(view -> {
            TableRow<ProjectInfo> row = new TableRow<>();
            row.setOnMouseClicked(e -> {
                if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2 && !row.isEmpty()) open(row.getItem());
            });
            row.setOnContextMenuRequested(e -> {
                if (!row.isEmpty()) menu(row.getItem()).show(row, e.getScreenX(), e.getScreenY());
            });
            return row;
        });
        table.getSelectionModel().selectedItemProperty().addListener((o, a, selected) -> showDetails(selected));
        table.setOnKeyPressed(e -> {
            ProjectInfo selected = table.getSelectionModel().getSelectedItem();
            if (selected == null) return;
            switch (e.getCode()) {
                case ENTER -> open(selected);
                case DELETE -> delete(selected);
                case F2 -> rename(selected);
                default -> { }
            }
        });
        VBox.setVgrow(table, Priority.ALWAYS);
        root = new VBox(12, bar, table);
        root.getStyleClass().add("workspace");
        inspector = new VBox(10);
        showDetails(null);
        return root;
    }

    private TableColumn<ProjectInfo, ProjectInfo> nameColumn() {
        TableColumn<ProjectInfo, ProjectInfo> column = new TableColumn<>("Name");
        column.setPrefWidth(280);
        column.setSortable(false);
        column.setCellValueFactory(data -> new javafx.beans.property.ReadOnlyObjectWrapper<>(data.getValue()));
        column.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(ProjectInfo item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setGraphic(null);
                    return;
                }
                Label name = new Label(item.name());
                name.getStyleClass().add("rec-project-row-name");
                HBox box = new HBox(8, Icons.of(Icons.PROJECTS, 15), name);
                box.setAlignment(Pos.CENTER_LEFT);
                if (projects.isCurrent(item.folder())) box.getChildren().add(Controls.chip("OPEN", "accent"));
                if (!item.available()) {
                    box.getChildren().add(Controls.chip("MISSING", "danger"));
                    name.getStyleClass().add("faint");
                }
                setGraphic(box);
            }
        });
        return column;
    }

    private static TableColumn<ProjectInfo, String> column(String title, double width, Function<ProjectInfo, String> value) {
        TableColumn<ProjectInfo, String> column = new TableColumn<>(title);
        column.setPrefWidth(width);
        column.setSortable(false);
        column.setCellValueFactory(data -> new ReadOnlyStringWrapper(value.apply(data.getValue())));
        return column;
    }

    // ------------------------------------------------------------------ data
    private void reload() {
        if (root == null) return;
        ProjectService.Sort order = switch (sort.getValue() == null ? "" : sort.getValue()) {
            case "Name" -> ProjectService.Sort.NAME;
            case "Last modified" -> ProjectService.Sort.MODIFIED;
            default -> ProjectService.Sort.RECENT;
        };
        String needle = search.getText();
        long request = ++requests;
        Fx.then(context.executors().onIo(() -> projects.list(order, needle)), list -> {
            if (request != requests) return;  // a newer query is on its way
            ProjectInfo selected = table.getSelectionModel().getSelectedItem();
            table.getItems().setAll(list);
            count.setText(list.size() + (list.size() == 1 ? " project" : " projects") + (needle == null || needle.isBlank() ? "" : " matching \"" + needle.trim() + "\""));
            if (selected != null) {
                for (ProjectInfo p : list) if (p.folder().equals(selected.folder())) table.getSelectionModel().select(p);
            }
            if (table.getSelectionModel().getSelectedItem() == null) {  // nothing chosen yet: start on the open project
                for (ProjectInfo p : list) if (projects.isCurrent(p.folder())) table.getSelectionModel().select(p);
            }
            showDetails(table.getSelectionModel().getSelectedItem());
        }, error -> ui.shell().error("The project list could not be read: " + StudioUi.message(error)));
    }

    private <T> void run(Callable<T> work, java.util.function.Consumer<T> done, String failureTitle) {
        Fx.then(context.executors().onIo(work), done, error -> Dialogs.error(ui.window(), failureTitle, StudioUi.message(error)));
    }

    // ------------------------------------------------------------------ actions
    private void open(ProjectInfo p) {
        if (!p.available()) {
            Dialogs.error(ui.window(), "Project not found", "The folder " + p.folder() + " no longer exists or is on a drive that is not connected. "
                    + "Reconnect the drive, or remove the entry from the list.");
            return;
        }
        ui.openProject(p.folder());
    }

    private boolean busyWithRecording(ProjectInfo p) {
        if (projects.isCurrent(p.folder()) && ui.studio.recordState() != Studio.RecordState.IDLE) {
            ui.shell().error("Stop the recording first.");
            return true;
        }
        return false;
    }

    private void duplicate(ProjectInfo p) {
        Dialogs.prompt(ui.window(), "Duplicate project", "Name of the copy (the audio is copied too)", p.name() + " copy").ifPresent(name ->
                run(() -> projects.duplicate(p.folder(), name), folder -> ui.shell().toast("Created " + folder.getFileName(), Shell.ToastKind.SUCCESS), "The project could not be duplicated"));
    }

    private void rename(ProjectInfo p) {
        if (busyWithRecording(p)) return;
        Dialogs.prompt(ui.window(), "Rename project", "New name (the project folder is renamed as well)", p.name()).ifPresent(name ->
                run(() -> projects.rename(p.folder(), name), folder -> ui.shell().toast("Renamed to " + name, Shell.ToastKind.SUCCESS), "The project could not be renamed"));
    }

    private void delete(ProjectInfo p) {
        if (busyWithRecording(p)) return;
        if (!p.available()) {
            run(() -> {
                projects.removeFromList(p.folder());
                return p;
            }, x -> { }, "The entry could not be removed");
            return;
        }
        if (!Dialogs.confirm(ui.window(), "Delete \"" + p.name() + "\"?", "The project folder\n" + p.folder() + "\nis deleted with all its recordings, exports and backups. "
                + "This cannot be undone.", "Delete project")) return;
        run(() -> {
            projects.delete(p.folder());
            return p;
        }, x -> ui.shell().toast("Deleted " + p.name(), Shell.ToastKind.INFO), "The project could not be deleted");
    }

    private ContextMenu menu(ProjectInfo p) {
        MenuItem open = item("Open", () -> open(p)), duplicate = item("Duplicate...", () -> duplicate(p)), rename = item("Rename...", () -> rename(p)),
                folder = item("Open folder", () -> ui.showInExplorer(p.folder())), remove = item("Remove from the list (keep the folder)", () -> run(() -> {
                    projects.removeFromList(p.folder());
                    return p;
                }, x -> { }, "The entry could not be removed")), delete = item("Delete...", () -> delete(p));
        for (MenuItem m : new MenuItem[] {open, duplicate, rename, folder}) m.setDisable(!p.available());
        return new ContextMenu(open, new SeparatorMenuItem(), duplicate, rename, folder, new SeparatorMenuItem(), remove, delete);
    }

    private static MenuItem item(String text, Runnable action) {
        MenuItem m = new MenuItem(text);
        m.setOnAction(e -> action.run());
        return m;
    }

    private void showDetails(ProjectInfo p) {
        if (inspector == null) return;
        if (p == null) {
            inspector.getChildren().setAll(Controls.heading("Project"), Controls.caption("Select a project to see its details. Double-click opens it in the RECORDING workspace."),
                    Controls.heading("Where projects live"), Controls.caption("New projects are created in\n" + projects.projectsFolder()
                            + "\n(Settings > General). Each project is a folder with project.json, audio, exports, presets and backups - copy the folder to move or back up a project."));
            return;
        }
        Label name = new Label(p.name());
        name.getStyleClass().add("subtitle");
        name.setWrapText(true);
        Label facts = Controls.readout(String.format(Locale.ROOT, "%d track%s   %s", p.trackCount(), p.trackCount() == 1 ? "" : "s", Fx.time(p.lengthSeconds())));
        Label dates = Controls.caption("Modified " + (p.modified() <= 0 ? "-" : DATE.format(Instant.ofEpochMilli(p.modified()))) + "\nLast opened "
                + (p.lastOpened() <= 0 ? "never" : DATE.format(Instant.ofEpochMilli(p.lastOpened()))));
        Label where = Controls.caption(p.folder().toString());
        Button open = Controls.primaryButton(projects.isCurrent(p.folder()) ? "Go to RECORDING" : "Open", Icons.MICROPHONE);
        open.setOnAction(e -> open(p));
        Button duplicate = Controls.button("Duplicate...", Icons.COPY), rename = Controls.button("Rename...", Icons.EDIT), folder = Controls.button("Open folder", Icons.FOLDER_OPEN),
                delete = Controls.button(p.available() ? "Delete..." : "Remove from the list", Icons.TRASH);
        duplicate.setOnAction(e -> duplicate(p));
        rename.setOnAction(e -> rename(p));
        folder.setOnAction(e -> ui.showInExplorer(p.folder()));
        delete.setOnAction(e -> delete(p));
        delete.getStyleClass().add("danger");
        for (Button b : List.of(open, duplicate, rename, folder, delete)) b.setMaxWidth(Double.MAX_VALUE);
        for (Button b : List.of(open, duplicate, rename, folder)) b.setDisable(!p.available());
        inspector.getChildren().setAll(Controls.heading("Project"), name, facts, dates, open, duplicate, rename, folder, delete, Controls.heading("Folder"), where);
        if (!p.available()) inspector.getChildren().add(1, Controls.chip("FOLDER MISSING", "danger"));
    }
}
