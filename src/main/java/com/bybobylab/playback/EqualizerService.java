package com.bybobylab.playback;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.database.Database;
import com.bybobylab.settings.SettingKeys;
import com.bybobylab.settings.SettingsService;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The music player's graphic equalizer: band gains, preamp, on/off, factory presets and user presets.
 *
 * <p>The bands are the ones the audio engine reports ({@code description().eqFrequencies()}); every change
 * is sent to the engine immediately with {@link AudioEngine#musicSetEq} (which is lock-free and smoothed, so
 * this may be called while dragging a slider) and stored in the settings ({@code playback.eq.*}). User
 * presets live in the {@code eq_presets} table. Thread-safe.
 */
public final class EqualizerService {
    /** Band gains range from -{@value} to +{@value} dB. */
    public static final double MAX_GAIN_DB = 12.0;
    /** The preamp ranges from -{@value} to +{@value} dB. */
    public static final double MAX_PREAMP_DB = 12.0;
    /** Preset name shown while the curve does not correspond to a saved preset. */
    public static final String CUSTOM = "Custom";
    public static final String FLAT = "Flat";

    /** The factory presets, for the engine's ten bands (31 Hz ... 16 kHz). */
    public static final List<EqPreset> BUILT_IN = List.of(
            EqPreset.builtIn(FLAT, 0.0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
            EqPreset.builtIn("Rock", -3.0, 4.5, 3.5, 2.0, 0.0, -1.5, -1.0, 1.0, 3.0, 4.0, 4.5),
            EqPreset.builtIn("Metal", -4.0, 4.0, 5.5, 4.0, 0.0, -3.5, -4.5, -1.0, 3.5, 5.5, 5.0),
            EqPreset.builtIn("Jazz", -2.0, 3.0, 2.0, 1.0, 2.0, -1.5, -1.5, 0.0, 1.5, 2.5, 3.0),
            EqPreset.builtIn("Classical", -2.0, 3.5, 3.0, 2.0, 1.0, 0.0, 0.0, -0.5, -1.5, -2.5, -3.5),
            EqPreset.builtIn("Pop", -2.5, -1.5, -1.0, 0.0, 2.0, 4.0, 4.0, 2.0, 0.0, -1.0, -1.5),
            EqPreset.builtIn("Bass Boost", -5.0, 7.0, 6.0, 4.5, 2.5, 0.5, 0.0, 0.0, 0.0, 0.0, 0.0),
            EqPreset.builtIn("Vocal", -3.0, -3.0, -2.5, -1.5, 0.5, 3.0, 4.5, 4.0, 2.5, 0.5, -1.0),
            EqPreset.builtIn("Acoustic", -2.5, 3.5, 3.5, 2.5, 0.5, 1.0, 1.5, 2.5, 3.0, 2.5, 1.5));

    private final AudioEngine engine;
    private final SettingsService settings;
    private final Database db;
    private final int bands;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final Runnable settingsSubscription;

    private boolean enabled;
    private double preampDb;
    private double[] gains;
    private String presetName;
    private volatile Thread storing;

    public EqualizerService(AudioEngine engine, SettingsService settings, Database db) {
        this.engine = engine;
        this.settings = settings;
        this.db = db;
        this.bands = engine.description().eqFrequencies().size();
        readSettings();
        settingsSubscription = settings.addListener((key, value) -> {
            if (key.startsWith("playback.eq.")) onSettingsChanged();
        });
    }

    /** Stops listening to the settings. */
    public void close() { settingsSubscription.run(); }

    // ------------------------------------------------------------------ state
    /** Centre frequencies of the bands in Hz, lowest first. */
    public List<Float> frequencies() { return engine.description().eqFrequencies(); }

    public int bandCount() { return bands; }

    public synchronized boolean enabled() { return enabled; }

    public synchronized double preampDb() { return preampDb; }

    public synchronized double gain(int band) { return gains[band]; }

    public synchronized double[] gains() { return gains.clone(); }

    /** Name of the preset the current curve was loaded from, or {@link #CUSTOM} after manual changes. */
    public synchronized String presetName() { return presetName; }

    public void setEnabled(boolean on) {
        synchronized (this) {
            if (enabled == on) return;
            enabled = on;
        }
        commit();
    }

    public void setPreampDb(double db) {
        double value = clamp(db, MAX_PREAMP_DB);
        synchronized (this) {
            if (preampDb == value) return;
            preampDb = value;
            presetName = CUSTOM;
        }
        commit();
    }

    /** Sets one band; the curve becomes "Custom". */
    public void setGain(int band, double db) {
        double value = clamp(db, MAX_GAIN_DB);
        synchronized (this) {
            if (band < 0 || band >= bands || gains[band] == value) return;
            gains[band] = value;
            presetName = CUSTOM;
        }
        commit();
    }

    /** Back to the flat curve with 0 dB preamp (the on/off state is kept). */
    public void reset() { applyPreset(FLAT); }

    // ------------------------------------------------------------------ presets
    /** Factory presets followed by the user's presets (alphabetical). */
    public List<EqPreset> presets() {
        List<EqPreset> all = new ArrayList<>(BUILT_IN);
        all.addAll(userPresets());
        return all;
    }

    public Optional<EqPreset> preset(String name) {
        return presets().stream().filter(p -> p.name().equalsIgnoreCase(name == null ? "" : name.strip())).findFirst();
    }

    /**
     * Loads a preset into the equalizer.
     *
     * @throws IllegalArgumentException when no preset has that name
     */
    public void applyPreset(String name) {
        EqPreset preset = preset(name).orElseThrow(() -> new IllegalArgumentException("There is no equalizer preset named \"" + name + "\""));
        synchronized (this) {
            gains = clampAll(preset.gains(bands));
            preampDb = clamp(preset.preampDb(), MAX_PREAMP_DB);
            presetName = preset.name();
        }
        commit();
    }

    /**
     * Saves the current curve as a user preset (replacing a user preset of the same name) and selects it.
     *
     * @throws IllegalArgumentException when the name is blank, "Custom" or the name of a factory preset
     */
    public EqPreset saveUserPreset(String name) {
        String clean = validUserName(name);
        EqPreset preset;
        synchronized (this) {
            List<Double> values = new ArrayList<>(bands);
            for (double g : gains) values.add(g);
            preset = new EqPreset(clean, preampDb, values, false);
            presetName = clean;
        }
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO eq_presets (name, preamp_db, gains) VALUES (?, ?, ?) "
                    + "ON CONFLICT(name) DO UPDATE SET name = excluded.name, preamp_db = excluded.preamp_db, gains = excluded.gains")) {
                ps.setString(1, preset.name());
                ps.setDouble(2, preset.preampDb());
                ps.setString(3, EqPreset.formatGains(preset.gains(bands)));
                ps.executeUpdate();
            }
        });
        commit();
        return preset;
    }

    /**
     * @throws IllegalArgumentException when {@code oldName} is not a user preset or {@code newName} is not
     *                                  acceptable or already in use
     */
    public void renameUserPreset(String oldName, String newName) {
        EqPreset existing = userPreset(oldName);
        String clean = validUserName(newName);
        if (!clean.equalsIgnoreCase(existing.name()) && preset(clean).isPresent()) {
            throw new IllegalArgumentException("A preset named \"" + clean + "\" already exists");
        }
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("UPDATE eq_presets SET name = ? WHERE name = ?")) {
                ps.setString(1, clean);
                ps.setString(2, existing.name());
                ps.executeUpdate();
            }
        });
        synchronized (this) {
            if (presetName.equalsIgnoreCase(existing.name())) presetName = clean;
        }
        commit();
    }

    /** @throws IllegalArgumentException when {@code name} is not a user preset */
    public void deleteUserPreset(String name) {
        EqPreset existing = userPreset(name);
        db.write(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM eq_presets WHERE name = ?")) {
                ps.setString(1, existing.name());
                ps.executeUpdate();
            }
        });
        synchronized (this) {
            if (presetName.equalsIgnoreCase(existing.name())) presetName = CUSTOM;  // the curve itself stays as it is
        }
        commit();
    }

    private List<EqPreset> userPresets() {
        List<EqPreset> list = db.read(c -> {
            List<EqPreset> rows = new ArrayList<>();
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT name, preamp_db, gains FROM eq_presets")) {
                while (rs.next()) {
                    List<Double> values = new ArrayList<>(bands);
                    for (double g : EqPreset.parseGains(rs.getString(3), bands, MAX_GAIN_DB)) values.add(g);
                    rows.add(new EqPreset(rs.getString(1), rs.getDouble(2), values, false));
                }
            }
            return rows;
        });
        list.sort(Comparator.comparing(EqPreset::name, String.CASE_INSENSITIVE_ORDER));
        return list;
    }

    private EqPreset userPreset(String name) {
        return preset(name).filter(p -> !p.builtIn()).orElseThrow(() -> new IllegalArgumentException("\"" + name + "\" is not a user preset"));
    }

    private static String validUserName(String name) {
        String clean = name == null ? "" : name.strip();
        if (clean.isEmpty()) throw new IllegalArgumentException("A preset needs a name");
        if (clean.equalsIgnoreCase(CUSTOM)) throw new IllegalArgumentException("\"Custom\" is reserved for unsaved settings");
        for (EqPreset p : BUILT_IN) {
            if (p.name().equalsIgnoreCase(clean)) throw new IllegalArgumentException("\"" + p.name() + "\" is a factory preset and cannot be replaced");
        }
        return clean;
    }

    // ------------------------------------------------------------------ engine and persistence
    /** Sends the current state to the engine (after every change, and again whenever a device has been opened). */
    public void sendToEngine() {
        boolean on;
        float preamp;
        float[] values = new float[bands];
        synchronized (this) {
            on = enabled;
            preamp = (float) preampDb;
            for (int i = 0; i < bands; i++) values[i] = (float) gains[i];
        }
        engine.musicSetEq(on, preamp, values);
    }

    /** Called (on the changing thread) after the state or the preset list changed. */
    public Runnable addListener(Runnable listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    private void commit() {
        sendToEngine();
        boolean on;
        double preamp;
        String name, values;
        synchronized (this) {
            on = enabled;
            preamp = preampDb;
            name = presetName;
            values = EqPreset.formatGains(gains);
        }
        storing = Thread.currentThread();  // settings listeners run synchronously on this thread: skip our own writes
        try {
            settings.put(SettingKeys.PLAYBACK_EQ_ENABLED, on);
            settings.put(SettingKeys.PLAYBACK_EQ_PREAMP, preamp);
            settings.put(SettingKeys.PLAYBACK_EQ_GAINS, values);
            settings.put(SettingKeys.PLAYBACK_EQ_PRESET, name);
        } finally {
            storing = null;
        }
        for (Runnable l : listeners) l.run();
    }

    private synchronized void readSettings() {
        enabled = settings.getBoolean(SettingKeys.PLAYBACK_EQ_ENABLED, false);
        preampDb = clamp(settings.getDouble(SettingKeys.PLAYBACK_EQ_PREAMP, 0.0), MAX_PREAMP_DB);
        gains = EqPreset.parseGains(settings.getString(SettingKeys.PLAYBACK_EQ_GAINS, ""), bands, MAX_GAIN_DB);
        presetName = settings.getString(SettingKeys.PLAYBACK_EQ_PRESET, FLAT);
    }

    /** A playback.eq.* setting was written by someone else (for example another part of the application): adopt it. */
    private void onSettingsChanged() {
        if (storing == Thread.currentThread()) return;
        readSettings();
        sendToEngine();
        for (Runnable l : listeners) l.run();
    }

    private static double clamp(double value, double limit) { return Double.isFinite(value) ? Math.max(-limit, Math.min(limit, value)) : 0; }

    private static double[] clampAll(double[] values) {
        double[] out = Arrays.copyOf(values, values.length);
        for (int i = 0; i < out.length; i++) out[i] = clamp(out[i], MAX_GAIN_DB);
        return out;
    }
}
