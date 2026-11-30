package org.flexstudios.notes.plus;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.Pane;
import javafx.scene.shape.LineTo;
import javafx.scene.shape.MoveTo;
import javafx.scene.shape.PathElement;
import javafx.scene.shape.Rectangle;
import javafx.scene.text.Text;

import java.util.Arrays;

/** The Editor's line numbers (a linked note's are {@link RichArea}'s own): one beside each line of the file (a wrapped line has one, at its top). */
final class LineNumbers extends Pane {

    private final TextArea area;
    private int[] starts = {0};
    private Text text;
    private boolean pending;

    LineNumbers(TextArea area) {
        this.area = area;
        setMinWidth(0);
        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(widthProperty());
        clip.heightProperty().bind(heightProperty());
        setClip(clip);
        area.textProperty().addListener((o, a, b) -> {
            starts = starts(b);
            later();
        });
        area.scrollTopProperty().addListener((o, a, b) -> later());
        area.fontProperty().addListener((o, a, b) -> later());
        area.skinProperty().addListener((o, a, b) -> later());
        heightProperty().addListener((o, a, b) -> later());
        setOnScroll(e -> area.setScrollTop(area.getScrollTop() - e.getDeltaY()));
    }

    int count() {
        return starts.length;
    }

    /** The line (from 1) an offset is on. */
    int lineAt(int offset) {
        return lineAt(starts, offset);
    }

    /** Where line {@code n} (from 1) starts; past either end, the first or the last line. */
    int start(int n) {
        return starts[Math.max(1, Math.min(starts.length, n)) - 1];
    }

    /** Ctrl+L: how many lines there are and which one it's on, then goes to the one typed (past the end: the last). */
    static void ask(int now, int count, java.util.function.IntConsumer go) {
        Ui.prompt("Go to line", String.format("%,d", count) + (count == 1 ? " line" : " lines") + " in total. You're on line " + String.format("%,d", now) + ".",
                "Line number", String.valueOf(now), "Go", typed -> {
                    String digits = typed.trim().replace(",", "");
                    if (!digits.matches("[0-9]+")) {
                        Ui.toast("Type a line number");
                        return;
                    }
                    int line = digits.length() > 9 ? count : Math.max(1, Math.min(count, Integer.parseInt(digits)));
                    Platform.runLater(() -> go.accept(line));
                }, null, null, null);
    }

    static int[] starts(String s) {
        int[] out = new int[16];
        int n = 1;
        for (int i = s.indexOf('\n'); i >= 0; i = s.indexOf('\n', i + 1)) {
            if (n == out.length) out = Arrays.copyOf(out, n * 2);
            out[n++] = i + 1;
        }
        return Arrays.copyOf(out, n);
    }

    static int lineAt(int[] starts, int offset) {
        int i = Arrays.binarySearch(starts, offset);
        return i >= 0 ? i + 1 : -i - 1;
    }

    private void later() {
        if (pending) return;
        pending = true;
        Platform.runLater(() -> {
            pending = false;
            draw();
        });
    }

    private void draw() {
        if (area.getScene() == null || area.getSkin() == null) return;
        area.applyCss();
        area.layout();
        Node content = area.lookup(".content");
        if (text == null && content != null && content.lookup(".text") instanceof Text t) {
            text = t;
            t.layoutBoundsProperty().addListener((o, a, b) -> later()); // Wrapping, zoom and resizing move the lines.
        }
        if (text == null) return;
        Text digits = new Text("0".repeat(Math.max(2, String.valueOf(count()).length())));
        digits.setFont(area.getFont());
        double width = Math.ceil(digits.getLayoutBounds().getWidth()) + 14;
        setMinWidth(width);
        setPrefWidth(width);
        setMaxWidth(width);

        // Only the lines on screen: the first is found by halving.
        int lo = 0, hi = count() - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            double[] next = span(mid + 1);
            if (next == null || next[0] > 0) hi = mid;
            else lo = mid + 1;
        }
        int used = 0;
        for (int i = lo; i < count(); i++) {
            double[] y = span(i);
            if (y == null || y[0] > getHeight()) break;
            Label l;
            if (used < getChildren().size()) {
                l = (Label) getChildren().get(used);
            } else {
                l = new Label();
                l.getStyleClass().setAll("line-number");
                l.setAlignment(Pos.CENTER_RIGHT);
                getChildren().add(l);
            }
            used++;
            l.setText(String.valueOf(i + 1));
            l.setFont(area.getFont());
            l.resizeRelocate(0, y[0], width, y[1] - y[0]);
        }
        getChildren().remove(used, getChildren().size());
    }

    /** The top and bottom of a line's first row, here; null while the text isn't laid out yet. */
    private double[] span(int line) {
        if (starts[line] > text.getText().length()) return null;
        double top = Double.NaN, bottom = Double.NaN;
        for (PathElement e : text.caretShape(starts[line], true)) {
            if (e instanceof MoveTo m && Double.isNaN(top)) top = m.getY();
            else if (e instanceof LineTo l) bottom = l.getY();
        }
        if (Double.isNaN(top) || Double.isNaN(bottom)) return null;
        return new double[]{sceneToLocal(text.localToScene(0, top)).getY(), sceneToLocal(text.localToScene(0, bottom)).getY()};
    }

    @Override
    protected void layoutChildren() {} // Placed by draw().
}
