package com.bybobylab.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.AudioTypes.OfflineResult;
import com.bybobylab.audio.NullAudioEngine;
import com.bybobylab.export.ExportService.Request;
import com.bybobylab.export.ExportService.Result;
import com.bybobylab.recording.EngineStub;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The sequence of engine calls an export makes, and what happens when one of them fails or is cancelled. */
class ExportServiceTest {
    private static final String SESSION = "{\"tracks\":[]}";
    private EngineStub stub;
    private ExportService export;
    private Path dir, wav, mp3;
    private double renderRate = 48000.0;

    @BeforeEach
    void setUp(@TempDir Path temp) {
        dir = temp.resolve("exports");
        wav = dir.resolve("mix.wav");
        mp3 = dir.resolve("mix.mp3");
        stub = new EngineStub();
        export = new ExportService(stub.engine);
        // an engine that "renders": creates the requested file and reports the rate it rendered at
        stub.on("renderSession", a -> {
            write((Path) a[1], 1000);
            int requested = (int) a[2];
            return new OfflineResult(true, "", (Path) a[1], 12.5, requested > 0 ? requested : renderRate, "");
        });
        stub.on("exportMp3", a -> {
            write((Path) a[1], 100);
            return new OfflineResult(true, "", (Path) a[1], 0, 0, "");
        });
    }

