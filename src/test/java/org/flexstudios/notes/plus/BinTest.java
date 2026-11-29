package org.flexstudios.notes.plus;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** When a note in the bin goes. The same cases on the phone, the desktop and the web. */
class BinTest {

    private static final long DAY = 24 * 60 * 60 * 1000L, NOW = 1_800_000_000_000L;

    @Test
    void itGoesOnceItsTimeIsUp() {
        assertFalse(Bin.expired(NOW - 29 * DAY, 30, NOW));
        assertTrue(Bin.expired(NOW - 30 * DAY, 30, NOW));
        assertFalse(Bin.expired(NOW - 30 * DAY, 90, NOW));
        assertTrue(Bin.expired(NOW, 0, NOW)); // The bin turned off: at once.
        assertFalse(Bin.expired(0, 0, NOW)); // Not in the bin: never.
    }

    @Test
    void theDaysItHasLeft() {
        assertEquals(30, Bin.left(NOW, 30, NOW));
        assertEquals(30, Bin.left(NOW - 1, 30, NOW));
        assertEquals(1, Bin.left(NOW - 29 * DAY, 30, NOW));
        assertEquals(1, Bin.left(NOW - 40 * DAY, 30, NOW));
    }
}
