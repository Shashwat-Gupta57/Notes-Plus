package org.flexstudios.notes.plus;

import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.scene.image.Image;
import javafx.scene.input.Clipboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.FileChooser;

import javax.imageio.ImageIO;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Everything done to a mind map's ideas (the keys, their options, naming, colours, pictures, links, undo),
 * for a mind map note ({@link MindMapEditor}) and a mind map in an Ultimate note ({@link UltimateBlocks})
 * alike. It is the canvas's listener and takes its keys.
 */
final class MindMapTools implements MindMapCanvas.Listener {

    interface Host {
        boolean readOnly();

        int noteId();

        void withFolder(Consumer<Path> then);

        /** The map changed, or is about to: saved a moment later. */
        void changed();

        /** More entries for an idea's options. */
        default void moreOptions(NoteData.MindNode node, List<String> labels, List<Runnable> actions) {}

        /** The badge of what's inside an idea was clicked (Ultimate notes). */
        default void openInside(NoteData.MindNode node) {}
    }

    private final MindMapCanvas map;
    private final Host host;

    MindMapTools(MindMapCanvas map, Host host) {
        this.map = map;
        this.host = host;
        map.listener = this;
        map.addEventFilter(KeyEvent.KEY_PRESSED, this::mapKeys);
    }

    @Override
    public void onRename(NoteData.MindNode node) {
        name(node, false);
    }

    @Override
    public void onOptions(NoteData.MindNode node) {
        showOptions(node);
    }

    @Override
    public void onOpenLink(NoteData.MindNode node) {
        openLinkedNote(node);
    }

    @Override
    public void onConnected() {
        host.changed();
        Ui.snackbar("Connected", Ui.SHORT);
    }

    @Override
    public void onStateChanging() {
        pushUndo();
    }

    @Override
    public void onGroupOptions(List<NoteData.MindNode> nodes, double sceneX, double sceneY) {
        showGroupOptions(nodes, sceneX, sceneY);
    }

    @Override
    public void onOpenInside(NoteData.MindNode node) {
        host.openInside(node);
    }

    private final java.util.ArrayDeque<String> undoStack = new java.util.ArrayDeque<>();
    private final java.util.ArrayDeque<String> redoStack = new java.util.ArrayDeque<>();

    void pushUndo() {
        if (host.readOnly()) return;
        String snapshot = NoteData.mindMapJson(map.model);
        if (!undoStack.isEmpty() && undoStack.peek().equals(snapshot)) return;
        undoStack.push(snapshot);
        if (undoStack.size() > 60) undoStack.removeLast();
        redoStack.clear();
        host.changed();
    }

    void undo() {
        if (host.readOnly() || undoStack.isEmpty()) {
            Ui.toast("Nothing to undo");
            return;
        }
        String current = NoteData.mindMapJson(map.model);
        redoStack.push(current);
        String prev = undoStack.pop();
        NoteData.MindMap restored = NoteData.mindMap(prev);
        map.setMap(restored);
        map.refresh();
        host.changed();
        Ui.toast("Undone");
    }

    void redo() {
        if (host.readOnly() || redoStack.isEmpty()) {
            Ui.toast("Nothing to redo");
            return;
        }
        String current = NoteData.mindMapJson(map.model);
        undoStack.push(current);
        String next = redoStack.pop();
        NoteData.MindMap restored = NoteData.mindMap(next);
        map.setMap(restored);
        map.refresh();
        host.changed();
        Ui.toast("Redone");
    }

    private void copyNode(NoteData.MindNode node) {
        javafx.scene.input.ClipboardContent cc = new javafx.scene.input.ClipboardContent();
        boolean hasContent = false;
        if (node.image != null) {
            try {
                java.nio.file.Path imgPath = NoteData.dir(host.noteId()).resolve(node.image);
                if (java.nio.file.Files.exists(imgPath)) {
                    cc.putFiles(List.of(imgPath.toFile()));
                    try {
                        Image fxImg = new Image(imgPath.toUri().toString());
                        if (!fxImg.isError()) cc.putImage(fxImg);
                    } catch (Exception ignored) {}
                    hasContent = true;
                }
            } catch (Exception ignored) {}
        }
        if (!node.text.isEmpty() || !node.sub.isEmpty()) {
            String str = node.text + (node.sub.isEmpty() ? "" : "\n" + node.sub);
            cc.putString(str);
            hasContent = true;
        }
        if (hasContent) {
            Clipboard.getSystemClipboard().setContent(cc);
            Ui.toast(node.image != null ? "Picture and idea copied" : "Idea copied");
        }
    }

