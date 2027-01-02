package org.flexstudios.notes.plus;

import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.skin.TextAreaSkin;
import javafx.scene.control.skin.TextFieldSkin;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DragEvent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.TransferMode;
import org.fxmisc.richtext.GenericStyledArea;

/**
 * Selected text can be dragged, as in Notepad: within its field (moved), to another note, and
 * to or from any other program (always a copy). JavaFX has none of this for its text fields, and RichTextFX only
 * moves text inside itself, so it's done once here, for every field of a window.
 */
final class TextDrag {

    private TextDrag() {}

    /** The field whose selection is pressed or being dragged, in any window, and what was selected. */
    private static Node from;
    private static int start, end;

    static void attach(Scene scene) {
        scene.addEventFilter(MouseEvent.MOUSE_PRESSED, TextDrag::pressed);
        scene.addEventFilter(MouseEvent.MOUSE_DRAGGED, e -> {
            if (from != null) e.consume(); // Or the field would select instead.
        });
        scene.addEventFilter(MouseEvent.DRAG_DETECTED, TextDrag::detected);
        scene.addEventFilter(MouseEvent.MOUSE_RELEASED, e -> {
            if (from == null) return;
            // Only a click on the selection: the caret goes there, as it would have on the press.
            select(from, indexAt(from, e), indexAt(from, e));
            from = null;
            e.consume();
        });
        scene.addEventFilter(DragEvent.DRAG_OVER, TextDrag::over);
        scene.addEventFilter(DragEvent.DRAG_DROPPED, TextDrag::dropped);
        scene.addEventFilter(DragEvent.DRAG_DONE, e -> {
            if (from != null && !e.isAccepted()) select(from, start, end); // Let go of nowhere: as it was.
            from = null;
        });
    }

    private static void pressed(MouseEvent e) {
        from = null;
        Node field = field(e.getTarget());
        if (field == null || field instanceof PasswordField || e.getButton() != MouseButton.PRIMARY || e.getClickCount() != 1
                || e.isShiftDown() || e.isShortcutDown() || e.isAltDown()) return;
        int a = selectionStart(field), b = selectionEnd(field), at = charAt(field, e);
        if (a == b || at < a || at >= b) return;
        from = field;
        start = a;
        end = b;
        field.requestFocus();
        e.consume(); // Or the press would let go of the selection.
    }

    private static void detected(MouseEvent e) {
        if (from == null) return;
        ClipboardContent content = new ClipboardContent();
        content.putString(text(from, start, end));
        Dragboard board = from.startDragAndDrop(TransferMode.COPY_OR_MOVE);
        board.setContent(content);
        e.consume();
    }

    /** Text over a field it can go in: the caret shows where. Files and pictures are the screens' own business. */
    private static void over(DragEvent e) {
        Node field = target(e);
        if (field == null) return;
        int at = indexAt(field, e.getSceneX(), e.getSceneY());
        field.requestFocus();
        select(field, at, at);
        e.acceptTransferModes(field == from ? TransferMode.MOVE : TransferMode.COPY);
        e.consume();
    }

    private static void dropped(DragEvent e) {
        Node field = target(e);
        if (field == null) return;
        int at = indexAt(field, e.getSceneX(), e.getSceneY());
        if (field == from) move(field, start, end, at);
        // Between notes its looks come along; anything else gets plain words.
        else insert(field, at, from instanceof RichArea r && field instanceof RichArea ? r.markdown(start, end) : e.getDragboard().getString());
        e.setDropCompleted(true);
        e.consume();
    }

    private static Node target(DragEvent e) {
        Dragboard board = e.getDragboard();
        // Ours with no text pressed is something else being moved: a picture in a note, a tab.
        if (!board.hasString() || board.hasFiles() || (e.getGestureSource() != null && from == null)) return null;
        Node field = field(e.getTarget());
        boolean editable = field instanceof TextInputControl c ? c.isEditable() && !c.isDisabled()
                : field instanceof GenericStyledArea<?, ?, ?> a && a.isEditable();
        return editable ? field : null;
    }

    // ------------------------------------------------------- either kind of field