    private static void write(Path file, int bytes) {
        try {
            Files.write(file, new byte[bytes]);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<String> files() throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void wavAndMp3UseOneRenderWhenTheRateSuitsTheEncoder() throws IOException {
        Result r = export.export(new Request(SESSION, wav, mp3, 24, 48000, 256, 2.0, 10.0));
        assertTrue(r.ok(), r.error());
        assertEquals(wav, r.wav());
        assertEquals(mp3, r.mp3());
        assertEquals(12.5, r.seconds());
        assertEquals(List.of("renderSession", "exportMp3"), stub.names());
        Object[] render = stub.last("renderSession").args();
        assertEquals(List.of(SESSION, wav, 48000, 24, 2.0, 10.0), List.of(render));
        assertEquals(List.of(wav, mp3, 256), List.of(stub.last("exportMp3").args()));
        assertEquals(List.of("mix.mp3", "mix.wav"), files());
        assertFalse(export.running());
        assertEquals(0f, export.progress());
    }

    @Test
    void wavOnlyAndWholeProjectRange() throws IOException {
        Result r = export.export(new Request(SESSION, wav, null, 32, 0, 192, 0.0, 0.0));
        assertTrue(r.ok(), r.error());
        assertNull(r.mp3());
        assertEquals(List.of("renderSession"), stub.names());
        assertEquals(List.of(SESSION, wav, 0, 32, 0.0, 0.0), List.of(stub.last("renderSession").args()), "rate 0 = the device rate, range 0..0 = everything");
        assertEquals(List.of("mix.wav"), files());

        // unsupported values fall back to safe ones instead of reaching the engine
        stub.clear();
        export.export(new Request(SESSION, wav, null, 20, 12345, 192, 0.0, 0.0));
        assertEquals(24, stub.last("renderSession").arg(3));
        assertEquals(0, stub.last("renderSession").arg(2));
    }

    @Test
    void mp3FromARateTheEncoderCannotTakeIsEncodedFromATemporary48kRender() throws IOException {
        renderRate = 96000.0;  // the device runs at 96 kHz
        Result r = export.export(new Request(SESSION, wav, mp3, 24, 0, 320, 0.0, 0.0));
        assertTrue(r.ok(), r.error());
        assertEquals(List.of("renderSession", "renderSession", "exportMp3"), stub.names());
        List<EngineStub.Call> renders = stub.calls("renderSession");
        assertEquals(wav, renders.get(0).arg(1));
        assertEquals(0, renders.get(0).arg(2));
        Path temporary = (Path) renders.get(1).arg(1);
        assertEquals(48000, renders.get(1).arg(2));
        assertEquals(temporary, stub.last("exportMp3").arg(0));
        assertEquals(320, stub.last("exportMp3").arg(2));
        assertEquals(List.of("mix.mp3", "mix.wav"), files(), "the temporary render is removed");
    }

    @Test
    void mp3OnlyRendersATemporaryWav() throws IOException {
        Result r = export.export(new Request(SESSION, null, mp3, 16, 44100, 0, 1.0, 3.0));
        assertTrue(r.ok(), r.error());
        assertNull(r.wav());
        assertEquals(List.of("renderSession", "exportMp3"), stub.names());
        assertEquals(48000, stub.last("renderSession").arg(2));
        assertEquals(List.of(1.0, 3.0), List.of(stub.last("renderSession").arg(4), stub.last("renderSession").arg(5)));
        assertEquals(192, stub.last("exportMp3").arg(2), "a missing bit rate becomes 192 kbps");
        assertEquals(List.of("mix.mp3"), files());
    }

    @Test
    void anUnavailableEngineIsReportedAndNothingElseIsTried() throws IOException {
        NullAudioEngine engine = new NullAudioEngine("The native audio library could not be loaded.");
        Result r = new ExportService(engine).export(new Request(SESSION, wav, mp3, 24, 48000, 192, 0.0, 0.0));
        assertFalse(r.ok());
        assertFalse(r.cancelled());
        assertTrue(r.error().contains("The native audio library could not be loaded."), r.error());
        assertEquals(List.of("renderSession"), engine.calls(), "no MP3 is attempted after a failed mixdown");
        assertTrue(files().isEmpty());
    }

    @Test
    void invalidRequestsNeverReachTheEngine() {
        assertFalse(export.export(new Request(SESSION, null, null, 24, 48000, 192, 0.0, 0.0)).ok());
        Result empty = export.export(new Request(SESSION, wav, null, 24, 48000, 192, 5.0, 5.0));
        assertFalse(empty.ok());
        assertTrue(empty.error().contains("range"), empty.error());
        assertFalse(export.export(new Request(SESSION, wav, null, 24, 48000, 192, 5.0, 2.0)).ok());
        assertTrue(stub.names().isEmpty());
    }

    @Test
    void aFailedEncodeKeepsTheFinishedWav() throws IOException {
        stub.on("exportMp3", a -> {
            write((Path) a[1], 10);  // a partial file
            return new OfflineResult(false, "The MP3 encoder is not installed", (Path) a[1], 0, 0, "");
        });
        Result r = export.export(new Request(SESSION, wav, mp3, 24, 44100, 192, 0.0, 0.0));
        assertFalse(r.ok());
        assertTrue(r.error().contains("The MP3 encoder is not installed"), r.error());
        assertEquals(wav, r.wav(), "the mixdown itself succeeded and is reported");
        assertNull(r.mp3());
        assertEquals(List.of("mix.wav"), files(), "the broken MP3 is removed, the WAV stays");

        // a failed render leaves nothing
        stub.on("renderSession", a -> new OfflineResult(false, "Writing the export failed (disk full?)", (Path) a[1], 0, 0, ""));
        Files.delete(wav);
        Result failed = export.export(new Request(SESSION, wav, mp3, 24, 44100, 192, 0.0, 0.0));
        assertTrue(failed.error().contains("disk full"), failed.error());
        assertNull(failed.wav());
        assertTrue(files().isEmpty());
    }

    @Test
    void cancelStopsTheEngineAndRemovesPartialFiles() throws IOException {
        List<Float> progress = new ArrayList<>();
        stub.on("offlineProgress", a -> 0.5f);
        stub.on("exportMp3", a -> {
            write((Path) a[1], 10);
            progress.add(export.progress());
            assertTrue(export.running());
            export.cancel();  // the user presses Cancel while the MP3 is being encoded
            return new OfflineResult(false, "Cancelled", (Path) a[1], 0, 0, "");
        });
        Result r = export.export(new Request(SESSION, wav, mp3, 24, 48000, 192, 0.0, 0.0));
        assertFalse(r.ok());
        assertTrue(r.cancelled());
        assertTrue(stub.names().contains("cancelOffline"));
        assertTrue(files().isEmpty(), "a cancelled export leaves no files: " + files());
        assertEquals(0.75f, progress.get(0), 1e-6f, "second of two steps, half done");

        // cancelling during the render: the engine is not asked to encode afterwards
        stub.clear();
        stub.on("renderSession", a -> {
            progress.add(export.progress());
            export.cancel();
            return new OfflineResult(false, "Cancelled", (Path) a[1], 0, 0, "");
        });
        assertTrue(export.export(new Request(SESSION, wav, mp3, 24, 48000, 192, 0.0, 0.0)).cancelled());
        assertFalse(stub.names().contains("exportMp3"));
        assertTrue(progress.get(1) > 0f && progress.get(1) < 0.5f, "first step of several: " + progress.get(1));
        // a new export is not affected by the earlier cancel
        stub.on("renderSession", a -> {
            write((Path) a[1], 1000);
            return new OfflineResult(true, "", (Path) a[1], 3.0, 44100.0, "Cannot load missing.wav");
        });
        Result again = export.export(new Request(SESSION, wav, null, 16, 44100, 192, 0.0, 0.0));
        assertTrue(again.ok());
        assertEquals("Cannot load missing.wav", again.warnings());
    }

    @Test
    void targetsAreNumberedInsteadOfOverwritten() throws IOException {
        Files.createDirectories(dir);
        assertEquals(dir.resolve("My Song.wav"), ExportService.uniqueTarget(dir, "My Song", "wav"));
        write(dir.resolve("My Song.wav"), 1);
        assertEquals(dir.resolve("My Song (2).wav"), ExportService.uniqueTarget(dir, "My Song", "wav"));
        write(dir.resolve("My Song (2).wav"), 1);
        assertEquals(dir.resolve("My Song (3).wav"), ExportService.uniqueTarget(dir, "My Song", "wav"));
        assertEquals(dir.resolve("My Song.mp3"), ExportService.uniqueTarget(dir, "My Song", "mp3"));
        assertEquals(dir.resolve("Mix 1 2.wav"), ExportService.uniqueTarget(dir, "Mix 1/2", "wav"));
    }
}
