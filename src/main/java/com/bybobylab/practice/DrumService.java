package com.bybobylab.practice;

import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.EngineDescription.DrumPatternDesc;
import com.bybobylab.settings.SettingsService;
import java.util.List;

/**
 * Practice drums: a synthesized drum kit playing one of the engine's patterns at the practice tempo
 * ({@link PracticeService#tempo()}). Pattern, level and fills are remembered; the drums themselves always
 * start stopped and stop when the practice workspace is left. They are heard, never recorded.
 */
public final class DrumService {
    static final String KEY_PATTERN = "practice.drums.pattern", KEY_DB = "practice.drums.db", KEY_FILLS = "practice.drums.fills";
    public static final double MIN_DB = -30, MAX_DB = 6;

    private final AudioEngine engine;
    private final SettingsService settings;
    private final PracticeService practice;
    private volatile boolean on, active;

    public DrumService(AudioEngine engine, SettingsService settings, PracticeService practice) {
        this.engine = engine;
        this.settings = settings;
        this.practice = practice;
    }

    public List<DrumPatternDesc> patterns() { return engine.description().drums(); }

    public boolean available() { return !patterns().isEmpty(); }

    public DrumPatternDesc pattern() {
        List<DrumPatternDesc> list = patterns();
        if (list.isEmpty()) return null;
        String id = settings.getString(KEY_PATTERN, list.get(0).id());
        return list.stream().filter(p -> p.id().equals(id)).findFirst().orElse(list.get(0));
    }

    public void setPattern(String id) {
        if (patterns().stream().noneMatch(p -> p.id().equals(id))) return;
        settings.put(KEY_PATTERN, id);
        apply();
    }

    public double volumeDb() { return Math.max(MIN_DB, Math.min(MAX_DB, settings.getDouble(KEY_DB, -6.0))); }

    public void setVolumeDb(double db) {
        settings.put(KEY_DB, Math.max(MIN_DB, Math.min(MAX_DB, db)));
        apply();
    }

    public boolean fills() { return settings.getBoolean(KEY_FILLS, true); }

    public void setFills(boolean fills) {
        settings.put(KEY_FILLS, fills);
        apply();
    }

    public boolean on() { return on; }

    /** Starts the drums from the top of a bar, or stops them. */
    public void setOn(boolean start) {
        on = start && available();
        if (on) engine.setTempo((float) practice.tempo());
        apply();
    }

    /** The practice workspace is showing (or the device restarted while it was). */
    public void activate() {
        active = true;
        apply();
    }

    /** Leaving practice stops the drums. */
    public void deactivate() {
        active = false;
        on = false;
        apply();
    }

    public boolean isActive() { return active; }

    private void apply() {
        DrumPatternDesc p = pattern();
        if (p == null) return;
        engine.drumsSet(on && active, patterns().indexOf(p), (float) volumeDb(), fills());
    }
}
