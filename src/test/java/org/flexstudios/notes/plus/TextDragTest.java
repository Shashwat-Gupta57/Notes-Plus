package org.flexstudios.notes.plus;

import javafx.scene.control.TextArea;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Selected text let go elsewhere in its field. */
class TextDragTest {

    private static String moved(int start, int end, int at) {
        TextArea field = new TextArea("one two three");
        TextDrag.move(field, start, end, at);
        assertEquals("one two three".substring(start, end), field.getSelectedText());
        return field.getText();
    }

    @Test
    void movesForwardsBackwardsAndOntoItself() {
        assertEquals("two one three", moved(0, 4, 8));
        assertEquals("two one three", moved(4, 8, 0));
        assertEquals("one two three", moved(4, 7, 5));
        assertEquals("one two three", moved(4, 7, 7));
        assertEquals("one threetwo ", moved(4, 8, 13));
    }
}
