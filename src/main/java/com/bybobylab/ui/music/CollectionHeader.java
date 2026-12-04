package com.bybobylab.ui.music;

import com.bybobylab.ui.controls.Controls;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * The banner above the tracks of an album, artist, genre or playlist: cover, a small caption saying what it
 * is, its name, a summary line and the action buttons.
 */
final class CollectionHeader extends HBox {
    private final ArtworkView artwork;
    private final Label caption = Controls.heading("");
    private final Label name = new Label();
    private final Label summary = new Label();
    private final HBox actions = new HBox(8);

    CollectionHeader(MusicUi ui, double artworkSize) {
        getStyleClass().add("collection-header");
        setAlignment(Pos.CENTER_LEFT);
        artwork = new ArtworkView(ui.artwork, artworkSize);
        name.getStyleClass().add("collection-name");
        name.setMinWidth(0);
        summary.getStyleClass().add("caption");
        actions.setAlignment(Pos.CENTER_LEFT);
        VBox text = new VBox(4, caption, name, summary, Controls.gap(4), actions);
        text.setAlignment(Pos.CENTER_LEFT);
        text.setMinWidth(0);
        HBox.setHgrow(text, Priority.ALWAYS);
        getChildren().addAll(artwork, text);
    }

    void show(String captionText, String nameText, String summaryText, String artworkKey) {
        caption.setText(captionText.toUpperCase());
        name.setText(nameText);
        summary.setText(summaryText);
        artwork.show(artworkKey);
    }

    void setActions(Node... nodes) { actions.getChildren().setAll(nodes); }
}
