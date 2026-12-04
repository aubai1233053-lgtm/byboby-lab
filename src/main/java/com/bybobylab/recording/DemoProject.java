package com.bybobylab.recording;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.guitar.model.RigModel;
import com.bybobylab.projects.AudioFiles;
import com.bybobylab.projects.Clip;
import com.bybobylab.projects.Project;
import com.bybobylab.projects.ProjectService;
import com.bybobylab.projects.ProjectStore;
import com.bybobylab.projects.Track;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Random;
import java.util.UUID;

/**
 * The sample project of demo mode ({@code -Dbybobylab.demo=true}): four tracks of generated audio - a drum
 * pattern, a bass line, a plucked rhythm part with two takes and a DI, a lead line - with a loop region,
 * so that the timeline and mixer can be checked without real recordings. Everything is synthesised here
 * and written as WAV; nothing is created outside demo mode.
 */
final class DemoProject {
    private DemoProject() {}

    static final String NAME = "Demo Session";
    private static final int RATE = 44100;
    private static final double TEMPO = 120.0, BEAT = 60.0 / TEMPO;

    /** Returns the folder of the demo project inside {@code parent}, creating the project when it does not exist yet. */
    static Path ensure(ProjectService projects, EngineDescription description, Path parent) throws IOException {
        Path folder = parent.resolve(NAME);
        if (ProjectStore.isProjectFolder(folder)) return folder;
        Project p = projects.createProject(NAME, parent);
        p.tempo = TEMPO;
        p.beatsPerBar = 4;
        Path audio = p.audioDir();

        write(audio.resolve("Drums.wav"), drums(8), drums(8));
        float[] bass = bass(16);
        write(audio.resolve("Bass.wav"), bass, bass);
        float[] di1 = rhythm(16, 0), di2 = rhythm(16, 1);
        write(audio.resolve("Rhythm Guitar take 01 DI.wav"), di1);
        write(audio.resolve("Rhythm Guitar take 02 DI.wav"), di2);
        write(audio.resolve("Rhythm Guitar take 01.wav"), amp(di1, 0), amp(di1, 13));
        write(audio.resolve("Rhythm Guitar take 02.wav"), amp(di2, 0), amp(di2, 13));
        float[] lead = lead();
        write(audio.resolve("Lead.wav"), lead, delay(lead, 0.011));

        Track drums = track(p, "Drums", -3.0, 0.0);
        clip(p, drums, "Drums", "Drums.wav", 0, 0, 4, 4);
        clip(p, drums, "Drums", "Drums.wav", 4, 0, 4, 4);
        clip(p, drums, "Drums", "Drums.wav", 8, 0, 4, 4);
        Clip outro = clip(p, drums, "Drums", "Drums.wav", 12, 0, 4, 4);
        outro.fadeOut = 1.0;

        Track bassTrack = track(p, "Bass", -4.5, 0.0);
        clip(p, bassTrack, "Bass", "Bass.wav", 4, 0, 4, 8);
        Clip bassOut = clip(p, bassTrack, "Bass", "Bass.wav", 8, 0, 8, 8);
        bassOut.fadeOut = 0.6;

        Track rhythm = track(p, "Rhythm Guitar", 0.0, -0.25);
        rhythm.armed = true;
        String group = UUID.randomUUID().toString();
        Clip take1 = clip(p, rhythm, "Rhythm Guitar take 1", "Rhythm Guitar take 01.wav", 0, 0, 8, 8);
        Clip take2 = clip(p, rhythm, "Rhythm Guitar take 2", "Rhythm Guitar take 02.wav", 0, 0, 8, 8);
        for (Clip c : new Clip[] {take1, take2}) {
            c.takeGroup = group;
            c.source = Clip.SOURCE_RECORDING;
            c.tone = "Clean";
        }
        take1.takeNumber = 1;
        take1.diFile = "audio/Rhythm Guitar take 01 DI.wav";
        take1.muted = true;
        take2.takeNumber = 2;
        take2.diFile = "audio/Rhythm Guitar take 02 DI.wav";
        Clip chorus = clip(p, rhythm, "Rhythm Guitar take 1", "Rhythm Guitar take 01.wav", 8, 0, 8, 8);
        chorus.diFile = "audio/Rhythm Guitar take 01 DI.wav";
        chorus.source = Clip.SOURCE_RECORDING;
        chorus.fadeOut = 0.8;

        Track leadTrack = track(p, "Lead", -6.0, 0.3);
        Clip pickup = clip(p, leadTrack, "Lead pickup", "Lead.wav", 6, 0, 2, 8);
        pickup.fadeIn = 0.05;
        pickup.fadeOut = 0.4;
        Clip solo = clip(p, leadTrack, "Lead", "Lead.wav", 8, 0, 8, 8);
        solo.fadeOut = 1.2;
        solo.gainDb = -1.5;
        RigModel rig = RigModel.defaultRig(description);
        if (description.effect("reverb").isPresent()) rig.pedals.add(RigModel.newPedal(description, "reverb"));
        rig.amp.enabled = false;
        rig.cab.enabled = false;
        leadTrack.rig = rig;

        p.loop.start = 8.0;
        p.loop.end = 12.0;
        p.loop.enabled = true;
        projects.save(p);
        return folder;
    }