    private static Node field(Object target) {
        for (Node n = target instanceof Node t ? t : null; n != null; n = n.getParent()) {
            if (n instanceof TextInputControl || n instanceof GenericStyledArea) return n;
        }
        return null;
    }

    private static int selectionStart(Node f) {
        return f instanceof TextInputControl c ? c.getSelection().getStart() : ((GenericStyledArea<?, ?, ?>) f).getSelection().getStart();
    }

    private static int selectionEnd(Node f) {
        return f instanceof TextInputControl c ? c.getSelection().getEnd() : ((GenericStyledArea<?, ?, ?>) f).getSelection().getEnd();
    }

    /** The character under the mouse, or -1 past the end of a line. */
    private static int charAt(Node f, MouseEvent e) {
        var p = f.sceneToLocal(e.getSceneX(), e.getSceneY());
        if (f instanceof GenericStyledArea<?, ?, ?> a) return a.hit(p.getX(), p.getY()).getCharacterIndex().orElse(-1);
        var skin = ((TextInputControl) f).getSkin();
        if (skin instanceof TextAreaSkin s) return s.getIndex(p.getX(), p.getY()).getCharIndex();
        return skin instanceof TextFieldSkin s ? s.getIndex(p.getX(), p.getY()).getCharIndex() : -1;
    }

    private static int indexAt(Node f, MouseEvent e) {
        return indexAt(f, e.getSceneX(), e.getSceneY());
    }

    /** Where text let go here would go in. */
    private static int indexAt(Node f, double sceneX, double sceneY) {
        var p = f.sceneToLocal(sceneX, sceneY);
        if (f instanceof GenericStyledArea<?, ?, ?> a) return a.hit(p.getX(), p.getY()).getInsertionIndex();
        TextInputControl c = (TextInputControl) f;
        int at = c.getSkin() instanceof TextAreaSkin s ? s.getIndex(p.getX(), p.getY()).getInsertionIndex()
                : c.getSkin() instanceof TextFieldSkin s ? s.getIndex(p.getX(), p.getY()).getInsertionIndex() : c.getLength();
        return Math.max(0, Math.min(at, c.getLength()));
    }

    private static void select(Node f, int a, int b) {
        if (f instanceof TextInputControl c) c.selectRange(a, b);
        else ((GenericStyledArea<?, ?, ?>) f).selectRange(a, b);
    }

    private static String text(Node f, int a, int b) {
        return f instanceof TextInputControl c ? c.getText(a, b) : ((GenericStyledArea<?, ?, ?>) f).getText(a, b);
    }

    static void insert(Node f, int at, String text) {
        if (f instanceof RichArea r) {
            r.insertMarkdownAt(at, text);
            return;
        }
        String clean = text.replace("\r\n", "\n").replace('\r', '\n');
        if (f instanceof TextInputControl c) {
            int before = c.getLength();
            c.insertText(at, clean);
            c.selectRange(at, at + c.getLength() - before); // A one-line field leaves the line breaks out.
        } else {
            GenericStyledArea<?, ?, ?> a = (GenericStyledArea<?, ?, ?>) f;
            a.insertText(at, clean);
            a.selectRange(at, at + clean.length());
        }
    }

    /** Moves {@code a..b} to {@code at}, in one step to undo where the field allows it. */
    static void move(Node f, int a, int b, int at) {
        if (at >= a && at <= b) {
            select(f, a, b); // Onto itself.
            return;
        }
        if (f instanceof RichArea r) {
            String words = r.markdown(a, b);
            if (at > b) {
                r.insertMarkdownAt(at, words);
                r.deleteText(a, b);
            } else {
                r.deleteText(a, b);
                r.insertMarkdownAt(at, words);
            }
            return;
        }
        int lo = Math.min(a, at), hi = Math.max(b, at), to = at < a ? at : at - (b - a);
        String words = text(f, a, b), whole = at < a ? words + text(f, at, a) : text(f, b, at) + words;
        if (f instanceof TextInputControl c) c.replaceText(lo, hi, whole);
        else ((GenericStyledArea<?, ?, ?>) f).replaceText(lo, hi, whole);
        select(f, to, to + words.length());
    }
}
