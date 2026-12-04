package com.bybobylab.presets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.bybobylab.audio.EngineDescription;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Preset files saved while the program was called SONORA still import. */
class LegacyPresetFileTest {
    private final EngineDescription d = EngineDescription.bundled();

    private String builtIn() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/presets/clean-studio" + PresetFile.EXTENSION)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void the_old_format_marker_is_accepted() throws Exception {
        String old = builtIn().replace("\"" + PresetFile.FORMAT + "\"", "\"" + PresetFile.LEGACY_FORMAT + "\"");
        assertEquals("Clean Studio", PresetFile.decode(old, "x", d).content().name());
    }

    @Test
    void another_marker_is_still_refused() throws Exception {
        String other = builtIn().replace("\"" + PresetFile.FORMAT + "\"", "\"something-else\"");
        assertThrows(PresetException.class, () -> PresetFile.decode(other, "x", d));
    }
}
