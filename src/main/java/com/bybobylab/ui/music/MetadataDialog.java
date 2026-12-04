package com.bybobylab.ui.music;

import com.bybobylab.library.Track;
import com.bybobylab.library.TrackTags;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Dialogs;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.TextFormatter;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * The "Edit tags" dialog. For one track every tag can be edited; for several tracks only the tags that are
 * typically shared (artist, album, album artist, genre, year) - a field left untouched keeps each track's own
 * value.
 */
final class MetadataDialog {
    private static final String KEEP = "(keep)";

    private MetadataDialog() {}

    /**
     * Shows the dialog.
     *
     * @return for each track its new tags, or empty when the dialog was cancelled
     */
    static Optional<Function<Track, TrackTags>> show(Window owner, List<Track> tracks) {
        if (tracks.isEmpty()) return Optional.empty();
        boolean single = tracks.size() == 1;
        Track first = tracks.get(0);

        TextField title = field(first.title(), false), artist = shared(tracks, Track::artist), album = shared(tracks, Track::album),
                albumArtist = shared(tracks, Track::albumArtist), genre = shared(tracks, Track::genre),
                number = field(first.trackNumber() > 0 ? Integer.toString(first.trackNumber()) : "", true),
                year = shared(tracks, t -> t.year() > 0 ? Integer.toString(t.year()) : "");
        digitsOnly(year);

        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(8);
        ColumnConstraints labels = new ColumnConstraints();
        labels.setMinWidth(96);
        ColumnConstraints fields = new ColumnConstraints();
        fields.setHgrow(Priority.ALWAYS);
        fields.setPrefWidth(340);
        grid.getColumnConstraints().addAll(labels, fields);
        int row = 0;
        if (single) grid.addRow(row++, label("Title"), title);
        grid.addRow(row++, label("Artist"), artist);
        grid.addRow(row++, label("Album"), album);
        grid.addRow(row++, label("Album artist"), albumArtist);
        grid.addRow(row++, label("Genre"), genre);
        if (single) grid.addRow(row++, label("Track number"), number);
        grid.addRow(row, label("Year"), year);

        Label hint = Controls.caption(single
                ? "The tags are written into the file where its format allows it, and always stored in the library.\n" + first.path()
                : "Fields showing \"" + KEEP + "\" differ between the tracks; leave them untouched to keep each track's own value.");
        hint.setMaxWidth(450);
        VBox content = new VBox(14, grid, hint);
        content.setPadding(new Insets(16, 18, 6, 18));

        Dialog<ButtonType> dialog = Dialogs.style(new Dialog<ButtonType>(), owner);
        dialog.setTitle("Edit tags");
        dialog.setHeaderText(single ? "Edit tags" : "Edit tags of " + tracks.size() + " tracks");
        ButtonType save = new ButtonType("Save", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(save, ButtonType.CANCEL);
        dialog.getDialogPane().setContent(content);
        Platform.runLater((single ? title : artist)::requestFocus);
        if (dialog.showAndWait().filter(b -> b == save).isEmpty()) return Optional.empty();

        if (single) {
            TrackTags tags = new TrackTags(title.getText(), artist.getText(), album.getText(), albumArtist.getText(), genre.getText(),
                    parse(number.getText()), parse(year.getText()));
            return Optional.of(t -> tags);
        }
        String newArtist = edited(artist), newAlbum = edited(album), newAlbumArtist = edited(albumArtist), newGenre = edited(genre), newYear = edited(year);
        return Optional.of(t -> new TrackTags(t.title(), newArtist != null ? newArtist : t.artist(), newAlbum != null ? newAlbum : t.album(),
                newAlbumArtist != null ? newAlbumArtist : t.albumArtist(), newGenre != null ? newGenre : t.genre(), t.trackNumber(),
                newYear != null ? parse(newYear) : t.year()));
    }

    private static Label label(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("form-label");
        return l;
    }

    private static TextField field(String value, boolean digits) {
        TextField f = new TextField(value);
        if (digits) digitsOnly(f);
        return f;
    }

    /** A field for a tag of several tracks: pre-filled when they all agree, otherwise empty with a "(keep)" prompt. */
    private static TextField shared(List<Track> tracks, Function<Track, String> value) {
        String first = value.apply(tracks.get(0));
        boolean same = tracks.stream().allMatch(t -> value.apply(t).equals(first));
        TextField f = new TextField(same ? first : "");
        if (!same) f.setPromptText(KEEP);
        f.getProperties().put(KEEP, !same);
        return f;
    }

    /** The new value of a shared field, or null when a mixed field was left untouched. */
    private static String edited(TextField field) {
        boolean mixed = Boolean.TRUE.equals(field.getProperties().get(KEEP));
        return mixed && field.getText().isBlank() ? null : field.getText();
    }

    private static void digitsOnly(TextField field) {
        field.setTextFormatter(new TextFormatter<String>(change -> change.getControlNewText().matches("\\d{0,4}") ? change : null));
    }

    private static int parse(String digits) {
        try {
            return digits == null || digits.isBlank() ? 0 : Integer.parseInt(digits.strip());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
