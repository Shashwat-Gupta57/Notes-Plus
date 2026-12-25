package org.flexstudios.notes.plus;

import javafx.animation.AnimationTimer;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;
import javafx.stage.FileChooser;
import javafx.util.Duration;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.LineNumberFactory;
import org.fxmisc.richtext.model.StyleSpansBuilder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Future;

/**
 * The Editor tab: Notepad in Notes+ clothes. New, open, save, save as, find and replace,
 * word wrap and zoom, with the line, column and file form in a status bar. Files keep their
 * charset, BOM and line endings.
 *
 * One of these is one file: each has a tab of its own along the window's bottom edge ({@link TabBar}).
 * What's open, unsaved words included, is kept ({@link EditorDrafts}) and back at the next start, so closing
 * Notes+ never asks; closing one tab still does.
 *
 * "Save to notes" turns the file into a text note linked to it ({@link FileLinks}): from then
 * on the note can have a colour, pictures and a lock, sync to the phone, and every change on
 * either side reaches the other. A linked file shows "Open note" instead; a locked note's file
 * (armoured) isn't edited here at all, only opened as its note.
 */
final class TextEditorView {

    private final BorderPane root = new BorderPane();
    /** Only the lines on screen are laid out, so a long file types like a short one. */
    private final CodeArea area = new CodeArea();
    private final StackPane page = new StackPane();
    private final Label fileName = new Label("Untitled");
    private final Label filePath = new Label();
    private final Label dirtyDot = new Label("●");
    private final Label status = new Label();
    private final Button notesButton = new Button();
    private final StackPane center = new StackPane();
    private final VBox findBar = new VBox(6);
    private final TextField findField = new TextField(), replaceField = new TextField();
    private final Label findCount = new Label();

    private Path file;
    private FileLinks.Text form;
    private String savedText = "";
    private boolean wrap = !"false".equals(Prefs.get("editor_wrap"));
    private double zoom = readZoom();
    private boolean loading, shownDirty, marked;

    /** Every file open in any tab of any window. */
    private static final List<TextEditorView> OPEN = new ArrayList<>();
    private static final double SIZE = 16;
    private static final String FONT = List.of("Consolas", "DejaVu Sans Mono", "Liberation Mono").stream()
            .filter(f -> Font.font(f, 12).getFamily().equals(f)).findFirst().orElse("monospace");
    /** Its name among the {@link EditorDrafts}, and when it was opened (their order). */
    private String draftId = UUID.randomUUID().toString();
    private long openedAt = System.currentTimeMillis();
    /** The hash of the file as last read or written here: another there means it changed elsewhere. */
    private String base;
    private final PauseTransition keepSoon = new PauseTransition(Duration.seconds(1.5));
    private final PauseTransition markSoon = new PauseTransition(Duration.millis(150));

