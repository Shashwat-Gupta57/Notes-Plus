package org.flexstudios.notes.plus;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Which side's word on "hidden" counts. The same cases on the phone, the desktop and the web. */
public class HiddenNotesTest {

    @Test
    public void anEditElsewhereNeverBringsItBack() {
        assertTrue(HiddenNotes.resolve(false, true, null, false));
        assertFalse(HiddenNotes.resolve(true, false, null, false)); // Shown again elsewhere: shown here too.
    }

    @Test
    public void whatWasChosenHereIsTheLaterWord() {
        assertFalse(HiddenNotes.resolve(false, true, false, false));
        assertTrue(HiddenNotes.resolve(true, false, true, false));
    }

    @Test
    public void theCatchUpHidesWhatEitherSideHid() {
        assertTrue(HiddenNotes.resolve(false, true, null, true));
        assertTrue(HiddenNotes.resolve(true, false, null, true));
        assertFalse(HiddenNotes.resolve(false, false, null, true));
        assertFalse(HiddenNotes.resolve(true, true, false, true));
    }
}
