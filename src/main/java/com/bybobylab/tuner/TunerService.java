package com.bybobylab.tuner;

import com.bybobylab.app.AppContext;
import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.audio.AudioEngine;
import com.bybobylab.audio.AudioTypes.TunerReading;
import com.bybobylab.core.EventBus;
import com.bybobylab.settings.SettingsService;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The guitar tuner: the chosen tuning, the reference pitch, and the "mute while tuning" switch. The pitch
 * itself is detected by the engine from the guitar input ({@link AudioEngine#tunerRead()}); this service
 * says which note and which string that is and how far off.
 *
 * <p>Tuner views (GUITAR and PRACTICE) report when they open and close. While at least one is open and
 * muting is on, the live guitar is silent in the output; recordings and the looper still receive it.
 */
public final class TunerService {
    static final String KEY_TUNING = "tuner.tuning", KEY_REFERENCE = "tuner.reference", KEY_MUTE = "tuner.mute";

    /**
     * What a frequency means for the tuning: the nearest note and how far off it is (needle), and the nearest
     * string of the tuning with its target note and the distance to it ({@code string} -1 in chromatic mode).
     */
    public record Analysis(double hz, int midi, double cents, int string, int stringMidi, double stringCents) {
        /** Within 3 cents of the nearest note. */
        public boolean inTune() { return Math.abs(cents) <= 3.0; }

        /** The note heard is the target of the nearest string (not another note on the way to it). */
        public boolean onString() { return string >= 0 && midi == stringMidi; }
    }

    private final AudioEngine engine;
    private final SettingsService settings;
    private final Set<Object> openViews = ConcurrentHashMap.newKeySet();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    public TunerService(AudioEngine engine, SettingsService settings, EventBus events) {
        this.engine = engine;
        this.settings = settings;
        events.subscribe(AudioDeviceService.EngineStarted.class, e -> applyMute());  // the engine forgets everything on a restart
    }

    /** The context's tuner, created and registered on first use (GUITAR and PRACTICE share one). */
    public static synchronized TunerService of(AppContext context) {
        Optional<TunerService> existing = context.find(TunerService.class);
        if (existing.isPresent()) return existing.get();
        TunerService created = new TunerService(context.engine(), context.settings(), context.events());
        context.register(TunerService.class, created);
        return created;
    }

    // ------------------------------------------------------------------ settings
    public Tuning tuning() { return Tuning.byId(settings.getString(KEY_TUNING, "")).orElse(Tuning.standard()); }

    public void setTuning(Tuning tuning) {
        if (tuning == null || tuning.equals(tuning())) return;
        settings.put(KEY_TUNING, tuning.id());
        fire();
    }

    public double reference() { return Notes.clampReference(settings.getDouble(KEY_REFERENCE, 440.0)); }

    public void setReference(double a4) {
        double v = Math.round(Notes.clampReference(a4));
        if (v == reference()) return;
        settings.put(KEY_REFERENCE, v);
        fire();
    }

    public boolean muteWhileTuning() { return settings.getBoolean(KEY_MUTE, true); }

    public void setMuteWhileTuning(boolean on) {
        settings.put(KEY_MUTE, on);
        applyMute();
        fire();
    }

    /** Called when tuning, reference or mute change (on the thread that changed them). Returns a remover. */
    public Runnable addChangeListener(Runnable listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    private void fire() { listeners.forEach(Runnable::run); }

    // ------------------------------------------------------------------ views
    public void viewOpened(Object view) {
        openViews.add(view);
        applyMute();
    }

    public void viewClosed(Object view) {
        openViews.remove(view);
        applyMute();
    }

    public boolean anyViewOpen() { return !openViews.isEmpty(); }

    /** Whether the live guitar is muted right now. */
    public boolean muting() { return muteWhileTuning() && anyViewOpen(); }

    private void applyMute() { engine.setTunerMute(muting()); }

    // ------------------------------------------------------------------ reading
    public TunerReading read() { return engine.tunerRead(); }

    public Analysis analyse(double hz) { return analyse(hz, tuning(), reference()); }

    public static Analysis analyse(double hz, Tuning tuning, double a4) {
        double exact = Notes.midi(hz, a4);
        int midi = (int) Math.round(exact);
        double cents = Notes.cents(hz, Notes.frequency(midi, a4));
        int string = -1, stringMidi = -1;
        double stringCents = 0;
        for (int i = 0; i < tuning.strings().size(); i++) {
            int target = tuning.strings().get(i);
            double c = Notes.cents(hz, Notes.frequency(target, a4));
            if (string < 0 || Math.abs(c) < Math.abs(stringCents)) {
                string = i;
                stringMidi = target;
                stringCents = c;
            }
        }
        return new Analysis(hz, midi, cents, string, stringMidi, stringCents);
    }
}
