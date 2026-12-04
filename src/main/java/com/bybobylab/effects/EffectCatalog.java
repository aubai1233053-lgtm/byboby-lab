package com.bybobylab.effects;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.EngineDescription.EffectDesc;
import com.bybobylab.audio.EngineDescription.ParamDesc;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Presentation knowledge about the engine's effects: the order of the categories in the pedal browser,
 * and the explanations the inspector shows - what an effect is for, where it usually sits and what each
 * control does. Which effects and parameters exist always comes from the {@link EngineDescription}; an
 * effect or parameter without an entry here simply has no extra text.
 */
public final class EffectCatalog {
    private EffectCatalog() {}

    /** Categories in the order a signal chain is usually built. Unknown categories follow in engine order. */
    public static final List<String> CATEGORY_ORDER = List.of("Dynamics", "Drive", "Filter", "Pitch", "Modulation", "Time");

    private static final Map<String, String> CATEGORY_HINTS = Map.of(
            "Dynamics", "Control level and noise",
            "Drive", "Add gain and harmonics in front of the amplifier",
            "Filter", "Shape the frequency response",
            "Pitch", "Add or move notes",
            "Modulation", "Movement: sweeps, shimmer and pulse",
            "Time", "Echoes and space, usually after the amplifier");

    private static final Map<String, String> ABOUT = Map.ofEntries(
            Map.entry("noisegate", "Mutes the signal while you are not playing, so hum and hiss from high gain disappear in the pauses. "
                    + "Place it first, where it sees the clean guitar signal."),
            Map.entry("compressor", "Evens out the difference between soft and loud notes: clean parts sound fuller, funk sounds snappy "
                    + "and notes ring longer. Usually early in the chain."),
            Map.entry("sustainer", "Rides the gain as a note fades so that it keeps its level - long, even lead notes without more distortion."),
            Map.entry("wah", "A resonant filter that sweeps through the midrange. Rock the pedal for the classic vocal sweep, or turn up "
                    + "Sensitivity and let your picking attack open it."),
            Map.entry("overdrive", "Smooth, mid-focused soft clipping. Use it alone for break-up, or with low Drive and high Level as a boost "
                    + "that tightens a distorted amplifier."),
            Map.entry("distortion", "Hard clipping with a tight low end: a complete distorted sound on its own, even into a clean amplifier."),
            Map.entry("fuzz", "Thick, saturated, slightly uneven clipping in two stages - woolly and singing, with long sustain."),
            Map.entry("parametriceq", "Four bands, each with its own frequency, gain and width. In front of the amplifier it changes how "
                    + "the amp distorts; after it, it shapes the finished tone."),
            Map.entry("octaver", "Adds a note one octave below and / or above what you play. Tracks single notes best."),
            Map.entry("pitchshifter", "Shifts the pitch by up to an octave and mixes it with the original: harmonies, detuned doubling "
                    + "or a twelve-string shimmer."),
            Map.entry("chorus", "Two slowly detuned copies widen the sound in stereo - the shimmer of clean 80s guitars."),
            Map.entry("flanger", "A very short, sweeping delay with feedback: the metallic jet-plane whoosh."),
            Map.entry("phaser", "A chain of all-pass stages creates moving notches - a soft, swirling sweep."),
            Map.entry("tremolo", "Rhythmically turns the volume up and down, from a gentle throb to a hard chop."),
            Map.entry("delay", "Repeats what you play. Stereo ping-pong width and tempo sync to the session tempo."),
            Map.entry("reverb", "Puts the guitar in a space: Room, Hall, Spring or a very long Ambient wash."),
            Map.entry("limiter", "Catches peaks so the level never exceeds the ceiling. Useful at the very end of the chain."));