    /** Tab: a child of the selection. Enter: a sibling. F2: rename. Delete: the branch. The map has the keyboard. */
    private void mapKeys(KeyEvent e) {
        if (host.readOnly()) return;
        NoteData.MindNode selected = map.selected();
        List<NoteData.MindNode> group = map.group();
        if (e.getCode() == KeyCode.ESCAPE && map.dropGroup()) {
            e.consume();
            return;
        }
        if (!group.isEmpty() && !host.readOnly() && (e.getCode() == KeyCode.DELETE || e.getCode() == KeyCode.BACK_SPACE)) {
            e.consume();
            deleteGroup(group);
            return;
        }
        if (e.isShortcutDown() && e.getCode() == KeyCode.Z) {
            e.consume();
            if (e.isShiftDown()) redo();
            else undo();
            return;
        } else if (e.isShortcutDown() && e.getCode() == KeyCode.Y) {
            e.consume();
            redo();
            return;
        } else if (e.isShortcutDown() && e.getCode() == KeyCode.C && selected != null) {
            e.consume();
            copyNode(selected);
            return;
        } else if (selected != null && ((e.getCode() == KeyCode.ENTER && (e.isShiftDown() || e.isAltDown()))
                || (e.isShortcutDown() && e.isShiftDown() && e.getCode() == KeyCode.S))) {
            e.consume();
            editSub(selected);
            return;
        } else if (selected != null && e.isShortcutDown() && e.getCode() == KeyCode.K) {
            e.consume();
            map.startConnecting(selected);
            Ui.snackbar("Click the idea to connect to", Ui.LONG, "Cancel", () -> map.startConnecting(null), null);
            return;
        } else if (selected != null && e.getCode() == KeyCode.SPACE && map.hasChildren(selected)) {
            e.consume();
            map.toggleCollapsed(selected);
            host.changed();
            return;
        } else if (e.isShortcutDown() && e.getCode() == KeyCode.V) {
            Clipboard cb = Clipboard.getSystemClipboard();
            File file = cb.hasFiles() ? cb.getFiles().stream().filter(RichBody::isPicture).findFirst().orElse(null) : null;
            Image image = file == null && cb.hasImage() ? cb.getImage() : null;
            if (file == null && image == null) return;
            e.consume();
            if (selected != null) {
                attach(selected, file, image);
            } else {
                // Nothing selected: the picture becomes a new idea off the centre.
                NoteData.MindNode idea = map.addChild(map.root());
                attach(idea, file, image);
            }
        } else if (e.getCode() == KeyCode.TAB) {
            e.consume();
            addChild(selected != null ? selected : map.root());
        } else if (e.getCode() == KeyCode.ENTER && selected != null) {
            e.consume();
            NoteData.MindNode parent = map.find(selected.parent);
            if (parent != null) addChild(parent);
            else name(selected, false);
        } else if (e.getCode() == KeyCode.F2 && selected != null) {
            e.consume();
            name(selected, false);
        } else if ((e.getCode() == KeyCode.DELETE || e.getCode() == KeyCode.BACK_SPACE)
                && selected != null && map.canRemove(selected)) {
            e.consume();
            map.removeBranch(selected);
        } else if (e.isShortcutDown() && (e.getCode() == KeyCode.EQUALS || e.getCode() == KeyCode.ADD)) {
            e.consume();
            map.zoomAt(map.getWidth() / 2, map.getHeight() / 2, 1.2);
        } else if (e.isShortcutDown() && (e.getCode() == KeyCode.MINUS || e.getCode() == KeyCode.SUBTRACT)) {
            e.consume();
            map.zoomAt(map.getWidth() / 2, map.getHeight() / 2, 1 / 1.2);
        } else if (e.isShortcutDown() && e.getCode() == KeyCode.DIGIT0) {
            e.consume();
            map.fit(true);
        }
    }

