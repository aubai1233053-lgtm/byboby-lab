package com.bybobylab.amplifier;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.audio.EngineDescription.AmpModelDesc;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Presentation knowledge about the engine's amplifier and cabinet sections: how the amplifier models
 * group into tonal categories and the explanations the inspector shows for the amplifier controls, the
 * microphones and the microphone placement. What exists always comes from the {@link EngineDescription}.
 */
public final class AmpCatalog {
    private AmpCatalog() {}

    private static final Map<String, String> PARAM_HELP = Map.of(
            "gain", "Preamp drive: how hard the tube stages are pushed. Low is clean, high saturates.",
            "bass", "Low end of the tone stack.",
            "mid", "Midrange - where the guitar sits in a mix. Low is scooped, high cuts through.",
            "treble", "High end of the tone stack.",
            "presence", "Upper-mid and high bite added in the power stage.",
            "master", "Power-stage level. The loudness in your headphones is set with the guitar monitor volume.",
            "bright", "Lets more highs through at low gain settings - sparkle for clean sounds.",
            "depth", "Low-frequency resonance of the power stage: thump for palm mutes.");

    private static final Map<String, String> MIC_HELP = Map.of(
            "Dynamic", "Tight and mid-forward with a strong bite - the standard for distorted guitars.",
            "Condenser", "Open and detailed with extended highs and lows - good for clean sounds.",
            "Ribbon", "Smooth and warm with a soft top end - tames harsh distortion.");

    /** The amplifier models grouped by tonal category, both in engine order. */
    public static Map<String, List<AmpModelDesc>> byCategory(EngineDescription description) {
        Map<String, List<AmpModelDesc>> groups = new LinkedHashMap<>();
        for (AmpModelDesc model : description.amp().models()) groups.computeIfAbsent(model.category(), k -> new ArrayList<>()).add(model);
        return groups;
    }

    /** What an amplifier control does, or "". */
    public static String paramHelp(String paramId) { return PARAM_HELP.getOrDefault(paramId, ""); }

    /** The character of a microphone type, or "". */
    public static String microphoneHelp(String microphone) { return MIC_HELP.getOrDefault(microphone, ""); }

    public static final String MIC_POSITION_HELP = "Where the microphone points: at the centre of the speaker cone the sound is bright and "
            + "focused, towards the edge it gets darker and rounder.";
    public static final String MIC_DISTANCE_HELP = "From touching the grille (direct, full low end) to about 30 cm back (more air, less bass).";
    public static final String CAB_LEVEL_HELP = "Output level of the cabinet section, -24 to +12 dB. Use it to match the loudness of presets.";
    public static final String IR_FORMATS = "Impulse responses: WAV, AIFF or FLAC, any sample rate, mono or stereo (mixed to mono). "
            + "The first 0.5 s are used.";

    /** Microphone distance (0..1) as the engine models it, in centimetres. */
    public static double micDistanceCm(double distance) { return Math.max(0, Math.min(1, distance)) * 30.0; }

    /**
     * Number of speakers and their arrangement for a cabinet's speaker configuration.
     *
     * @return {columns, rows, nominal speaker diameter in inches}; {0, 0, 0} when the configuration is not
     *         a speaker layout (the acoustic body filter)
     */
    public static int[] speakerLayout(String speakers) {
        if (speakers == null) return new int[] {0, 0, 0};
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)x(\\d+)").matcher(speakers);
        if (!m.matches()) return new int[] {0, 0, 0};
        int count = Integer.parseInt(m.group(1)), inches = Integer.parseInt(m.group(2));
        int columns = count >= 4 ? 2 : count, rows = Math.max(1, count / Math.max(1, columns));
        return new int[] {columns, rows, inches};
    }
}
