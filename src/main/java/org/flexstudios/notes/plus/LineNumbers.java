package org.flexstudios.notes.plus;

import javafx.application.Platform;

/** Ctrl+L, in the Editor and in a note linked to a file. */
final class LineNumbers {

    private LineNumbers() {}

    /** How many lines there are and which one it's on, then goes to the one typed (past the end: the last). */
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
}