    // ================================================================ ideas

    /** Another centre for the map: its own tree, connected to the others only by connections. */
    void addCentralIdea() {
        pushUndo();
        name(map.addRoot(), true);
    }

    void addChild(NoteData.MindNode parent) {
        pushUndo();
        if (parent.collapsed) map.toggleCollapsed(parent);
        name(map.addChild(parent), true);
    }

    /**
     * Names an idea. For a new one, "Next idea" saves it and starts a sibling straight away,
     * so a brainstorm never leaves the keyboard.
     */
    void name(NoteData.MindNode node, boolean isNew) {
        name(node, isNew, false);
    }

    /** {@code behind}: the idea was just put between another and its parent; abandoned, it unwinds. */
    private void name(NoteData.MindNode node, boolean isNew, boolean behind) {
        boolean root = node.parent < 0;
        Runnable discard = () -> {
            if (isNew && (!root || map.canRemove(node)) && node.text.isEmpty()) {
                if (behind) map.unwrap(node);
                else map.removeBranch(node);
            }
            map.requestFocus();
        };
        Consumer<String> apply = text -> {
            if (!text.equals(node.text)) pushUndo();
            node.text = text;
            map.select(node);
            map.refresh();
            map.requestFocus();
        };
        Ui.prompt(root ? "Central idea" : isNew ? "New idea" : "Rename", null,
                root ? "What is this map about?" : "An idea", node.text, "Done",
                apply, discard,
                isNew && !root ? "Next idea" : null,
                text -> {
                    apply.accept(text);
                    NoteData.MindNode parent = map.find(node.parent);
                    if (parent != null) name(map.addChild(parent), true);
                });
    }

    void showOptions(NoteData.MindNode node) {
        boolean root = node.parent < 0;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("Rename");
        actions.add(() -> name(node, false));
        labels.add("Add idea");
        actions.add(() -> addChild(node));
        if (!root) {
            labels.add("Add idea behind");
            actions.add(() -> {
                NoteData.MindNode behind = map.insertBehind(node);
                if (behind != null) name(behind, true, true);
            });
        }
        labels.add(node.sub.isEmpty() ? "Add sub-text" : "Edit sub-text");
        actions.add(() -> editSub(node));
        labels.add("Idea colour");
        actions.add(() -> pickFill(List.of(node)));
        labels.add("Branch colour");
        actions.add(() -> pickColor(node));
        if (map.hasChildren(node)) {
            labels.add(node.collapsed ? "Unfold branch" : "Fold branch");
            actions.add(() -> {
                map.toggleCollapsed(node);
                host.changed();
            });
        }
        if (node.hasLink()) {
            labels.add("Open linked note");
            actions.add(() -> openLinkedNote(node));
            labels.add("Remove note link");
            actions.add(() -> {
                pushUndo();
                node.setLink(null);
                map.draw();
            });
        } else {
            labels.add("Link to a note…");
            actions.add(() -> pickNoteToLink(node));
        }
        labels.add(node.image == null ? "Add a picture…" : "Change picture…");
        actions.add(() -> choosePicture(node));
        if (node.image != null) {
            labels.add("View picture");
            actions.add(() -> MediaViewer.open(NoteData.dir(host.noteId()).resolve(node.image), false));
            labels.add("Remove picture");
            actions.add(() -> {
                pushUndo();
                node.image = null;
                map.refresh();
            });
        }
        host.moreOptions(node, labels, actions);
        labels.add("Connect to another idea…");
        actions.add(() -> {
            map.startConnecting(node);
            Ui.snackbar("Click the idea to connect to", Ui.LONG, "Cancel", () -> map.startConnecting(null), null);
        });
        if (map.hasCrossLinks(node)) {
            labels.add("Remove its connections");
            actions.add(() -> map.removeCrossLinks(node));
        }
        labels.add("Add another central idea");
        actions.add(this::addCentralIdea);
        if (map.canRemove(node)) {
            labels.add(root ? "Delete this central idea and its ideas" : "Delete branch");
            actions.add(() -> map.removeBranch(node));
        }
        Ui.dialog().title(node.text.isEmpty() ? "Idea" : node.text).items(labels, actions).show();
    }

