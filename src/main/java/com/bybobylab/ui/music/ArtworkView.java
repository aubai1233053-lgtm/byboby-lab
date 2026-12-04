package com.bybobylab.ui.music;

import com.bybobylab.ui.controls.Icons;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Rectangle;

/** A square cover image with rounded corners; shows a disc placeholder while there is no (loaded) picture. */
final class ArtworkView extends StackPane {
    private final ArtworkImages images;
    private final ImageView view = new ImageView();
    private final double size;
    private String shownKey = "";

    ArtworkView(ArtworkImages images, double size) {
        this.images = images;
        this.size = size;
        getStyleClass().add("artwork");
        setMinSize(size, size);
        setPrefSize(size, size);
        setMaxSize(size, size);
        view.setFitWidth(size);
        view.setFitHeight(size);
        view.setPreserveRatio(true);
        view.setSmooth(true);
        double arc = Math.max(6, size * 0.06);
        Rectangle clip = new Rectangle(size, size);
        clip.setArcWidth(arc);
        clip.setArcHeight(arc);
        setClip(clip);
        getChildren().addAll(Icons.of(Icons.ALBUM, Math.max(14, size * 0.42)), view);
        getChildren().get(0).getStyleClass().add("dim");
    }

    /** Shows the cover with the given key, or the placeholder for "" / null. */
    void show(String artworkKey) {
        String key = artworkKey == null ? "" : artworkKey;
        if (key.equals(shownKey)) return;
        shownKey = key;
        Image image = images.image(key, size);
        view.setImage(image);
        view.setVisible(image != null);
    }
}
