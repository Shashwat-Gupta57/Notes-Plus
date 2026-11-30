package org.flexstudios.notes.plus;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LineNumbersTest {
    @Test
    void everyLineCounts() {
        assertArrayEquals(new int[]{0}, LineNumbers.starts(""));
        assertArrayEquals(new int[]{0}, LineNumbers.starts("one"));
        assertArrayEquals(new int[]{0, 2, 3}, LineNumbers.starts("a\n\n"));
        assertEquals(1001, LineNumbers.starts("x\n".repeat(1000)).length);
    }

    @Test
    void whichLineTheCaretIsOn() {
        int[] s = LineNumbers.starts("ab\n\ncd");
        assertEquals(1, LineNumbers.lineAt(s, 0));
        assertEquals(1, LineNumbers.lineAt(s, 2));
        assertEquals(2, LineNumbers.lineAt(s, 3));
        assertEquals(3, LineNumbers.lineAt(s, 4));
        assertEquals(3, LineNumbers.lineAt(s, 6));
    }
}