    /**
     * Right-click on ideas selected together (Ctrl+drag): what can be done to all of them at once,
     * each one step for Ctrl+Z.
     */
    private void showGroupOptions(List<NoteData.MindNode> nodes, double sceneX, double sceneY) {
        if (host.readOnly() || nodes.size() < 2) return;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        labels.add("Idea colour…");
        actions.add(() -> pickFill(nodes));
        labels.add("Branch colour…");
        actions.add(() -> pickGroupColor(nodes));
        labels.add("Connect all to another idea…");
        actions.add(() -> {
            map.startConnectingGroup(nodes);
            Ui.snackbar("Click the idea to connect them to", Ui.LONG, "Cancel", () -> map.startConnectingGroup(null), null);
        });
        boolean pictures = false;
        for (NoteData.MindNode n : nodes) pictures |= n.image != null;
        if (map.anyCrossLinks(nodes)) {
            labels.add("Remove their connections");
            actions.add(() -> map.removeCrossLinksOf(nodes));
        }
        if (pictures) {
            labels.add("Remove their pictures");
            actions.add(() -> {
                pushUndo();
                for (NoteData.MindNode n : nodes) n.image = null;
                map.selectGroup(nodes);
                map.refresh();
            });
        }
        labels.add("Delete " + nodes.size() + " ideas");
        actions.add(() -> deleteGroup(nodes));
        Ui.menuAt(sceneX, sceneY, nodes.size() + " ideas selected", labels, actions);
    }

    /** Deletes ideas selected together, with everything under them; Ctrl+Z brings them back. */
    private void deleteGroup(List<NoteData.MindNode> nodes) {
        int gone = map.removeAll(nodes);
        if (gone > 0) Ui.snackbar(gone == 1 ? "1 idea deleted" : gone + " ideas deleted", Ui.SHORT, "Undo", this::undo, null);
        map.requestFocus();
    }

    private void pickGroupColor(List<NoteData.MindNode> nodes) {
        String[] colorNames = {"Blue", "Green", "Orange", "Purple", "Red", "Teal", "Grey"};
        String[] names = new String[colorNames.length + 1];
        names[0] = "Same as the branches they're on";
        System.arraycopy(colorNames, 0, names, 1, colorNames.length);
        int common = nodes.get(0).color;
        for (NoteData.MindNode n : nodes) if (n.color != common) common = -1;
        Ui.dialog().title("Branch colour of " + nodes.size() + " ideas").singleChoice(names, common, which -> {
            pushUndo();
            for (NoteData.MindNode n : nodes) n.color = which;
            map.selectGroup(nodes);
            map.refresh();
        }).show();
    }

    /** Sub-text: more about an idea, shown smaller under it. Empty removes it. */
    private void editSub(NoteData.MindNode node) {
        javafx.scene.control.TextArea area = new javafx.scene.control.TextArea(node.sub);
        area.setPromptText("More about this idea");
        area.setWrapText(true);
        area.setPrefRowCount(4);
        Ui.dialog().title("Sub-text").content(area).width(420)
                .positive("Done", () -> {
                    String sub = area.getText().trim();
                    if (!sub.equals(node.sub)) pushUndo();
                    node.sub = sub;
                    map.select(node);
                    map.refresh();
                    map.requestFocus();
                })
                .negative("Cancel", map::requestFocus)
                .show();
        Platform.runLater(area::requestFocus);
    }