    TextEditorView() {
        root.getStyleClass().add("text-editor");

        // ------------------------------------------------------------- top bar
        fileName.getStyleClass().add("editor-file-name");
        filePath.getStyleClass().add("secondary");
        filePath.setStyle("-fx-font-size: 12px;");
        dirtyDot.setStyle("-fx-text-fill: " + Theme.ref("brand_yellow") + "; -fx-font-size: 12px;");
        dirtyDot.setVisible(false);
        Ui.tooltip(dirtyDot, "Not saved");
        HBox nameRow = new HBox(8, fileName, dirtyDot);
        nameRow.setAlignment(Pos.CENTER_LEFT);
        VBox names = new VBox(1, nameRow, filePath);
        names.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(names, Priority.ALWAYS);
        names.setMaxWidth(Double.MAX_VALUE);

        notesButton.getStyleClass().setAll("filled-button", "small");
        notesButton.setOnAction(e -> notesAction());
        notesButton.setMinWidth(Button.USE_PREF_SIZE);

        Button more = Ui.iconButton(Icons.MORE, "text_primary", "More", () -> {});
        more.setOnAction(e -> moreMenu(more));
        HBox bar = new HBox(4,
                tool(Icons.FILE_NEW, "New (Ctrl+N)", this::newFile),
                tool(Icons.FOLDER_OPEN, "Open (Ctrl+O)", this::open),
                tool(Icons.FLOPPY, "Save (Ctrl+S)", () -> save(null)),
                gap(10), names, notesButton, more);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("editor-bar");

        // ---------------------------------------------------------------- page
        area.getStyleClass().add("editor-area");
        area.setWrapText(wrap);
        area.setUseInitialStyleForInsertion(true); // Typing beside a found word isn't marked with it.
        area.setParagraphGraphicFactory(LineNumberFactory.get(area));
        area.setContextMenu(menu());
        applySize();
        area.plainTextChanges().subscribe(c -> {
            if (loading) return;
            showDirty();
            keepSoon.playFromStart();
            if (findBar.isVisible()) markSoon.playFromStart();
        });
        keepSoon.setOnFinished(e -> keep());
        markSoon.setOnFinished(e -> markMatches());
        area.caretPositionProperty().addListener((o, a, b) -> updateStatus());
        area.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            // Markdown's marks, in a Markdown file only: anywhere else they'd just be stray signs.
            if (!e.isShortcutDown() || file == null || !file.toString().toLowerCase(Locale.ROOT).endsWith(".md")) return;
            if (e.getCode() == KeyCode.B) wrapSelection("**", "**");
            else if (e.getCode() == KeyCode.I) wrapSelection("*", "*");
            else if (e.getCode() == KeyCode.U) wrapSelection("<u>", "</u>");
            else if (e.getCode() == KeyCode.X && e.isShiftDown()) wrapSelection("~~", "~~");
            else return;
            e.consume();
        });
        area.addEventFilter(ScrollEvent.SCROLL, this::scrolled);
        page.getChildren().setAll(new VirtualizedScrollPane<>(area));
        page.getStyleClass().add("editor-page");
        center.getChildren().setAll(page);
        // Drop a file on the page to open it.
        center.setOnDragOver(e -> {
            if (e.getDragboard().hasFiles()) e.acceptTransferModes(TransferMode.COPY);
        });
        center.setOnDragDropped(e -> {
            List<File> files = e.getDragboard().getFiles();
            for (File f : files) if (f.isFile()) Platform.runLater(() -> NotesApp.openInEditor(f.toPath()));
            e.setDropCompleted(true);
        });

        // ------------------------------------------------------------ find bar
        findField.setPromptText("Find");
        replaceField.setPromptText("Replace with");
        for (TextField f : new TextField[]{findField, replaceField}) {
            f.getStyleClass().setAll("text-input", "text-field", "search-field");
            HBox.setHgrow(f, Priority.ALWAYS);
        }
        findField.textProperty().addListener((o, a, b) -> markSoon.playFromStart());
        findField.setOnAction(e -> find(true));
        findCount.getStyleClass().add("secondary");
        findCount.setMinWidth(70);
        HBox findRow = new HBox(6, findField, findCount,
                Ui.iconButton(Icons.ARROW_BACK, 36, 18, "text_secondary", "Previous (Shift+F3)", () -> find(false)),
                Ui.textButton("Next", () -> find(true)),
                Ui.iconButton(Icons.CLOSE, 36, 18, "text_secondary", "Close (Esc)", this::closeFind));
        HBox replaceRow = new HBox(6, replaceField, Ui.textButton("Replace", this::replaceOne), Ui.textButton("Replace all", this::replaceAll));
        findRow.setAlignment(Pos.CENTER_LEFT);
        replaceRow.setAlignment(Pos.CENTER_LEFT);
        findBar.getChildren().setAll(findRow, replaceRow);
        findBar.getStyleClass().add("editor-find");
        findBar.setVisible(false);
        findBar.setManaged(false);

        // ------------------------------------------------------------- status
        status.getStyleClass().add("secondary");
        status.setStyle("-fx-font-size: 12px;");
        HBox statusBar = new HBox(status);
        statusBar.getStyleClass().add("editor-status");

        root.setTop(new VBox(bar, findBar));
        root.setCenter(center);
        root.setBottom(statusBar);

        FileLinks.onFileWritten = p -> List.copyOf(OPEN).forEach(v -> v.fileRewritten(p));
        OPEN.add(this);
        newDocument();
    }

    private static double readZoom() {
        try {
            return Math.max(0.5, Math.min(3, Double.parseDouble(Prefs.get("editor_zoom"))));
        } catch (Exception e) {
            return 1;
        }
    }

    // ================================================================== kept

    /** Nothing in it yet: a file opens here rather than in another tab. */
    boolean pristine() {
        return file == null && area.getLength() == 0;
    }

    boolean holds(Path path) {
        return file != null && same(file, path);
    }

    private static boolean same(Path a, Path b) {
        return a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
    }

    /** Its tab's name; a dot before it while there's something unsaved. */
    String tabName() {
        return (shownDirty ? "\u2022 " : "") + displayName();
    }

    private Future<Boolean> keep() {
        keepSoon.stop();
        if (pristine()) return EditorDrafts.drop(draftId);
        return EditorDrafts.keep(new EditorDrafts.Draft(draftId, openedAt, file == null ? null : file.toString(),
                dirty() ? area.getText() : null, base, area.getCaretPosition()));
    }

    /** Everything open, written now (Notes+ is closing). False when some of it couldn't be. */
    static boolean keepAll() {
        List<Future<Boolean>> writes = new ArrayList<>();
        for (TextEditorView v : OPEN) if (!v.pristine()) writes.add(v.keep());
        boolean all = true;
        for (Future<Boolean> w : writes) {
            try {
                all &= w.get();
            } catch (Exception e) {
                all = false;
            }
        }
        return all;
    }

    /** Its tab is gone; {@code forget} also what was kept of it. */
    void close(boolean forget) {
        keepSoon.stop();
        glide.stop();
        OPEN.remove(this);
        if (forget) EditorDrafts.drop(draftId);
    }

    /** Puts back what was open; false when there's nothing left of it (its file went, with nothing unsaved). */
    boolean restore(EditorDrafts.Draft d) {
        draftId = d.id();
        openedAt = d.at();
        Path path = d.path() == null ? null : Path.of(d.path());
        String text = d.text(), disk = null;
        if (path != null && Files.isRegularFile(path)) {
            try {
                form = FileLinks.read(path);
                disk = FileLinks.normalize(form.text());
            } catch (Exception e) {
                if (text == null) return false;
            }
        }
        if (text == null && (disk == null || FileLinks.isArmored(disk))) return false;
        file = path;
        base = text == null ? FileLinks.hash(disk) : d.base();
        setText(text == null ? disk : text);
        savedText = disk == null ? "" : disk;
        area.moveTo(Math.min(d.caret(), area.getLength()));
        area.requestFollowCaret();
        showFile();
        return true;
    }

    Node view() {
        return root;
    }

    void focus() {
        Platform.runLater(area::requestFocus);
    }

    /** Keys while the Editor is showing. True when handled. */
    boolean onKey(KeyEvent e) {
        if (e.isShortcutDown() && e.getCode() == KeyCode.S) {
            save(e.isShiftDown() ? Boolean.TRUE : null);
        } else if (e.isShortcutDown() && e.getCode() == KeyCode.O) {
            open();
        } else if (e.isShortcutDown() && e.getCode() == KeyCode.N) {
            newFile();
        } else if (e.isShortcutDown() && (e.getCode() == KeyCode.F || e.getCode() == KeyCode.H)) {
            openFind(e.getCode() == KeyCode.H);
        } else if (e.isShortcutDown() && e.getCode() == KeyCode.L && !e.isShiftDown() && !e.isAltDown()) {
            goToLine();
        } else if (e.isShortcutDown() && e.getCode() == KeyCode.W) { // The only tab: its file closes, the window stays.
            if (pristine()) return false;
            confirmLeave(this::newDocument);
        } else if (e.getCode() == KeyCode.F3) {
            find(!e.isShiftDown());
        } else if (e.getCode() == KeyCode.ESCAPE && findBar.isVisible()) {
            closeFind();
        } else if (e.isShortcutDown() && (e.getCode() == KeyCode.EQUALS || e.getCode() == KeyCode.PLUS || e.getCode() == KeyCode.ADD)) {
            zoom(0.1);
        } else if (e.isShortcutDown() && (e.getCode() == KeyCode.MINUS || e.getCode() == KeyCode.SUBTRACT)) {
            zoom(-0.1);
        } else if (e.isShortcutDown() && (e.getCode() == KeyCode.DIGIT0 || e.getCode() == KeyCode.NUMPAD0)) {
            zoom(1 - zoom);
        } else {
            return false;
        }
        e.consume();
        return true;
    }

    // ================================================================= files

    boolean dirty() {
        return area.getLength() != savedText.length() || !area.getText().equals(savedText);
    }

    /** Forgets unsaved changes (the window is closing without them). */
    void discard() {
        savedText = area.getText();
        file = file == null && savedText.isEmpty() ? null : file;
        showDirty();
    }

    private void newFile() {
        if (pristine()) focus();
        else NotesApp.newTab(MainView.editor());
    }

    private void newDocument() {
        file = null;
        form = null;
        base = null;
        setText("");
        savedText = "";
        showFile();
    }

    private void open() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Open");
        chooser.getExtensionFilters().addAll(new FileChooser.ExtensionFilter("Text files", "*.txt"),
                new FileChooser.ExtensionFilter("All files", "*.*"));
        if (file != null && file.getParent() != null && Files.isDirectory(file.getParent())) chooser.setInitialDirectory(file.getParent().toFile());
        List<File> files = chooser.showOpenMultipleDialog(NotesApp.stage());
        if (files != null) for (File f : files) NotesApp.openInEditor(f.toPath());
    }

    /** Opens a file here, in an empty tab ({@link NotesApp#openInEditor} finds one). */
    void openPath(Path path) {
        load(path);
    }

    private void load(Path path) {
        try {
            FileLinks.Text t = FileLinks.read(path);
            String text = FileLinks.normalize(t.text());
            if (FileLinks.isArmored(text)) {
                showLockedFile(path, text);
                return;
            }
            file = path;
            form = t;
            Diag.textReport("Editor opened " + path.getFileName(), text);
            setText(text);
            savedText = area.getText();
            base = FileLinks.hash(text);
            showFile();
            focus();
        } catch (Exception e) {
            Ui.dialog().title("Couldn't open it").message(path + "\n\n" + e.getMessage()).positive("OK", null).show();
        }
    }

    /** {@code as}: TRUE for Save as; null saves in place (asking for a name if it has none). */
    private boolean save(Boolean as) {
        Path target = file;
        if (target == null || Boolean.TRUE.equals(as)) {
            FileChooser chooser = new FileChooser();
            chooser.setTitle(Boolean.TRUE.equals(as) ? "Save as" : "Save");
            chooser.setInitialFileName(file == null ? "Untitled.txt" : file.getFileName().toString());
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Text files", "*.txt"));
            if (file != null && file.getParent() != null) chooser.setInitialDirectory(file.getParent().toFile());
            File f = chooser.showSaveDialog(NotesApp.stage());
            if (f == null) return false;
            target = f.toPath();
        }
        try {
            if (target.equals(file) && base != null && Files.exists(target)
                    && !FileLinks.hash(FileLinks.normalize(FileLinks.read(target).text())).equals(base)) {
                Ui.dialog().title(displayName() + " changed elsewhere")
                        .message("Something else wrote to this file since you opened it. Saving replaces that with what's here.")
                        .positive("Replace it", () -> {
                            base = null;
                            save(null);
                        })
                        .neutral("Save as\u2026", () -> save(Boolean.TRUE))
                        .negative("Cancel", null).width(440).show();
                return false;
            }
            String text = area.getText();
            FileLinks.write(target, text, target.equals(file) ? form : null);
            form = FileLinks.read(target);
            base = FileLinks.hash(text);
            file = target;
            savedText = text;
            showFile();
            // A linked file: its note takes the edit (and the phone gets it).
            if (FileLinks.noteFor(file) != null) FileLinks.syncLater();
            Ui.toast("Saved");
            return true;
        } catch (Exception e) {
            Ui.dialog().title("Couldn't save").message(e.getMessage()).positive("OK", null).show();
            return false;
        }
    }

    /** Unsaved changes: save, don't, or stay. {@code then} runs unless they stay. */
    void confirmLeave(Runnable then) {
        if (!dirty()) {
            then.run();
            return;
        }
        Ui.dialog().title("Save changes to " + displayName() + "?")
                .message("Your changes are lost if you don't save them.")
                .positive("Save", () -> {
                    if (save(null)) then.run();
                })
                .neutral("Don't save", then)
                .negative("Cancel", null).width(440).show();
    }

    private String displayName() {
        return file == null ? "Untitled" : file.getFileName().toString();
    }

    /** A linked file was rewritten from its note (a phone edit, say): shown here if untouched. */
    private void fileRewritten(Path p) {
        if (!holds(p) || dirty()) return; // Their unsaved edit stays; saving says the file changed.
        try {
            if (FileLinks.normalize(FileLinks.read(p).text()).equals(savedText)) return; // Our own save.
        } catch (Exception e) {
            return;
        }
        int caret = area.getCaretPosition();
        load(p);
        area.moveTo(Math.min(caret, area.getLength()));
        area.requestFollowCaret();
    }

    // ================================================================= notes

    private void notesAction() {
        String uuid = file == null ? null : FileLinks.noteFor(file);
        if (uuid != null) {
            openNote(uuid);
            return;
        }
        if (file == null || dirty()) {
            // A note links to a file, so the text is saved to one first.
            if (!save(null)) return;
        }
        String text = area.getText();
        Path linked = file;
        String name = linked.getFileName().toString();
        String suggested = name.toLowerCase(Locale.ROOT).endsWith(".txt") ? name.substring(0, name.length() - 4) : name;
        Ui.prompt("Add to notes", "A title for the note, like any other. The file keeps only its text.", "Title",
                suggested, "Add", title -> addAsNote(title.trim(), text, linked), null, null, null);
    }

    private void addAsNote(String title, String text, Path linked) {
        NoteStore.load(s -> {
            NoteEntity n = new NoteEntity(title, text, System.currentTimeMillis());
            n.setType(NoteData.TEXT);
            n.setAccount(Account.uid());
            n.setId(s.insert(n));
            FileLinks.link(n.getUuid(), linked, text);
            return n;
        }, n -> {
            NoteStore.get().notifyChanged();
            NoteSync.schedule();
            showFile();
            Ui.snackbar("Added to Notes. Changes on any device now reach this file.", Ui.LONG, "Open note",
                    () -> openNote(n.getUuid()), null);
        });
    }

    private void openNote(String uuid) {
        NoteStore.load(s -> s.byUuid(uuid), n -> {
            if (n == null || n.isDeleted() || n.getTrashed() > 0) {
                Ui.toast("That note is gone; the file stays as it is");
                FileLinks.unlink(uuid);
                showFile();
                return;
            }
            confirmLeave(() -> NotesApp.open(NoteData.editor(n.getType(), n.getId())));
        });
    }

    /** A locked note's file: not text to edit, but a note to open with its lock. */
    private void showLockedFile(Path path, String text) {
        String uuid = FileLinks.noteFor(path);
        Label title = Ui.label("This file is a locked note", 22, "bold");
        Label line = Ui.label(uuid != null ? "Its text is encrypted. Open the note and enter its lock to read or change it."
                : "Its text is encrypted. Add it to your notes, then open it with its lock.", 14, "secondary");
        line.setWrapText(true);
        line.setMaxWidth(420);
        Button act = new Button(uuid != null ? "Open the note" : "Add to notes");
        act.getStyleClass().setAll("filled-button", "compact");
        act.setOnAction(e -> {
            if (uuid != null) {
                openNote(uuid);
                return;
            }
            String envelope = FileLinks.unarmor(text);
            if (envelope == null) {
                Ui.toast("This locked file is damaged");
                return;
            }
            String name = path.getFileName().toString();
            String noteTitle = name.toLowerCase(Locale.ROOT).endsWith(".txt") ? name.substring(0, name.length() - 4) : name;
            NoteStore.load(s -> {
                NoteEntity n = new NoteEntity(noteTitle, "", System.currentTimeMillis());
                n.setType(NoteData.TEXT);
                n.setData(envelope);
                n.setAccount(Account.uid());
                n.setId(s.insert(n));
                FileLinks.link(n.getUuid(), path, text);
                return n;
            }, n -> {
                NoteStore.get().notifyChanged();
                NoteSync.schedule();
                openNote(n.getUuid());
            });
        });
        Button back = Ui.textButton("Back to the editor", () -> {
            newDocument();
            focus();
        });
        VBox box = new VBox(14, Ui.icon(Icons.LOCK, 56, "brand_yellow"), title, line, act, back);
        box.setAlignment(Pos.CENTER);
        center.getChildren().setAll(box);
        fileName.setText(path.getFileName().toString());
        filePath.setText(path.toString());
        notesButton.setVisible(false);
        notesButton.setManaged(false);
    }

    // ================================================================== find

    private void openFind(boolean replace) {
        findBar.setVisible(true);
        findBar.setManaged(true);
        findBar.getChildren().get(1).setVisible(replace);
        ((javafx.scene.layout.Region) findBar.getChildren().get(1)).setManaged(replace);
        String sel = area.getSelectedText();
        if (!sel.isEmpty() && !sel.contains("\n")) findField.setText(sel);
        Platform.runLater(() -> {
            findField.requestFocus();
            findField.selectAll();
        });
        markMatches();
    }

    private void closeFind() {
        findBar.setVisible(false);
        findBar.setManaged(false);
        markMatches();
        focus();
    }

    private void find(boolean forward) {
        String q = findField.getText();
        if (q.isEmpty()) {
            openFind(false);
            return;
        }
        String text = area.getText().toLowerCase(Locale.ROOT), needle = q.toLowerCase(Locale.ROOT);
        int at;
        if (forward) {
            at = text.indexOf(needle, area.getSelection().getEnd());
            if (at < 0) at = text.indexOf(needle);
        } else {
            at = text.lastIndexOf(needle, Math.max(0, area.getSelection().getStart() - 1));
            if (at < 0) at = text.lastIndexOf(needle);
        }
        if (at < 0) {
            Ui.toast("Not found");
            return;
        }
        area.selectRange(at, at + q.length());
        area.requestFollowCaret();
    }

    /** Every match marked in the page (while the find bar is open), and counted. */
    private void markMatches() {
        markSoon.stop();
        String q = findBar.isVisible() ? findField.getText() : "";
        List<int[]> at = FindBar.occurrences(area.getText(), q);
        findCount.setText(q.isEmpty() ? "" : at.isEmpty() ? "No matches" : at.size() + (at.size() == 1 ? " match" : " matches"));
        // shortcut: past 5,000 matches only the first 5,000 are marked (Find still reaches them all); mark just the lines on screen if that's ever missed.
        if (at.size() > 5000) at = at.subList(0, 5000);
        if (area.getLength() == 0 || at.isEmpty() && !marked) return;
        StyleSpansBuilder<Collection<String>> spans = new StyleSpansBuilder<>();
        int from = 0;
        for (int[] m : at) {
            spans.add(List.of(), m[0] - from);
            spans.add(List.of("match"), m[1] - m[0]);
            from = m[1];
        }
        spans.add(List.of(), area.getLength() - from);
        area.setStyleSpans(0, spans.create());
        marked = !at.isEmpty();
    }

    private void replaceOne() {
        String q = findField.getText();
        if (q.isEmpty()) return;
        if (area.getSelectedText().equalsIgnoreCase(q)) area.replaceSelection(replaceField.getText());
        find(true);
        markMatches();
    }

    /** One undo step, with the page and the caret left where they were. */
    private void replaceAll() {
        String q = findField.getText(), with = replaceField.getText();
        List<int[]> at = FindBar.occurrences(area.getText(), q);
        if (at.isEmpty()) return;
        int caret = movedCaret(at, area.getCaretPosition(), with.length());
        double scroll = area.getEstimatedScrollY();
        area.replaceText(0, area.getLength(), replaced(area.getText(), at, with));
        area.moveTo(caret);
        Platform.runLater(() -> area.scrollYToPixel(scroll));
        markMatches();
        Ui.toast(at.size() == 1 ? "1 replaced" : String.format("%,d", at.size()) + " replaced");
    }

    static String replaced(String text, List<int[]> at, String with) {
        StringBuilder out = new StringBuilder();
        int from = 0;
        for (int[] m : at) {
            out.append(text, from, m[0]).append(with);
            from = m[1];
        }
        return out.append(text, from, text.length()).toString();
    }

    /** Where the caret's place is once every match is {@code length} long (inside one: its end). */
    static int movedCaret(List<int[]> at, int caret, int length) {
        int moved = caret;
        for (int[] m : at) {
            if (m[0] >= caret) break;
            moved += length - (Math.min(m[1], caret) - m[0]);
        }
        return moved;
    }

    /** Ctrl+L: how many lines there are, and which one to go to. */
    private void goToLine() {
        if (area.getScene() == null) return; // A locked note's file is showing instead.
        LineNumbers.ask(area.getCurrentParagraph() + 1, area.getParagraphs().size(), line -> {
            area.requestFocus();
            area.moveTo(line - 1, 0);
            area.showParagraphAtCenter(line - 1);
        });
    }

    // ================================================================ view

    private void moreMenu(Button anchor) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("Save as…  (Ctrl+Shift+S)");
        actions.add(() -> save(Boolean.TRUE));
        labels.add("Find  (Ctrl+F)");
        actions.add(() -> openFind(false));
        labels.add("Replace  (Ctrl+H)");
        actions.add(() -> openFind(true));
        labels.add("Go to line  (Ctrl+L)");
        actions.add(this::goToLine);
        labels.add(wrap ? "Don't wrap lines" : "Wrap lines");
        actions.add(() -> {
            wrap = !wrap;
            area.setWrapText(wrap);
            Prefs.put("editor_wrap", String.valueOf(wrap));
        });
        labels.add("Zoom in  (Ctrl +)");
        actions.add(() -> zoom(0.1));
        labels.add("Zoom out  (Ctrl -)");
        actions.add(() -> zoom(-0.1));
        if (file != null) {
            labels.add("Show in folder");
            actions.add(() -> {
                try {
                    new ProcessBuilder("explorer.exe", "/select,", file.toString()).start();
                } catch (Exception e) {
                    Ui.toast("Couldn't open the folder");
                }
            });
            String uuid = FileLinks.noteFor(file);
            if (uuid != null) {
                labels.add("Stop linking to its note");
                actions.add(() -> {
                    FileLinks.unlink(uuid);
                    showFile();
                    Ui.toast("The note and this file now go their own ways");
                });
            }
        }
        Ui.menu(anchor, labels, actions);
    }

    private void zoom(double by) {
        zoom = Math.max(0.5, Math.min(3, Math.round((zoom + by) * 10) / 10.0));
        applySize();
        Prefs.put("editor_zoom", String.valueOf(zoom));
        updateStatus();
    }

    private void applySize() {
        area.setStyle("-fx-font-family: '" + FONT + "'; -fx-font-size: " + Math.round(SIZE * zoom) + "px;");
    }

    /** How far the page still has to glide. */
    private double left;
    private final AnimationTimer glide = new AnimationTimer() {
        private long last;

        @Override
        public void start() {
            last = 0;
            super.start();
        }

        @Override
        public void handle(long now) {
            double ms = last == 0 ? 16 : Math.min(50, (now - last) / 1e6);
            last = now;
            double step = Math.abs(left) < 1 ? left : left * (1 - Math.exp(-ms / 55));
            left -= step;
            area.scrollYBy(step);
            if (left == 0) stop();
        }
    };

    /** The wheel: Ctrl zooms; a notch glides instead of jumping. A touchpad's small steps are smooth already. */
    private void scrolled(ScrollEvent e) {
        if (e.isShortcutDown()) {
            e.consume();
            if (e.getDeltaY() != 0) zoom(e.getDeltaY() > 0 ? 0.1 : -0.1);
            return;
        }
        if (Math.abs(e.getDeltaY()) < 30 || e.isDirect() || e.isInertia()) return;
        e.consume();
        double by = -e.getDeltaY() * 1.7;
        boolean still = left == 0;
        left = left * by < 0 ? by : left + by;
        if (still) glide.start();
    }

    private ContextMenu menu() {
        MenuItem undo = new MenuItem("Undo"), cut = new MenuItem("Cut"), copy = new MenuItem("Copy"), paste = new MenuItem("Paste"),
                all = new MenuItem("Select all");
        undo.setOnAction(e -> area.undo());
        cut.setOnAction(e -> area.cut());
        copy.setOnAction(e -> area.copy());
        paste.setOnAction(e -> area.paste());
        all.setOnAction(e -> area.selectAll());
        ContextMenu m = new ContextMenu(undo, new SeparatorMenuItem(), cut, copy, paste, new SeparatorMenuItem(), all);
        m.setOnShowing(e -> {
            boolean sel = area.getSelection().getLength() > 0;
            undo.setDisable(!area.isUndoAvailable());
            cut.setDisable(!sel);
            copy.setDisable(!sel);
            paste.setDisable(!Clipboard.getSystemClipboard().hasString());
        });
        return m;
    }

    private void setText(String text) {
        loading = true;
        area.replaceText(text);
        area.getUndoManager().forgetHistory();
        area.moveTo(0);
        area.requestFollowCaret();
        marked = false;
        loading = false;
        center.getChildren().setAll(page);
    }

    private void showFile() {
        fileName.setText(displayName());
        filePath.setText(file == null ? "Not saved yet" : file.toString());
        boolean linked = file != null && FileLinks.noteFor(file) != null;
        notesButton.setVisible(true);
        notesButton.setManaged(true);
        notesButton.setText(linked ? "Open note" : "Save to notes");
        notesButton.setGraphic(Ui.icon(linked ? Icons.NOTE_TEXT : Icons.ADD, 18, "on_brand_yellow"));
        Ui.tooltip(notesButton, linked ? "This file is a note: open it to add colour, pictures or a lock"
                : "Keep this file as a note: synced to your phone, and every change reaches this file");
        showDirty();
        updateStatus();
        NotesApp.refreshTabs();
        keep();
    }

    private void showDirty() {
        boolean d = dirty();
        if (d == shownDirty) return;
        shownDirty = d;
        dirtyDot.setVisible(d);
        NotesApp.refreshTabs();
    }

    private void updateStatus() {
        String charset = form == null ? "UTF-8" : form.charset().equals(StandardCharsets.UTF_8) ? (form.bom() ? "UTF-8 with BOM" : "UTF-8") : "Windows-1252";
        String endings = form == null || form.crlf() ? "Windows (CRLF)" : "Unix (LF)";
        status.setText("Ln " + (area.getCurrentParagraph() + 1) + ", Col " + (area.getCaretColumn() + 1) + "    ·    " + String.format("%,d", area.getLength()) + " characters    ·    "
                + Math.round(zoom * 100) + "%    ·    " + endings + "    ·    " + charset);
    }

    private static Button tool(Icons.Icon icon, String tip, Runnable action) {
        return Ui.iconButton(icon, 40, 22, "text_primary", tip, action);
    }

    private static javafx.scene.layout.Region gap(double w) {
        javafx.scene.layout.Region r = new javafx.scene.layout.Region();
        r.setMinWidth(w);
        return r;
    }

    /** True when a file could be opened by this app (any regular file; text is what it expects). */
    static boolean openable(Path p) {
        return p != null && Files.isRegularFile(p);
    }

    private void wrapSelection(String before, String after) {
        javafx.scene.control.IndexRange sel = area.getSelection();
        int start = sel.getStart(), end = sel.getEnd();
        String text = area.getText();
        if (start != end) {
            String selected = text.substring(start, end);
            if (selected.startsWith(before) && selected.endsWith(after) && selected.length() >= before.length() + after.length()) {
                String unwrapped = selected.substring(before.length(), selected.length() - after.length());
                area.replaceText(start, end, unwrapped);
                area.selectRange(start, start + unwrapped.length());
            } else {
                area.replaceText(start, end, before + selected + after);
                area.selectRange(start, start + before.length() + selected.length() + after.length());
            }
        } else {
            area.insertText(start, before + after);
            area.moveTo(start + before.length());
        }
        area.requestFocus();
    }
}
