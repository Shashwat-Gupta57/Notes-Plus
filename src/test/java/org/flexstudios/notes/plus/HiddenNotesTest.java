package org.flexstudios.notes.plus;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which side's word on "hidden" counts. The same cases on the phone, the desktop and the web. */
class HiddenNotesTest {

    @Test
    void anEditElsewhereNeverBringsItBack() {
        assertTrue(HiddenNotes.resolve(false, true, null, false));
        assertFalse(HiddenNotes.resolve(true, false, null, false)); // Shown again elsewhere: shown here too.
    }

    @Test
    void whatWasChosenHereIsTheLaterWord() {
        assertFalse(HiddenNotes.resolve(false, true, false, false));
        assertTrue(HiddenNotes.resolve(true, false, true, false));
    }

    @Test
    void theCatchUpHidesWhatEitherSideHid() {
        assertTrue(HiddenNotes.resolve(false, true, null, true));
        assertTrue(HiddenNotes.resolve(true, false, null, true));
        assertFalse(HiddenNotes.resolve(false, false, null, true));
        assertFalse(HiddenNotes.resolve(true, true, false, true));
    }
}
