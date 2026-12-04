package com.bybobylab.ui.guitar;

import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Icons;
import com.bybobylab.ui.tuner.TunerPanel;
import com.bybobylab.ui.util.Fx;
import java.util.function.Consumer;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * The tuner shown over the GUITAR page, like the pedal browser: a dimmed backdrop (click it or press Esc to
 * close) and a panel at the top. While it is open the tuner counts as on screen, so "mute while tuning"
 * applies; closing it un-mutes the guitar.
 */
final class TunerOverlay extends StackPane {
    private final Consumer<Boolean> onShownChanged;

    TunerOverlay(TunerPanel tuner, Consumer<Boolean> onShownChanged) {
        this.onShownChanged = onShownChanged;
        getStyleClass().add("tuner-overlay");
        Fx.setShown(this, false);

        Region backdrop = new Region();
        backdrop.getStyleClass().add("browser-backdrop");
        backdrop.setOnMouseClicked(e -> close());

        Button closeButton = Controls.iconButton(Icons.CLOSE, "Close (Esc)");
        closeButton.setOnAction(e -> close());
        HBox header = new HBox(12, Controls.title("Tuner"), Controls.spacer(), closeButton);
        header.setAlignment(Pos.CENTER_LEFT);
        VBox panel = new VBox(10, header, tuner);
        panel.getStyleClass().addAll("panel", "browser-panel");
        panel.setMaxSize(640, Region.USE_PREF_SIZE);
        StackPane.setAlignment(panel, Pos.TOP_CENTER);
        StackPane.setMargin(panel, new Insets(48, 16, 16, 16));
        getChildren().addAll(backdrop, panel);
        setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                close();
                e.consume();
            }
        });
    }

    void open() {
        Fx.setShown(this, true);
        toFront();
        requestFocus();
        onShownChanged.accept(true);
    }

    void close() {
        if (!isVisible()) return;
        Fx.setShown(this, false);
        onShownChanged.accept(false);
    }

    boolean isOpen() { return isVisible(); }
}
