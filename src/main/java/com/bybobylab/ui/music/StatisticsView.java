package com.bybobylab.ui.music;

import com.bybobylab.playback.ListeningStats;
import com.bybobylab.ui.controls.Controls;
import com.bybobylab.ui.controls.Theme;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.text.Font;
import javafx.scene.text.TextAlignment;

/**
 * Listening statistics from the play history: totals, listening time per day, and the most played tracks,
 * artists and albums - for the last week, month, quarter or all time.
 */
final class StatisticsView extends MusicView {
    private static final int[] RANGES = {7, 30, 90, 0};
    private static final String[] RANGE_NAMES = {"7 days", "30 days", "90 days", "All time"};
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);

    private final MusicUi ui;
    private final Label plays = tileValue(), time = tileValue(), tracks = tileValue(), artists = tileValue();
    private final Canvas chart = new Canvas();
    private final Label chartCaption = Controls.heading("Listening time per day");
    private final VBox topTracks = new VBox(2), topArtists = new VBox(2), topAlbums = new VBox(2);
    private final ScrollPane root;
    private int days = 30;
    private ListeningStats stats;

    StatisticsView(MusicUi ui) {
        this.ui = ui;
        setTitle("Statistics");

        ToggleGroup group = new ToggleGroup();
        HBox ranges = new HBox(6);
        ranges.setAlignment(Pos.CENTER_LEFT);
        for (int i = 0; i < RANGES.length; i++) {
            int range = RANGES[i];
            ToggleButton button = new ToggleButton(RANGE_NAMES[i]);
            button.setToggleGroup(group);
            button.setFocusTraversable(false);
            button.setSelected(range == days);
            button.setOnAction(e -> {
                button.setSelected(true);
                days = range;
                refresh();
            });
            ranges.getChildren().add(button);
        }

        HBox tiles = new HBox(12, tile("Plays", plays), tile("Listening time", time), tile("Different tracks", tracks), tile("Different artists", artists));

        Pane chartPane = new Pane(chart);
        chartPane.setMinHeight(170);
        chartPane.setPrefHeight(190);
        chart.widthProperty().bind(chartPane.widthProperty());
        chart.heightProperty().bind(chartPane.heightProperty());
        chart.widthProperty().addListener((o, a, b) -> drawChart());
        chart.heightProperty().addListener((o, a, b) -> drawChart());
        VBox chartPanel = Controls.panel(null, chartCaption, chartPane);

        GridPane rankings = new GridPane();
        rankings.setHgap(12);
        for (int i = 0; i < 3; i++) {
            ColumnConstraints column = new ColumnConstraints();
            column.setPercentWidth(100.0 / 3);
            rankings.getColumnConstraints().add(column);
        }
        rankings.addRow(0, Controls.panel("Top tracks", topTracks), Controls.panel("Top artists", topArtists), Controls.panel("Top albums", topAlbums));
        for (Node panel : rankings.getChildren()) GridPane.setValignment(panel, javafx.geometry.VPos.TOP);

        VBox page = new VBox(14, ranges, tiles, chartPanel, rankings,
                Controls.caption("A play is counted once a track has been listened to for 30 seconds or half its length."));
        page.setPadding(new Insets(0, 12, 12, 0));
        root = new ScrollPane(page);
        root.setFitToWidth(true);
        root.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
    }

    @Override Node node() { return root; }

    @Override boolean searchable() { return false; }

    @Override
    void refresh() {
        int range = days;
        ui.background(() -> ui.history.statistics(range), loaded -> {
            if (range == days) show(loaded);
        });
    }

    private void show(ListeningStats loaded) {
        stats = loaded;
        plays.setText(Integer.toString(loaded.plays()));
        time.setText(loaded.plays() == 0 ? "0 min" : MusicUi.longDuration(loaded.seconds()));
        tracks.setText(Integer.toString(loaded.tracks()));
        artists.setText(Integer.toString(loaded.artists()));
        chartCaption.setText(("Listening time per day  ·  last " + loaded.days().size() + " days").toUpperCase(Locale.ROOT));
        fill(topTracks, loaded.topTracks(), "Nothing played in this period yet.");
        fill(topArtists, loaded.topArtists(), "No artists yet.");
        fill(topAlbums, loaded.topAlbums(), "No albums yet.");
        setSubtitle(days == 0 ? "All time" : "Last " + days + " days");
        drawChart();
    }

    private static Label tileValue() {
        Label l = new Label("0");
        l.getStyleClass().add("stat-value");
        return l;
    }

    private static Node tile(String caption, Label value) {
        VBox box = new VBox(2, value, Controls.heading(caption));
        box.getStyleClass().addAll("panel", "stat-tile");
        HBox.setHgrow(box, Priority.ALWAYS);
        box.setMinWidth(90);
        box.setPrefWidth(120);   // equal preferred widths, so the four tiles share the row evenly
        box.setMaxWidth(Double.MAX_VALUE);
        return box;
    }

    /** Fills a ranking: position, name and detail, play count, and a bar proportional to the leader. */
    private static void fill(VBox box, List<ListeningStats.Ranked> ranking, String emptyText) {
        box.getChildren().clear();
        if (ranking.isEmpty()) {
            box.getChildren().add(Controls.caption(emptyText));
            return;
        }
        int most = Math.max(1, ranking.get(0).plays());
        int position = 1;
        for (ListeningStats.Ranked r : ranking) {
            Label number = new Label(Integer.toString(position++));
            number.getStyleClass().add("rank-number");
            number.setMinWidth(20);
            Label name = new Label(r.name());
            name.getStyleClass().add("rank-name");
            Label detail = new Label(r.detail().isEmpty() ? MusicUi.longDuration(r.seconds()) : r.detail());
            detail.getStyleClass().add("caption");
            VBox text = new VBox(0, name, detail);
            text.setMinWidth(0);
            HBox.setHgrow(text, Priority.ALWAYS);
            Label count = new Label(r.plays() + (r.plays() == 1 ? " play" : " plays"));
            count.getStyleClass().add("rank-count");
            count.setMinWidth(Region.USE_PREF_SIZE);
            HBox line = new HBox(10, number, text, count);
            line.setAlignment(Pos.CENTER_LEFT);
            Region bar = new Region();
            bar.getStyleClass().add("rank-bar");
            bar.setMaxWidth(Region.USE_PREF_SIZE);
            StackPane track = new StackPane(bar);
            track.setAlignment(Pos.CENTER_LEFT);
            track.getStyleClass().add("rank-bar-track");
            double share = (double) r.plays() / most;
            bar.prefWidthProperty().bind(track.widthProperty().multiply(share));
            VBox row = new VBox(4, line, track);
            row.getStyleClass().add("rank-row");
            box.getChildren().add(row);
        }
    }

    private void drawChart() {
        double w = chart.getWidth(), h = chart.getHeight();
        if (w < 20 || h < 20) return;
        GraphicsContext g = chart.getGraphicsContext2D();
        g.clearRect(0, 0, w, h);
        if (stats == null) return;
        List<ListeningStats.Day> series = stats.days();
        double left = 44, right = w - 6, top = 8, bottom = h - 22, plotW = right - left, plotH = bottom - top;
        double maxMinutes = 1;
        for (ListeningStats.Day d : series) maxMinutes = Math.max(maxMinutes, d.seconds() / 60.0);
        double step = niceStep(maxMinutes / 3.0);
        double scaleMax = Math.ceil(maxMinutes / step) * step;

        g.setFont(Font.font(Theme.FONT_MONO, 10));
        g.setLineWidth(1);
        g.setTextAlign(TextAlignment.RIGHT);
        for (double m = 0; m <= scaleMax + 1e-9; m += step) {
            double y = Math.round(bottom - plotH * m / scaleMax) + 0.5;
            g.setStroke(m == 0 ? Theme.LINE : Theme.LINE_SOFT);
            g.strokeLine(left, y, right, y);
            g.setFill(Theme.TEXT_FAINT);
            g.fillText(m >= 60 ? String.format(Locale.ROOT, "%.0f h", m / 60) : String.format(Locale.ROOT, "%.0f m", m), left - 6, y + 3.5);
        }
        int n = series.size();
        double slot = plotW / n, barW = Math.max(2, Math.min(26, slot * 0.68));
        int labelEvery = Math.max(1, (int) Math.ceil(46 / slot));
        g.setTextAlign(TextAlignment.CENTER);
        for (int i = 0; i < n; i++) {
            ListeningStats.Day d = series.get(i);
            double x = left + slot * (i + 0.5);
            double barH = plotH * (d.seconds() / 60.0) / scaleMax;
            if (barH > 0) {
                g.setFill(new LinearGradient(0, bottom - barH, 0, bottom, false, CycleMethod.NO_CYCLE, new Stop(0, Theme.CYAN), new Stop(1, Theme.ACCENT)));
                g.fillRoundRect(x - barW / 2, bottom - Math.max(2, barH), barW, Math.max(2, barH), 3, 3);
            }
            if ((n - 1 - i) % labelEvery == 0) {
                g.setFill(Theme.TEXT_FAINT);
                g.fillText(DAY.format(d.date()), x, h - 6);
            }
        }
        if (stats.days().stream().allMatch(d -> d.plays() == 0)) {
            g.setFill(Theme.TEXT_FAINT);
            g.setFont(Font.font(Theme.FONT_UI, 12));
            g.fillText("No listening recorded in these days", left + plotW / 2, top + plotH / 2);
        }
    }

    /** 1, 2, 5, 10, 15, 30, 60, 120 ... minutes: a readable grid spacing of at least {@code minutes}. */
    private static double niceStep(double minutes) {
        for (double step : new double[] {1, 2, 5, 10, 15, 30, 60, 120, 180, 240, 480}) if (step >= minutes) return step;
        return Math.ceil(minutes / 600) * 600;
    }
}
