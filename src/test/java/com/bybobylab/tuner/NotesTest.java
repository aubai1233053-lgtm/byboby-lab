package com.bybobylab.tuner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Note names and the arithmetic between frequencies, notes and cents. */
class NotesTest {

    @Test
    void notesAreNamedWithTheirOctave() {
        assertEquals("E2", Notes.nameWithOctave(40, false));
        assertEquals("A4", Notes.nameWithOctave(69, false));
        assertEquals("C#4", Notes.nameWithOctave(61, false));
        assertEquals("D♭4", Notes.nameWithOctave(61, true));
        assertEquals("C4", Notes.nameWithOctave(60, false));
        assertEquals("B3", Notes.nameWithOctave(59, false));
        assertEquals("A1", Notes.nameWithOctave(33, false));
        assertEquals("E", Notes.name(64, true));
    }

    @Test
    void frequenciesNotesAndCents() {
        assertEquals(440.0, Notes.frequency(69, 440), 1.0e-9);
        assertEquals(82.4069, Notes.frequency(40, 440), 1.0e-3);
        assertEquals(442.0, Notes.frequency(69, 442), 1.0e-9);
        assertEquals(40.0, Notes.midi(82.4069, 440), 1.0e-3);
        assertEquals(69.0, Notes.midi(440, 440), 1.0e-9);
        assertTrue(Notes.cents(441, 440) > 0, "sharp is positive");
        assertTrue(Notes.cents(439, 440) < 0, "flat is negative");
        assertEquals(1200.0, Notes.cents(880, 440), 1.0e-9);
        assertEquals(-100.0, Notes.cents(Notes.frequency(68, 440), 440), 1.0e-9);
    }

    @Test
    void theReferenceIsKeptBetween430And450() {
        assertEquals(442.0, Notes.clampReference(442));
        assertEquals(430.0, Notes.clampReference(415));
        assertEquals(450.0, Notes.clampReference(466));
        assertEquals(440.0, Notes.clampReference(Double.NaN));
        assertEquals(440.0, Notes.clampReference(Double.POSITIVE_INFINITY));
    }
}
