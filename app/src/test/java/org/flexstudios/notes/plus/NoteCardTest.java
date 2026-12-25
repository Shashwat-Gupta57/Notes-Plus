package org.flexstudios.notes.plus;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class NoteCardTest {

    @Test
    public void aShortNoteReadsAsItAlwaysDid() {
        for (String text : new String[] {"", "one", "# Title\n\n- a **bold** point\n- [ ] do it\n1. first", "a\n![[IMG_1.png|60%|center]]\nb",
                "![[IMG_1.png]]", "ends with a line\n", "&#128512; &amp; <span style=\"color:#ff0000\">red</span>"}) {
            assertEquals(Markdown.plain(Markdown.repair(text)), NoteAdapter.firstWords(text));
        }
    }

    @Test
    public void aLongNoteIsReadOnlyAsFarAsTheCardShows() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 5000; i++) text.append("line ").append(i).append('\n');
        String words = NoteAdapter.firstWords(text.toString());
        assertTrue(words.startsWith("line 0\nline 1\n") && words.endsWith("line 7"));
        StringBuilder one = new StringBuilder();
        for (int i = 0; i < 100_000; i++) one.append("word ");
        assertTrue(NoteAdapter.firstWords(one.toString()).length() <= 2400);
    }
}
