package org.flexstudios.notes.plus;

import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.stage.FileChooser;

import javax.imageio.ImageIO;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Mind map notes: a central idea with branches. The phone's MindMapActivity.
 *
 * Click selects, "Add idea" (or Tab) grows a branch from the selection, double-click (or F2)
 * renames, drag moves, right-click opens the idea's options (colour, fold, link a note,
 * connect to another idea, delete). The wheel zooms, dragging empty space pans, double-click
 * on empty space shows everything, and Tidy lays the whole map out as a balanced tree.
 */
final class MindMapEditor extends NoteEditor {

    private final MindMapCanvas map = new MindMapCanvas(true);
    private final TextField title = new TextField();
    private final MindMapTools tools = new MindMapTools(map, new MindMapTools.Host() {
        @Override
        public boolean readOnly() {
            return readOnly;
        }

        @Override
        public int noteId() {
            return note == null ? 0 : note.getId();
        }

        @Override
        public void withFolder(java.util.function.Consumer<java.nio.file.Path> then) {
            MindMapEditor.this.withFolder(then);
        }

        @Override
        public void changed() {
            markDirty();
        }
    });

    MindMapEditor(String type, int noteId) {
        super(type, noteId);
        title.getStyleClass().addAll("bare", "bold");
        title.setStyle("-fx-font-size: 24px;");
        Links.install(title);
        title.setPromptText("Mind map title");
        title.setOnAction(e -> map.requestFocus());

        Label hint = Ui.label("Tab child  ·  Enter sibling  ·  Shift+Enter subtext  ·  Space fold  ·  Ctrl+Z undo  ·  Ctrl+K connect  ·  Ctrl+drag select  ·  Double-click rename",
                12, "secondary");
        hint.setOpacity(0.6);
        hint.setMouseTransparent(true);
        StackPane.setAlignment(hint, Pos.TOP_CENTER);
        StackPane.setMargin(hint, new Insets(4, 0, 0, 0));

        tidyButton = Ui.miniFab(Icons.NOTE_MINDMAP, "Tidy up the layout", map::tidy);
        HBox buttons = new HBox(10,
                Ui.miniFab(Icons.CENTER, "Show everything", () -> map.fit(true)),
                tidyButton,
                Ui.miniFab(Icons.SAVE, "Save as a picture", this::saveAsImage),
                Ui.miniFab(Icons.ADD, "Add another central idea", () -> {
                    if (!readOnly) tools.addCentralIdea();
                }));
        buttons.setMaxSize(HBox.USE_PREF_SIZE, HBox.USE_PREF_SIZE);
        buttons.setPickOnBounds(false);
        StackPane.setAlignment(buttons, Pos.BOTTOM_LEFT);
        StackPane.setMargin(buttons, new Insets(20));

        add = Ui.extendedFab("Add idea", Icons.ADD, () -> {
            NoteData.MindNode parent = map.selected();
            tools.addChild(parent != null ? parent : map.root());
        });
        Ui.tooltip(add, "Add idea (Tab)");
        StackPane.setAlignment(add, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(add, new Insets(24));

        this.hint = hint;
        StackPane stage = new StackPane(map, hint, buttons, add);
        BorderPane body = new BorderPane(stage);
        VBoxed top = new VBoxed(title);
        body.setTop(top);
        // Last: a new note is handed to onNoteLoaded immediately.
        setUpNote(body);
    }

    /** The title row, padded like the phone's. */
    private static final class VBoxed extends StackPane {
        VBoxed(javafx.scene.Node child) {
            super(child);
            setPadding(new Insets(0, 20, 8, 20));
        }
    }

    @Override
    protected void onNoteLoaded(NoteEntity note) {
        title.setText(note.getTitle());
        title.textProperty().addListener((o, a, b) -> markDirty());
        NoteData.MindMap loaded = NoteData.mindMap(note.getData());
        if (loaded.nodes.isEmpty()) loaded.nodes.add(new NoteData.MindNode(1, -1, "", 0, 0));
        map.setMap(loaded);
        if (note.getId() > 0) map.setFolder(NoteData.dir(note.getId()));
        Platform.runLater(() -> {
            map.fit(false);
            map.requestFocus();
            if (note.getId() <= 0) tools.name(map.root(), true);
        });
    }

    /** Ctrl+F: the ideas (and their sub-texts) with the words, in map order; each one found is selected. */
    @Override
    protected FindBar.Searcher searcher() {
        return new FindBar.Searcher() {
            @Override
            public List<FindBar.Match> matches(String needle) {
                List<FindBar.Match> out = new ArrayList<>();
                for (NoteData.MindNode n : map.model.nodes) {
                    if (!map.visible(n)) continue;
                    if (!FindBar.occurrences(n.text + " " + n.sub, needle).isEmpty()) out.add(new FindBar.Match(n, 0, 0));
                }
                return out;
            }

            @Override
            public void show(FindBar.Match m) {
                NoteData.MindNode n = (NoteData.MindNode) m.target();
                map.select(n);
                map.ensureVisible(n);
            }
        };
    }

    /** Ctrl+= / Ctrl+-: the map zooms about its middle. */
    @Override
    protected void onZoom(double from, double to) {
        map.zoomAt(map.getWidth() / 2, map.getHeight() / 2, to == 1 && from == 1 ? 1 : to / from);
    }

    @Override
    protected boolean collect(NoteEntity note) {
        note.setTitle(title.getText().trim());
        note.setData(NoteData.mindMapJson(map.model));
        StringBuilder text = new StringBuilder();
        for (NoteData.MindNode n : map.model.nodes) {
            if (!n.text.isEmpty()) text.append(n.text).append('\n');
            if (!n.sub.isEmpty()) text.append(n.sub).append('\n');
        }
        note.setContent(text.toString().trim());
        return !text.toString().trim().isEmpty() || !note.getTitle().isEmpty();
    }

    private Button add, tidyButton;
    private Label hint;

    /** A map sent to me: nothing to add, move, rename, tidy or paste in. */
    @Override
    protected void lockForReading() {
        super.lockForReading();
        map.locked = true;
        for (javafx.scene.Node n : new javafx.scene.Node[]{add, tidyButton}) {
            n.setVisible(false);
            n.setManaged(false);
        }
        hint.setText("Drag to look around · scroll to zoom · Ctrl+click opens links");
    }

    @Override
    protected void undo() {
        tools.undo();
    }

    @Override
    protected void redo() {
        tools.redo();
    }

    @Override
    protected Boolean wrapText() {
        return map.model.wrap;
    }

    @Override
    protected void setWrapText(boolean wrap) {
        map.model.wrap = wrap;
        map.refresh();
    }

    /** Renders the whole map and saves it as a PNG where the user chooses. */
    private void saveAsImage() {
        WritableImage image = map.renderAll();
        if (image == null) {
            Ui.toast("Couldn't save the picture");
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Save mind map as a picture");
        String name = title.getText().trim().isEmpty() ? "mind-map" : title.getText().trim().replaceAll("[\\\\/:*?\"<>|]", "_");
        chooser.setInitialFileName(name + ".png");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("PNG picture", "*.png"));
        File out = chooser.showSaveDialog(NotesApp.stage());
        if (out == null) return;
        var buffered = SwingFXUtils.fromFXImage(image, null);
        NoteStore.IO.execute(() -> {
            try {
                ImageIO.write(buffered, "png", out);
                Platform.runLater(() -> Ui.toast("Saved " + out.getName()));
            } catch (Exception e) {
                Platform.runLater(() -> Ui.toast("Couldn't save the picture"));
            }
        });
    }
}