    /** The idea's own colour, filling it (one idea or several); their lines keep theirs. */
    private void pickFill(List<NoteData.MindNode> nodes) {
        String[] colorNames = {"Blue", "Green", "Orange", "Purple", "Red", "Teal", "Grey"};
        String[] names = new String[colorNames.length + 1];
        boolean roots = true;
        for (NoteData.MindNode n : nodes) roots &= n.parent < 0;
        names[0] = roots ? "Yellow (default)" : "None (default)";
        System.arraycopy(colorNames, 0, names, 1, colorNames.length);
        int common = nodes.get(0).fill;
        for (NoteData.MindNode n : nodes) if (n.fill != common) common = -1;
        String title = nodes.size() == 1 ? "Idea colour" : "Colour of " + nodes.size() + " ideas";
        Ui.dialog().title(title).singleChoice(names, common, which -> {
            pushUndo();
            for (NoteData.MindNode n : nodes) n.fill = which;
            if (nodes.size() > 1) map.selectGroup(nodes);
            map.refresh();
        }).show();
    }

    /** The colour of the lines out of an idea (and its outline); on a central idea, its branches'. */
    private void pickColor(NoteData.MindNode node) {
        String[] colorNames = {"Blue", "Green", "Orange", "Purple", "Red", "Teal", "Grey"};
        String[] names = new String[colorNames.length + 1];
        names[0] = node.parent < 0 ? "Each branch its own (default)" : "Same as the branch it's on";
        System.arraycopy(colorNames, 0, names, 1, colorNames.length);
        Ui.dialog().title("Branch colour").singleChoice(names, node.color, which -> {
            if (which != node.color) pushUndo();
            node.color = which;
            map.refresh();
        }).show();
    }

    // ============================================================== pictures

    private void choosePicture(NoteData.MindNode node) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Add a picture");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Pictures",
                "*.jpg", "*.jpeg", "*.png", "*.gif", "*.bmp"));
        File file = chooser.showOpenDialog(NotesApp.stage());
        if (file != null) attach(node, file, null);
    }

    /** Keeps the picture in the note's folder and shows it in the idea. */
    private void attach(NoteData.MindNode node, File file, Image image) {
        String ext = file == null ? ".png" : file.getName().substring(Math.max(0, file.getName().lastIndexOf('.'))).toLowerCase();
        String name = "IMG_" + System.currentTimeMillis() + "_" + node.id + ext;
        var buffered = image == null ? null : SwingFXUtils.fromFXImage(image, null);
        host.withFolder(dir -> NoteStore.load(s -> {
            try {
                if (file != null) java.nio.file.Files.copy(file.toPath(), dir.resolve(name));
                else ImageIO.write(buffered, "png", dir.resolve(name).toFile());
                return dir;
            } catch (Exception ex) {
                return null;
            }
        }, saved -> {
            if (saved == null) {
                Ui.toast("Couldn't add that picture");
                return;
            }
            pushUndo();
            map.setFolder(saved);
            node.image = name;
            map.select(node);
            map.refresh();
        }));
    }

    /** Obsidian-style: an idea can point at any other note and open it. */
    private void pickNoteToLink(NoteData.MindNode node) {
        NoteStore.load(NoteStore::all, all -> {
            List<NoteEntity> others = new ArrayList<>();
            for (NoteEntity n : all) if (n.getId() != host.noteId() && !n.isHidden()) others.add(n); // Hidden notes stay out of sight.
            if (others.isEmpty()) {
                Ui.toast("No other notes to link yet");
                return;
            }
            List<String> labels = new ArrayList<>();
            List<Runnable> actions = new ArrayList<>();
            for (NoteEntity n : others) {
                String t = n.getTitle() == null || n.getTitle().isEmpty() ? "Untitled" : n.getTitle();
                labels.add(NoteData.kind(n.getType()).label() + "  ·  " + t);
                actions.add(() -> {
                    pushUndo();
                    node.setLink(n);
                    map.draw();
                });
            }
            Ui.dialog().title("Link to a note").items(labels, actions).show();
        });
    }

    private void openLinkedNote(NoteData.MindNode node) {
        int id = node.link;
        String uuid = node.linkUuid;
        NoteStore.load(s -> {
            NoteEntity found = uuid != null ? s.byUuid(uuid) : s.byId(id);
            return found == null || found.isDeleted() || found.getTrashed() > 0 ? null : found;
        }, target -> {
            if (target == null) {
                Ui.toast("That note no longer exists");
                node.setLink(null);
                map.draw();
                return;
            }
            NotesApp.open(NoteData.editor(target.getType(), target.getId()));
        });
    }
}