    private static Track track(Project p, String name, double gainDb, double pan) {
        Track t = new Track();
        t.name = name;
        t.color = Track.PALETTE.get(p.tracks.size() % Track.PALETTE.size());
        t.gainDb = gainDb;
        t.pan = pan;
        p.tracks.add(t);
        return t;
    }

    private static Clip clip(Project p, Track t, String name, String file, double start, double offset, double length, double fileDuration) {
        Clip c = new Clip();
        c.name = name;
        c.file = "audio/" + file;
        c.start = start;
        c.offset = offset;
        c.length = length;
        c.fileDuration = fileDuration;
        t.clips.add(c);
        return c;
    }

    private static void write(Path file, float[]... channels) throws IOException { AudioFiles.writeWav16(file, channels, RATE); }

    // ------------------------------------------------------------------ synthesis
    private static float[] buffer(double beats) { return new float[(int) Math.round(beats * BEAT * RATE)]; }

    /** Kick on 1 and 3, snare on 2 and 4, hi-hat on every eighth: the rhythmic bursts. */
    private static float[] drums(int beats) {
        float[] out = buffer(beats);
        Random noise = new Random(7);
        for (int b = 0; b < beats * 2; b++) {
            int at = (int) Math.round(b * BEAT / 2 * RATE);
            boolean onBeat = b % 2 == 0;
            int beat = b / 2;
            if (onBeat && beat % 2 == 0) {  // kick: a sine sweeping down
                double phase = 0;
                for (int i = 0; i < RATE * 0.28 && at + i < out.length; i++) {
                    double t = (double) i / RATE;
                    phase += 2 * Math.PI * (48 + 110 * Math.exp(-t * 32)) / RATE;
                    out[at + i] += (float) (0.85 * Math.sin(phase) * Math.exp(-t * 11));
                }
            }
            if (onBeat && beat % 2 == 1) {  // snare: noise over a short tone
                for (int i = 0; i < RATE * 0.16 && at + i < out.length; i++) {
                    double t = (double) i / RATE;
                    out[at + i] += (float) ((0.5 * (noise.nextDouble() * 2 - 1) + 0.3 * Math.sin(2 * Math.PI * 190 * t)) * Math.exp(-t * 26));
                }
            }
            double previous = 0;
            for (int i = 0; i < RATE * 0.04 && at + i < out.length; i++) {  // hat: differentiated noise
                double n = noise.nextDouble() * 2 - 1;
                out[at + i] += (float) ((n - previous) * (onBeat ? 0.16 : 0.10) * Math.exp(-(double) i / RATE * 110));
                previous = n;
            }
        }
        return out;
    }