    private static final Map<String, String> PARAM_HELP = Map.ofEntries(
            // noise gate
            Map.entry("noisegate.threshold", "Level below which the gate closes. Raise it until the noise disappears between notes."),
            Map.entry("noisegate.attack", "How fast the gate opens when you start playing."),
            Map.entry("noisegate.release", "How fast it closes; longer lets notes fade naturally."),
            Map.entry("noisegate.hold", "How long it stays open after the signal falls below the threshold."),
            Map.entry("noisegate.range", "How far the closed gate turns the signal down."),
            // compressor
            Map.entry("compressor.threshold", "Level above which compression starts; lower compresses more of your playing."),
            Map.entry("compressor.ratio", "How strongly loud notes are turned down."),
            Map.entry("compressor.attack", "Reaction time; slower lets the pick attack through."),
            Map.entry("compressor.release", "How fast the gain recovers after a loud note."),
            Map.entry("compressor.knee", "How gradually compression sets in around the threshold."),
            Map.entry("compressor.makeup", "Output gain to make up for the level that compression removed."),
            // sustainer
            Map.entry("sustainer.sustain", "How much the fading note is lifted."),
            Map.entry("sustainer.sensitivity", "The input level at which sustain starts to work."),
            Map.entry("sustainer.attack", "How fast it reacts to a new note."),
            Map.entry("sustainer.release", "How fast the gain rises as the note decays."),
            Map.entry("sustainer.output", "Output level."),
            // wah
            Map.entry("wah.frequency", "Centre of the sweep range."),
            Map.entry("wah.q", "Sharpness of the resonance: higher is more vocal and nasal."),
            Map.entry("wah.sensitivity", "How much your picking attack opens the filter (auto-wah). 0 = pedal only."),
            Map.entry("wah.position", "The rocker pedal: heel down is dark, toe down is bright."),
            Map.entry("wah.mix", "Balance between the filtered and the dry signal."),
            // drives
            Map.entry("overdrive.drive", "Amount of clipping."),
            Map.entry("overdrive.tone", "Brightness of the overdriven signal."),
            Map.entry("overdrive.level", "Output level - above the middle it pushes the amplifier harder."),
            Map.entry("overdrive.blend", "Mix of driven and clean signal."),
            Map.entry("distortion.drive", "Amount of distortion."),
            Map.entry("distortion.tone", "Brightness."),
            Map.entry("distortion.level", "Output level."),
            Map.entry("distortion.blend", "Mix of distorted and clean signal."),
            Map.entry("fuzz.fuzz", "Amount of fuzz and sustain."),
            Map.entry("fuzz.tone", "From dark and woolly to bright and cutting."),
            Map.entry("fuzz.output", "Output level."),
            Map.entry("fuzz.blend", "Mix of fuzz and clean signal."),
            // octaver / pitch
            Map.entry("octaver.up", "Level of the octave above."),
            Map.entry("octaver.down", "Level of the octave below."),
            Map.entry("octaver.mix", "Balance between the octaves and the dry signal."),
            Map.entry("octaver.level", "Output level."),
            Map.entry("pitchshifter.semitones", "Interval in semitones: 12 = octave up, 7 = fifth, -12 = octave down."),
            Map.entry("pitchshifter.fine", "Fine detune in cents; a few cents at 0 semitones gives a doubling effect."),
            Map.entry("pitchshifter.mix", "Balance between the shifted and the dry signal."),
            Map.entry("pitchshifter.tracking", "Fast follows quick playing with more artefacts; Smooth is cleanest on chords."),
            // modulation
            Map.entry("chorus.rate", "Speed of the detune movement."),
            Map.entry("chorus.depth", "Amount of detune."),
            Map.entry("chorus.mix", "Balance between chorus voices and dry signal."),
            Map.entry("chorus.width", "Stereo spread of the two voices."),
            Map.entry("flanger.rate", "Sweep speed."),
            Map.entry("flanger.depth", "Sweep range."),
            Map.entry("flanger.feedback", "Resonance of the comb; negative values give a hollow tone."),
            Map.entry("flanger.manual", "Centre of the sweep (the delay time around which it moves)."),
            Map.entry("flanger.mix", "Balance between flanged and dry signal."),
            Map.entry("phaser.rate", "Sweep speed."),
            Map.entry("phaser.depth", "Sweep range."),
            Map.entry("phaser.feedback", "Emphasis of the notches."),
            Map.entry("phaser.stages", "Number of all-pass stages: more stages, more notches."),
            Map.entry("phaser.mix", "Balance between phased and dry signal."),
            Map.entry("tremolo.rate", "Speed of the volume pulse."),
            Map.entry("tremolo.depth", "How far the volume dips."),
            Map.entry("tremolo.waveform", "Sine is smooth, Triangle even, Square chops the sound."),
            // time
            Map.entry("delay.time", "Time between repeats (ignored while Sync is on)."),
            Map.entry("delay.feedback", "Number of repeats."),
            Map.entry("delay.mix", "Level of the repeats."),
            Map.entry("delay.width", "Stereo ping-pong spread of the repeats."),
            Map.entry("delay.sync", "Takes the delay time from the session tempo and Division."),
            Map.entry("delay.division", "Note value of the repeats when Sync is on."),
            Map.entry("reverb.type", "The algorithm: Room, Hall, Spring or Ambient."),
            Map.entry("reverb.size", "Size of the simulated space."),
            Map.entry("reverb.decay", "How long the reverb rings."),
            Map.entry("reverb.damping", "How quickly the high frequencies die away."),
            Map.entry("reverb.wet", "Level of the reverb."),
            Map.entry("reverb.dry", "Level of the direct signal."),
            Map.entry("reverb.predelay", "Gap before the reverb starts; keeps the attack clear."),
            Map.entry("reverb.width", "Stereo width of the reverb."),
            // limiter
            Map.entry("limiter.threshold", "Level above which limiting starts."),
            Map.entry("limiter.ceiling", "Maximum output level."),
            Map.entry("limiter.release", "How fast the gain recovers."));

