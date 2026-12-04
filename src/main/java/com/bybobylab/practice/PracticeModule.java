package com.bybobylab.practice;

import com.bybobylab.app.AppContext;
import com.bybobylab.app.Module;
import com.bybobylab.audio.AudioDeviceService;
import com.bybobylab.database.Migration;
import com.bybobylab.tuner.TunerService;
import com.bybobylab.ui.Workspace;
import com.bybobylab.ui.practice.PracticeWorkspace;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Practice mode: backing track + independently processed guitar + takes. Contributes the PRACTICE workspace. */
public final class PracticeModule implements Module {
    private static final Logger LOG = Logger.getLogger(PracticeModule.class.getName());
    private PracticeService service;
    private PracticeTakeRepository repository;
    private DrumService drums;
    private LooperService looper;

    @Override public String id() { return "practice"; }

    @Override public List<Migration> migrations() { return PracticeTakeRepository.MIGRATIONS; }

    @Override
    public void start(AppContext context) {
        repository = new PracticeTakeRepository(context.database());
        service = new PracticeService(context.engine(), context.settings(), repository, context.executors());
        context.register(PracticeService.class, service);
        drums = new DrumService(context.engine(), context.settings(), service);
        looper = new LooperService(context.engine(), context.settings(), context.executors());
        context.register(DrumService.class, drums);
        context.register(LooperService.class, looper);
        TunerService.of(context);  // shared with GUITAR when that module is present
        // after a device (re)start the engine has forgotten speed, loop, metronome, drums and looper settings
        context.events().subscribe(AudioDeviceService.EngineStarted.class, e -> {
            if (service.isActive()) service.activate();
            if (drums.isActive()) drums.activate();
            if (looper.isActive()) looper.activate();
        });
    }

    @Override
    public List<Workspace> createWorkspaces(AppContext context) {
        PracticeHost host = PracticeHosts.create(context);
        if (AppContext.demoMode()) seedDemo(context, host);
        return List.of(new PracticeWorkspace(context, service, host, drums, looper, TunerService.of(context)));

    }

    /** Demo mode only: a generated backing track and two entries in the history, so the screen is not empty. */
    private void seedDemo(AppContext context, PracticeHost host) {
        try {
            if (!repository.all().isEmpty()) return;
            Path dir = context.paths().home().resolve("demo-practice");
            Path backing = writeDemoWav(dir.resolve("Demo Backing Track.wav"), 24.0, new double[] {110, 146.83, 164.81, 130.81});
            Path take1 = writeDemoWav(dir.resolve("take-1_guitar.wav"), 9.0, new double[] {329.63, 392.0, 440.0});
            Path take2 = writeDemoWav(dir.resolve("take-2_guitar.wav"), 14.0, new double[] {246.94, 329.63, 293.66});
            long now = System.currentTimeMillis();
            repository.insert(new PracticeTake(0, now - 86_400_000L, "Demo Backing Track", backing, 2.0, 1.0, 9.0, take1, null, "Classic Rock", 0.012, "first pass"));
            repository.insert(new PracticeTake(0, now - 3_600_000L, "Demo Backing Track", backing, 8.0, 0.75, 14.0, take2, null, "Lead Sustain", 0.012, "solo section, slowed down"));
            host.cue(new PracticeHost.BackingTrack(backing, "Demo Backing Track", "Byboby-lab", 24.0));
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.WARNING, "Demo content for practice could not be created", e);
        }
    }

    private static Path writeDemoWav(Path file, double seconds, double[] notes) throws IOException {
        int rate = 44100, frames = (int) (seconds * rate);
        ByteBuffer b = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes()).putInt(36 + frames * 2).put("WAVE".getBytes()).put("fmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(rate).putInt(rate * 2).putShort((short) 2).putShort((short) 16).put("data".getBytes()).putInt(frames * 2);
        int noteFrames = rate / 2;
        for (int i = 0; i < frames; i++) {
            double hz = notes[(i / noteFrames) % notes.length], t = (i % noteFrames) / (double) rate;
            double v = Math.exp(-t * 5.0) * (Math.sin(2 * Math.PI * hz * t) + 0.4 * Math.sin(4 * Math.PI * hz * t)) * 0.45;
            b.putShort((short) Math.round(v * 32767));
        }
        Files.createDirectories(file.getParent());
        Files.write(file, b.array());
        return file;
    }
}
