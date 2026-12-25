package org.flexstudios.notes.plus;

import javafx.geometry.Pos;
import javafx.geometry.Point2D;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

/**
 * A window's tabs, along its bottom edge: only while there are two or more, so one open screen looks as it
 * always did. Click to switch, the cross (or a middle click) closes, drag along the bar to reorder, out of
 * it to move the tab to a window of its own (or into the one it's dropped on). A tab is named by what's on
 * top of it; a hidden note or a hidden space is never named.
 */
final class TabBar extends HBox {

    private final NotesApp.Win win;
    private boolean dragging;

    TabBar(NotesApp.Win win) {
        this.win = win;
        getStyleClass().add("tab-strip");
        setAlignment(Pos.CENTER_LEFT);
        setVisible(false);
        setManaged(false);
    }

    void refresh() {
        boolean show = win.tabbed();
        setVisible(show);
        setManaged(show);
        if (dragging) return;
        getChildren().clear();
        if (!show) return;
        for (int i = 0; i < win.tabCount(); i++) getChildren().add(chip(i));
        Button add = Ui.iconButton(Icons.ADD, 32, 18, "text_secondary", "New tab (Ctrl+T)", win::another);
        getChildren().add(add);
    }

    static String name(Screen s) {
        if (s instanceof MainView m && m.shownEditor() != null) return m.shownEditor().tabName();
        if (!(s instanceof NoteEditor e)) return "Notes";
        NoteEntity n = e.note;
        if (n == null || n.isHidden()) return "Note";
        String t = n.getTitle() == null ? "" : n.getTitle().trim();
        return t.isEmpty() ? NoteData.kind(n.getType()).label() : t;
    }

    private static Icons.Icon icon(Screen s) {
        if (s instanceof MainView m && m.shownEditor() != null) return Icons.EDIT;
        return s instanceof NoteEditor e && e.note != null ? NoteData.kind(e.note.getType()).icon() : Icons.NOTE_TEXT;
    }

    private HBox chip(int index) {
        Screen s = win.topOf(index);
        boolean on = index == win.tab();
        Label label = new Label(name(s), Ui.icon(icon(s), 16, on ? "text_primary" : "text_secondary"));
        label.setGraphicTextGap(8);
        label.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(label, Priority.ALWAYS);
        Button close = Ui.iconButton(Icons.CLOSE, 24, 14, "text_secondary", "Close tab (Ctrl+W)", () -> win.closeTab(index));
        HBox chip = new HBox(6, label, close);
        chip.setAlignment(Pos.CENTER_LEFT);
        chip.getStyleClass().add("tab-chip");
        if (on) chip.getStyleClass().add("on");
        chip.setPrefWidth(190);
        chip.setMinWidth(64);
        chip.setMaxWidth(190);
        Ui.tooltip(label, name(s));

        double[] start = new double[2];
        boolean[] moved = new boolean[1];
        chip.setOnMousePressed(e -> {
            start[0] = e.getSceneX();
            start[1] = e.getSceneY();
            moved[0] = false;
            chip.setViewOrder(-1);
        });
        chip.setOnMouseDragged(e -> {
            if (e.getButton() != MouseButton.PRIMARY) return;
            double dx = e.getSceneX() - start[0], dy = e.getSceneY() - start[1];
            if (!moved[0] && Math.hypot(dx, dy) < 8) return;
            moved[0] = dragging = true;
            chip.setTranslateX(dx);
            chip.setTranslateY(dy);
            chip.setOpacity(out(e.getSceneX(), e.getSceneY()) ? 0.6 : 1);
        });
        chip.setOnMouseReleased(e -> {
            chip.setTranslateX(0);
            chip.setTranslateY(0);
            chip.setViewOrder(0);
            dragging = false;
            if (e.getButton() == MouseButton.MIDDLE) {
                win.closeTab(index);
            } else if (e.getButton() == MouseButton.PRIMARY && !moved[0]) {
                win.select(index);
                refresh();
            } else if (moved[0] && out(e.getSceneX(), e.getSceneY())) {
                NotesApp.dropTab(win, index, e.getScreenX(), e.getScreenY());
            } else if (moved[0]) {
                win.moveTab(index, at(e.getSceneX()));
                refresh();
            }
        });
        return chip;
    }

    /** Well clear of the bar, or outside the window. */
    private boolean out(double sceneX, double sceneY) {
        Point2D p = sceneToLocal(sceneX, sceneY);
        return p.getY() < -60 || p.getY() > getHeight() + 30 || p.getX() < -30 || p.getX() > getWidth() + 30;
    }

    /** The place among the tabs a drop at {@code sceneX} means. */
    private int at(double sceneX) {
        double width = 0;
        for (var n : getChildren()) if (n instanceof HBox h) width = Math.max(width, ((Region) h).getWidth());
        int i = (int) ((sceneToLocal(sceneX, 0).getX() - getInsets().getLeft()) / (width + getSpacing()));
        return Math.max(0, Math.min(win.tabCount() - 1, i));
    }
}