    private static final Map<String, String> SHORT_LABELS = Map.of(
            "Stereo Width", "Width",
            "Octave Down", "Oct Down",
            "Octave Up", "Oct Up",
            "Sensitivity", "Sens",
            "Room Size", "Size",
            "Semitones", "Semi");

    /** The effects grouped by category, categories in {@link #CATEGORY_ORDER}, effects in engine order. */
    public static Map<String, List<EffectDesc>> byCategory(EngineDescription description) {
        Map<String, List<EffectDesc>> groups = new LinkedHashMap<>();
        for (String category : CATEGORY_ORDER) groups.put(category, new ArrayList<>());
        for (EffectDesc effect : description.effects()) groups.computeIfAbsent(effect.category(), k -> new ArrayList<>()).add(effect);
        groups.values().removeIf(List::isEmpty);
        return groups;
    }

    /** One line about what a category is for, or "". */
    public static String categoryHint(String category) { return CATEGORY_HINTS.getOrDefault(category, ""); }

    /** A few sentences about an effect; falls back to the engine's own summary. */
    public static String about(EffectDesc effect) { return ABOUT.getOrDefault(effect.type(), effect.summary()); }

    /** What a control does, or "" when there is nothing to add to its name. */
    public static String paramHelp(String effectType, String paramId) {
        if (effectType.equals("parametriceq")) {
            if (paramId.endsWith("_on")) return "Switches this band in or out.";
            if (paramId.endsWith("_freq")) return "Centre frequency of the band.";
            if (paramId.endsWith("_gain")) return "Boost or cut at that frequency.";
            if (paramId.endsWith("_q")) return "Width of the band: high Q is narrow.";
        }
        return PARAM_HELP.getOrDefault(effectType + "." + paramId, "");
    }

    /** A label that fits on a pedal face ("Stereo Width" becomes "Width"); the full name stays in tooltips. */
    public static String shortLabel(ParamDesc param) { return SHORT_LABELS.getOrDefault(param.name(), param.name()); }

    /** The value range of a parameter in words: "-80 to 0 dB", "Room / Hall / Spring / Ambient", "on / off". */
    public static String range(ParamDesc param) {
        if (param.isToggle()) return "on / off";
        if (param.isChoice()) return String.join(" / ", param.choices());
        String unit = param.unit() == null || param.unit().isEmpty() ? "" : " " + param.unit();
        return number(param.min()) + " to " + number(param.max()) + unit;
    }

    /** A parameter value as the pedal shows it: "380 ms", "Hall", "on". */
    public static String format(ParamDesc param, float value) {
        if (param.isToggle()) return value > 0.5f ? "on" : "off";
        if (param.isChoice()) {
            int index = Math.max(0, Math.min(param.choices().size() - 1, Math.round(value)));
            return param.choices().isEmpty() ? number(value) : param.choices().get(index);
        }
        String unit = param.unit() == null || param.unit().isEmpty() ? "" : " " + param.unit();
        return number(value) + unit;
    }

    private static String number(float v) {
        if (Math.abs(v - Math.round(v)) < 0.005f) return Integer.toString(Math.round(v));
        if (Math.abs(v * 10 - Math.round(v * 10)) < 0.005f) return String.format(java.util.Locale.ROOT, "%.1f", v);
        return String.format(java.util.Locale.ROOT, Math.abs(v) < 10 ? "%.2f" : "%.1f", v);
    }
}
