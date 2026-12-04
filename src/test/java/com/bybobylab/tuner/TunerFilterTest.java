package com.bybobylab.tuner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bybobylab.audio.AudioTypes.TunerReading;
import com.bybobylab.tuner.TunerFilter.Display;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Turning the raw readings (30 a second) into a steady display. */
class TunerFilterTest {
    private static final long FRAME = 33;
    private final TunerFilter filter = new TunerFilter();
    private long now = 1_000;

    private Optional<Display> feed(double hz, double clarity) {
        now += FRAME;
        return filter.feed(new TunerReading(hz, clarity, -20), now);
    }

    private Display steady(double hz, int readings) {
        Optional<Display> d = Optional.empty();
        for (int i = 0; i < readings; i++) d = feed(hz * (1.0 + (i % 2 == 0 ? 0.0005 : -0.0005)), 0.95);
        return d.orElseThrow();
    }

    @Test
    void steadyReadingsShowTheNoteLive() {
        Display d = steady(110.0, 12);
        assertTrue(d.live());
        assertEquals(110.0, d.hz(), 0.2);
    }

    @Test
    void aSingleOctaveJumpDoesNotMoveTheDisplay() {
        steady(110.0, 10);
        Display jump = feed(220.0, 0.95).orElseThrow();
        assertEquals(110.0, jump.hz(), 0.2, "the octave jump is not shown");
        assertTrue(jump.live());
        Display after = feed(110.0, 0.95).orElseThrow();
        assertEquals(110.0, after.hz(), 0.2);
        assertTrue(after.live());
        // a single wrong reading again after that is still not enough
        assertEquals(110.0, feed(55.0, 0.95).orElseThrow().hz(), 0.2);
        assertEquals(110.0, feed(110.0, 0.95).orElseThrow().hz(), 0.2);
    }

    @Test
    void aNewNoteIsAcceptedOnceTwoReadingsAgree() {
        steady(110.0, 10);
        assertEquals(110.0, feed(146.83, 0.95).orElseThrow().hz(), 0.2, "one reading is not yet a new note");
        Display d = feed(146.9, 0.95).orElseThrow();
        assertTrue(d.live());
        assertEquals(146.86, d.hz(), 0.2);
        assertEquals(146.83, steady(146.83, 6).hz(), 0.2);
    }

    @Test
    void unclearReadingsAreIgnored() {
        assertTrue(feed(196.0, 0.5).isEmpty(), "nothing clear has been heard yet");
        assertTrue(feed(0, 0).isEmpty());
        Display d = steady(196.0, 6);
        Display unclear = feed(250.0, TunerFilter.MIN_CLARITY - 0.01).orElseThrow();
        assertEquals(d.hz(), unclear.hz(), 1.0e-9, "an unclear reading does not move the display");
        assertFalse(unclear.live());
    }

    @Test
    void theLastNoteIsHeldBrieflyAfterTheStringStops() {
        steady(82.41, 10);
        long stoppedAt = now;
        Optional<Display> held = filter.feed(TunerReading.NONE, stoppedAt + 500);
        assertTrue(held.isPresent());
        assertFalse(held.get().live(), "held, not heard");
        assertEquals(82.41, held.get().hz(), 0.2);
        assertTrue(filter.feed(TunerReading.NONE, stoppedAt + TunerFilter.HOLD_MILLIS).isPresent());
        assertTrue(filter.feed(TunerReading.NONE, stoppedAt + TunerFilter.HOLD_MILLIS + 1).isEmpty());
        // and afterwards a new note starts from scratch, without waiting for a second reading
        now = stoppedAt + 2_000;
        Display fresh = feed(329.63, 0.95).orElseThrow();
        assertTrue(fresh.live());
        assertEquals(329.63, fresh.hz(), 1.0e-9);
    }

    @Test
    void resetForgetsTheNote() {
        steady(110.0, 6);
        filter.reset();
        assertTrue(filter.feed(TunerReading.NONE, now + 10).isEmpty(), "nothing is held after a reset");
        Display d = feed(164.81, 0.95).orElseThrow();
        assertEquals(164.81, d.hz(), 1.0e-9, "after a reset the first clear reading is shown at once");
    }
}
