package com.bybobylab.tuner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.EngineDescription;
import com.bybobylab.presets.BuiltInPresets;
import com.bybobylab.presets.Preset;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The tunings the tuner offers, and reading a tuning out of a preset description. */
class TuningTest {

    private static String id(String description) { return Tuning.fromDescription(description).map(Tuning::id).orElse(""); }

    @Test
    void theTuningListIsComplete() {
        Set<String> ids = new HashSet<>();
        for (Tuning t : Tuning.ALL) {
            assertTrue(ids.add(t.id()), "duplicate id " + t.id());
            assertFalse(t.name().isBlank(), t.id());
            if (t.id().equals(Tuning.CHROMATIC)) {
                assertTrue(t.chromatic());
                assertTrue(t.strings().isEmpty());
            } else {
                assertFalse(t.chromatic(), t.id());
                assertEquals(6, t.strings().size(), t.id());
                for (int i = 1; i < 6; i++) assertTrue(t.strings().get(i) > t.strings().get(i - 1), t.id() + ": strings go up from the lowest");
            }
        }
        assertEquals(Set.of("e-standard", "eb-standard", "d-standard", "drop-d", "drop-csharp", "drop-c", "drop-b", "drop-a", Tuning.CHROMATIC), ids);
        assertEquals("e-standard", Tuning.standard().id());
        assertEquals("E A D G B E", Tuning.standard().noteList());
        assertEquals(38, Tuning.byId("drop-d").orElseThrow().strings().get(0));
        assertEquals("D A D G B E", Tuning.byId("drop-d").orElseThrow().noteList());
        assertEquals("E♭ A♭ D♭ G♭ B♭ E♭", Tuning.byId("eb-standard").orElseThrow().noteList());
        assertTrue(Tuning.byId("no-such-tuning").isEmpty());
    }

    @Test
    void theTuningIsReadFromThePresetTexts() {
        assertEquals("drop-csharp", id("Tune to drop C# (C# G# C# F# A# D#)"));
        assertEquals("drop-b", id("Tune to drop B (B F# B E G# C#)"));
        assertEquals("drop-c", id("Tune to drop C (C G C F A D)"));
        assertEquals("drop-a", id("Tune to drop A (A E A D F# B)"));
        assertEquals("d-standard", id("Tune every string down a whole step (D standard)"));
        assertEquals("e-standard", id("E standard, bridge pickup"));
        assertEquals("e-standard", id("Neck pickup, E standard"));
        assertEquals("drop-d", id("Riffs in Drop D."));
        assertEquals("drop-csharp", id("drop Db"));
        assertEquals("eb-standard", id("Tuned a half step down."));
        assertEquals("", id("let the note drop down"));
        assertEquals("", id("a big sound standard for rock"));
        assertEquals("", id("A bright clean tone."));
        assertEquals(Optional.empty(), Tuning.fromDescription(null));
        assertEquals(Optional.empty(), Tuning.fromDescription("   "));
    }

    @Test
    void everyBuiltInPresetThatNamesATuningOffersIt() {
        List<Preset> presets = BuiltInPresets.load(EngineDescription.bundled()).presets();
        Pattern notes = Pattern.compile("\\(([A-G]#?(?: [A-G]#?){5})\\)");
        int named = 0;
        for (Preset p : presets) {
            String text = p.description().toLowerCase(Locale.ROOT);
            if (!text.contains("drop ") && !text.contains("standard")) {
                assertTrue(Tuning.fromDescription(p.description()).isEmpty(), p.name() + " names no tuning and must not offer one");
                continue;
            }
            named++;
            Optional<Tuning> tuning = Tuning.fromDescription(p.description());
            assertTrue(tuning.isPresent(), p.name() + ": " + p.description());
            // where the description spells out the six notes, they are the notes of the tuning found
            Matcher m = notes.matcher(p.description());
            if (m.find()) assertEquals(m.group(1), tuning.get().noteList(), p.name());
        }
        assertTrue(named >= 20, "song tones name their tuning: " + named);
    }
}