    private static float[] bass(int beats) {
        float[] out = buffer(beats);
        double[] roots = {41.2, 41.2, 65.4, 65.4, 49.0, 49.0, 73.4, 55.0};  // E1 E1 C2 C2 G1 G1 D2 A1 - one per two beats
        for (int e = 0; e < beats * 2; e++) {
            double hz = roots[(e / 4) % roots.length] * (e % 4 == 3 ? 1.5 : 1.0);
            int at = (int) Math.round(e * BEAT / 2 * RATE), len = (int) (BEAT / 2 * RATE * 0.92);
            for (int i = 0; i < len && at + i < out.length; i++) {
                double t = (double) i / RATE, w = 2 * Math.PI * hz * t;
                double env = Math.min(1.0, t * 220) * Math.exp(-t * 4.5) * Math.min(1.0, (len - i) / 300.0);
                out[at + i] += (float) (0.55 * env * (Math.sin(w) + 0.35 * Math.sin(2 * w) + 0.15 * Math.sin(3 * w)));
            }
        }
        return out;
    }

    /** A plucked string (Karplus-Strong) added to {@code out}: the guitar-like decaying tone. */
    private static void pluck(float[] out, double atSeconds, double hz, double seconds, double level, long seed) {
        int period = Math.max(2, (int) Math.round(RATE / hz));
        float[] line = new float[period];
        Random r = new Random(seed);
        for (int i = 0; i < period; i++) line[i] = (float) (r.nextDouble() * 2 - 1);
        int at = (int) Math.round(atSeconds * RATE), n = (int) (seconds * RATE);
        for (int i = 0, k = 0; i < n && at + i < out.length; i++) {
            float s = line[k];
            int next = (k + 1) % period;
            line[k] = 0.996f * 0.5f * (s + line[next]);
            k = next;
            out[at + i] += (float) (s * level * Math.min(1.0, (n - i) / 400.0));
        }
    }

    /** Arpeggiated chords; {@code variation} changes the picking pattern so the two takes differ. */
    private static float[] rhythm(int beats, int variation) {
        float[] out = buffer(beats);
        double[][] chords = {{82.4, 123.5, 164.8, 196.0}, {65.4, 130.8, 164.8, 196.0}, {98.0, 123.5, 146.8, 196.0}, {73.4, 110.0, 146.8, 185.0}};
        int[][] patterns = {{0, 2, 1, 3, 2, 1, 3, 2}, {0, 1, 2, 3, 3, 2, 1, 0}};
        for (int e = 0; e < beats * 2; e++) {
            double[] chord = chords[(e / 8) % chords.length];
            int string = patterns[variation % patterns.length][e % 8];
            double swing = variation == 1 && e % 2 == 1 ? 0.012 : 0.0;
            pluck(out, e * BEAT / 2 + swing, chord[string], 0.9, e % 8 == 0 ? 0.5 : 0.36, 31L * e + variation);
        }
        return out;
    }

    private static float[] lead() {
        float[] out = buffer(16);
        double[] notes = {329.6, 392.0, 440.0, 493.9, 440.0, 392.0, 329.6, 293.7, 329.6, 392.0, 493.9, 587.3, 493.9, 440.0, 392.0, 329.6};
        for (int i = 0; i < notes.length; i++) pluck(out, i * BEAT, notes[i], i % 4 == 3 ? 1.6 : 0.8, 0.5, 900 + i);
        return out;
    }

    /** A crude amplifier for the "processed" file: soft clipping, a little low-pass, and an optional delay in samples for width. */
    private static float[] amp(float[] in, int delaySamples) {
        float[] out = new float[in.length];
        double low = 0;
        for (int i = 0; i < in.length; i++) {
            double x = i >= delaySamples ? in[i - delaySamples] : 0.0;
            low += 0.35 * (Math.tanh(x * 3.2) - low);
            out[i] = (float) (low * 0.8);
        }
        return out;
    }

    private static float[] delay(float[] in, double seconds) {
        int d = (int) (seconds * RATE);
        float[] out = new float[in.length];
        for (int i = d; i < in.length; i++) out[i] = in[i - d];
        return out;
    }
}
