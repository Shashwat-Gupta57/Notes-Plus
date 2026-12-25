package org.flexstudios.notes.plus;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EditorTest {
    @Test
    void replacingAllKeepsTheCaretsPlace() {
        String text = "cat dog CAT dog cat";
        List<int[]> at = FindBar.occurrences(text, "cat");
        assertEquals("horse dog horse dog horse", TextEditorView.replaced(text, at, "horse"));
        assertEquals(" dog  dog ", TextEditorView.replaced(text, at, ""));
        assertEquals("$1 dog $1 dog $1", TextEditorView.replaced(text, at, "$1"));
        assertEquals(0, TextEditorView.movedCaret(at, 0, 5));
        assertEquals(6, TextEditorView.movedCaret(at, 4, 5)); // Before "dog".
        assertEquals(15, TextEditorView.movedCaret(at, 10, 5)); // Inside the second: its end.
        assertEquals(25, TextEditorView.movedCaret(at, 19, 5));
    }

    @Test
    void whatWasOpenIsBack() throws Exception {
        for (EditorDrafts.Draft d : EditorDrafts.all()) EditorDrafts.drop(d.id()).get();
        assertTrue(EditorDrafts.keep(new EditorDrafts.Draft("b", 2, "C:\\x\\é.txt", null, "h", 0)).get());
        assertTrue(EditorDrafts.keep(new EditorDrafts.Draft("a", 1, null, "old", null, 1)).get());
        assertTrue(EditorDrafts.keep(new EditorDrafts.Draft("a", 1, null, "नमस्ते\n\t\"q\"", null, 3)).get());
        assertEquals(List.of(new EditorDrafts.Draft("a", 1, null, "नमस्ते\n\t\"q\"", null, 3),
                new EditorDrafts.Draft("b", 2, "C:\\x\\é.txt", null, "h", 0)), EditorDrafts.all());
        EditorDrafts.drop("a").get();
        EditorDrafts.drop("b").get();
        assertTrue(EditorDrafts.all().isEmpty());
    }
}
