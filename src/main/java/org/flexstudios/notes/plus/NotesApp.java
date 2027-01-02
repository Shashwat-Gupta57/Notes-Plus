package org.flexstudios.notes.plus;

import javafx.animation.FadeTransition;
import javafx.animation.ParallelTransition;
import javafx.animation.TranslateTransition;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.scene.text.Font;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;
import javafx.util.Duration;

import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * The windows. Each is a stack of {@link Screen}s (the notes grid at the bottom, an editor on
 * top) with its own {@link Ui#layer} for dialogs and snackbars. There is one process and one
 * {@link NoteStore}, so every window sees every write the moment it lands: ten windows on the
 * grid all move a note that was just edited, synced or recoloured.
 *
 * A window may hold several such stacks: its tabs, in a bar along its bottom edge that shows only while
 * there are two or more ({@link TabBar}). A tab with a hidden space in it can't be switched away from
 * (the bar goes while one is open), and no tab ever names one.
 *
 * More windows come from "New window" (Ctrl+Shift+N), an editor's pop-out button, and a file
 * opened from Explorer while a note is open. The hidden spaces open in the window whose notes
 * were swiped.
 *
 * Editors save when they are left, when their window loses focus and when it closes: the
 * phone's "save on pause". Closing the last window waits for those writes to land.
 */
public class NotesApp extends Application {

    private static NotesApp app;

    /** One window: its stage, its screens and its floating layer. */
    static final class Win {
        private static int nextWinId = 1;
        final int id = nextWinId++;
        final Stage stage;
        private final StackPane screens = new StackPane();
        /** Each tab's screens; {@link #stack} is the one showing. */
        private final List<Deque<Screen>> tabs = new ArrayList<>(List.of(new ArrayDeque<>()));
        private Deque<Screen> stack = tabs.get(0);
        private final TabBar bar = new TabBar(this);
        private final StackPane layer = new StackPane();
        private final Pane underlines = new Pane();

        Win(Stage stage) {
            this.stage = stage;
            layer.setPickOnBounds(false);
            javafx.scene.layout.VBox body = new javafx.scene.layout.VBox(screens, bar);
            javafx.scene.layout.VBox.setVgrow(screens, javafx.scene.layout.Priority.ALWAYS);
            screens.setMinHeight(0);
            StackPane root = new StackPane(body, underlines, layer);
            Scene scene = new Scene(root, 1120, 780);
            scene.getStylesheets().add(NotesApp.class.getResource("styles.css").toExternalForm());
            Theme.attach(scene);
            scene.addEventFilter(KeyEvent.KEY_PRESSED, this::onKey);
            Links.attach(scene, underlines);
            TextDrag.attach(scene);
            stage.setTitle("Notes+");
            stage.setMinWidth(420);
            stage.setMinHeight(560);
            try (InputStream icon = NotesApp.class.getResourceAsStream("icon.png")) {
                if (icon != null) stage.getIcons().add(new Image(icon));
            } catch (Exception ignored) {
                // No icon: the default one.
            }
            stage.setScene(scene);
            AppLog.windowOpened(id, stage.getTitle() != null ? stage.getTitle() : "Notes+", WINDOWS.size() + 1);
            // Leaving the window is the phone's "app to the background": save, then sync.
            stage.focusedProperty().addListener((o, was, is) -> {
                if (is) {
                    use(this);
                    AppLog.windowFocused(id, stage.getTitle() != null ? stage.getTitle() : "Notes+");
                }
                if (!is && top() != null) top().onPause();
                if (!is) NoteStore.write(s -> NoteSync.schedule());
                if (!is) {
                    Vault.windowLeft();
                    ChatSpace.windowLeft();
                } else {
                    Vault.windowReturned();
                    ChatSpace.windowReturned();
                    FileLinks.syncLater(); // Files edited elsewhere while away: their notes take them.
                }
            });
            stage.setOnCloseRequest(this::closing);
            // Closed, or closed by the app itself (a note withdrawn while it was open in its own window).
            stage.setOnHidden(e -> {
                WINDOWS.remove(this);
                Theme.detach(scene);
                if (active == this) {
                    active = null;
                    if (!WINDOWS.isEmpty()) use(WINDOWS.get(WINDOWS.size() - 1));
                }
                if (WINDOWS.isEmpty()) Background.lastWindowClosed();
            });
        }

        Screen top() {
            return stack.peek();
        }

        /** Every screen of every tab. */
        private List<Screen> all() {
            List<Screen> out = new ArrayList<>();
            for (Deque<Screen> t : tabs) out.addAll(t);
            return out;
        }

        int tabCount() {
            return tabs.size();
        }

        int tab() {
            return tabs.indexOf(stack);
        }

        Screen topOf(int tab) {
            return tabs.get(tab).peek();
        }

        /** Whether the tabs may show and be switched: more than one, and no hidden space open. */
        boolean tabbed() {
            return tabs.size() > 1 && !holdsHiddenSpace();
        }

        /** Shows tab {@code i}, leaving the one showing as another window taking the focus would. */
        void select(int i) {
            if (i < 0 || i >= tabs.size() || tabs.get(i) == stack || holdsHiddenSpace()) return;
            if (top() != null) top().onPause();
            MainView left = home();
            if (left != null) left.leaveHidden(); // Hidden notes don't wait in a tab.
            show(tabs.get(i));
        }

        private void show(Deque<Screen> tab) {
            use(this);
            Ui.closeSnack(false);
            stack = tab;
            screens.getChildren().setAll(top().view());
            top().onResume();
            bar.refresh();
        }

        /** A tab of its own for {@code first}, shown. */
        void addTab(Screen first) {
            if (holdsHiddenSpace()) return;
            if (top() != null) top().onPause();
            MainView left = home();
            if (left != null) left.leaveHidden();
            Deque<Screen> tab = new ArrayDeque<>();
            tab.push(first);
            tabs.add(tabs.indexOf(stack) + 1, tab);
            show(tab);
        }

        /** Another tab like this one: an empty page beside a file, else the notes. */
        void another() {
            addTab(top() instanceof MainView m && m.shownEditor() != null ? MainView.editor() : new MainView());
        }

        /** Closes tab {@code i}: its screens are left, as closing a window leaves them. The last tab closes the window. */
        void closeTab(int i) {
            if (i < 0 || i >= tabs.size()) return;
            if (tabs.size() == 1) {
                stage.fireEvent(new WindowEvent(stage, WindowEvent.WINDOW_CLOSE_REQUEST));
                return;
            }
            Deque<Screen> tab = tabs.get(i);
            // Unsaved text in its Editor: ask first.
            if (tab.peekLast() instanceof MainView m && !m.mayClose(() -> closeTab(tabs.indexOf(tab)))) return;
            Deque<Screen> next = tab == stack ? tabs.get(i == 0 ? 1 : i - 1) : stack;
            tabs.remove(i);
            if (tab.peekLast() instanceof MainView m) m.forgetEditor();
            if (tab == stack) Ui.closeSnack(false);
            for (Screen s : tab) {
                s.onPause();
                s.onDestroy();
            }
            if (tab == stack) show(next);
            else bar.refresh();
        }

        void moveTab(int from, int to) {
            if (from == to || from < 0 || to < 0 || from >= tabs.size() || to >= tabs.size()) return;
            tabs.add(to, tabs.remove(from));
            bar.refresh();
        }

        /** Takes tab {@code i} out, as it is, for another window. Null when it's the only one. */
        private Deque<Screen> takeTab(int i) {
            if (tabs.size() < 2 || holdsHiddenSpace()) return null;
            Deque<Screen> tab = tabs.get(i);
            if (tab.peek() != null) tab.peek().onPause();
            if (tab.peekLast() instanceof MainView m) m.leaveHidden();
            tabs.remove(i);
            if (tab == stack) show(tabs.get(Math.max(0, i - 1)));
            else bar.refresh();
            return tab;
        }

        /** The notes grid at the bottom of this window, if it has one. */
        MainView home() {
            return stack.peekLast() instanceof MainView m ? m : null;
        }

        /**
         * Closing leaves every screen, as Back would: a recording in progress is kept, an empty
         * new note is thrown away. The last window also lets the writes land before the end.
         */
        private void closing(WindowEvent e) {
            // The last window: what the Editor has open is kept for the next start. Otherwise unsaved text
            // asks first; closing again after the answer.
            boolean kept = WINDOWS.size() == 1 && TextEditorView.keepAll();
            for (Deque<Screen> t : tabs) {
                if (!kept && t.peekLast() instanceof MainView m
                        && !m.mayClose(() -> stage.fireEvent(new WindowEvent(stage, WindowEvent.WINDOW_CLOSE_REQUEST)))) {
                    e.consume();
                    if (t != stack) select(tabs.indexOf(t)); // The one that asked.
                    return;
                }
            }
            if (!kept) for (Deque<Screen> t : tabs) if (t.peekLast() instanceof MainView m) m.forgetEditor();
            Ui.closeSnack(false);
            boolean hidden = holdsHiddenSpace();
            for (Screen s : all()) {
                s.onPause();
                s.onDestroy();
            }
            tabs.clear();
            stack = new ArrayDeque<>();
            WINDOWS.remove(this);
            AppLog.windowClosed(id, WINDOWS.size());
            if (active == this) active = WINDOWS.isEmpty() ? null : WINDOWS.get(WINDOWS.size() - 1);
            if (active != null) use(active);
            if (hidden || WINDOWS.isEmpty()) {
                if (Vault.isOpen()) Vault.close();
                if (ChatSpace.isOpen()) ChatSpace.close();
            }
        }

        /** A vault or chat screen is in this window (they sit over the notes, never under an editor). */
        private boolean holdsHiddenSpace() {
            for (Screen s : all()) if (!(s instanceof MainView) && !(s instanceof NoteEditor)) return true;
            return false;
        }

        private void onKey(KeyEvent e) {
            if (Ui.hasModal()) {
                if (Ui.isBack(e) || (e.isShortcutDown() && e.getCode() == KeyCode.W)) {
                    Ui.dismissTop();
                    e.consume();
                }
                return;
            }
            Screen top = top();
            if (top == null) return;
            if (e.isShortcutDown() && e.isShiftDown() && e.getCode() == KeyCode.N) {
                e.consume();
                newWindow();
                return;
            }
            // Tabs: Ctrl+T another, Ctrl+Tab the next, Ctrl+Shift+Tab the one before.
            if (e.isShortcutDown() && e.getCode() == KeyCode.T && !e.isShiftDown() && !holdsHiddenSpace()) {
                e.consume();
                another();
                return;
            }
            if (e.isControlDown() && e.getCode() == KeyCode.TAB && tabbed()) {
                e.consume();
                select(Math.floorMod(tab() + (e.isShiftDown() ? -1 : 1), tabs.size()));
                return;
            }
            // A mind map with the keyboard: Ctrl+K connects the selected idea, Esc lets go of a selected group; in an
            // Ultimate note undo and zoom are the map's too.
            if (stage.getScene().getFocusOwner() instanceof MindMapCanvas m && !m.locked) {
                if (e.isShortcutDown() && e.getCode() == KeyCode.K && m.selected() != null) return;
                if (e.getCode() == KeyCode.ESCAPE && !m.group().isEmpty()) return;
                if (m.embedded && e.isShortcutDown() && MAP_KEYS.contains(e.getCode())) return;
            }
            // Ctrl+K: notes and commands, on the notes and in a note; never over the hidden spaces.
            if (e.isShortcutDown() && e.getCode() == KeyCode.K && !holdsHiddenSpace()
                    && (top instanceof MainView || top instanceof NoteEditor)) {
                e.consume();
                Palette.show(home());
                return;
            }
            // Ctrl+W: closes an open note/editor or screen, or its window if pop-out.
            if (e.isShortcutDown() && e.getCode() == KeyCode.W) {
                if (top instanceof NoteEditor || top instanceof ViewerView || stack.size() > 1 || home() == null) {
                    e.consume();
                    back(this);
                    return;
                }
                if (tabbed()) { // Its notes grid: the tab goes.
                    e.consume();
                    closeTab(tab());
                    return;
                }
                TextEditorView file = top instanceof MainView m ? m.shownEditor() : null;
                if (file == null || file.pristine()) { // The notes, or an empty Editor page: the window goes. A file closes first.
                    e.consume();
                    closeTab(tab());
                    return;
                }
            }
            // A note in a window of its own closes the window when it is left.
            if (Ui.isBack(e) && (stack.size() > 1 || home() == null)) {
                e.consume();
                back(this);
                return;
            }
            top.onKey(e);
        }
    }

    private static final java.util.Set<KeyCode> MAP_KEYS = java.util.EnumSet.of(KeyCode.Z, KeyCode.Y,
            KeyCode.EQUALS, KeyCode.PLUS, KeyCode.ADD, KeyCode.MINUS, KeyCode.SUBTRACT, KeyCode.DIGIT0);
    private static final List<Win> WINDOWS = new ArrayList<>();
    /** The window last focused: where screens open, and where dialogs and toasts show. */
    private static Win active;

    private static void use(Win w) {
        active = w;
        Ui.layer = w.layer;
        Links.useOverlay(w.underlines);
    }

    /** A new window, offset a little from the current one, with {@code first} as its only screen. */
    private static Win window(Screen first) {
        Win w = new Win(new Stage());
        if (active != null) {
            w.stage.setX(active.stage.getX() + 32);
            w.stage.setY(active.stage.getY() + 32);
            w.stage.setWidth(active.stage.getWidth());
            w.stage.setHeight(active.stage.getHeight());
        }
        WINDOWS.add(w);
        use(w);
        Background.windowOpened();
        push(w, first, false);
        w.stage.show();
        w.stage.toFront();
        AppLog.info("[MULTI-WINDOW] Created window #" + w.id + " with screen: " + first.getClass().getSimpleName() + ". Total active windows: " + WINDOWS.size());
        return w;
    }

    /** Another window on the notes. */
    static void newWindow() {
        window(new MainView());
    }

    /** Another tab in the current window. */
    static void newTab(Screen first) {
        active.addTab(first);
    }

    /**
     * A tab dragged out of its window and let go at a point on the screen: into the window there, or a
     * new one there.
     */
    static void dropTab(Win from, int tab, double screenX, double screenY) {
        Win onto = null;
        for (Win w : WINDOWS) {
            if (w != from && !w.holdsHiddenSpace() && new javafx.geometry.Rectangle2D(w.stage.getX(), w.stage.getY(),
                    w.stage.getWidth(), w.stage.getHeight()).contains(screenX, screenY)) onto = w;
        }
        Deque<Screen> screens = from.takeTab(tab);
        if (screens == null) return;
        if (onto == null) {
            Win w = new Win(new Stage());
            w.stage.setWidth(from.stage.getWidth());
            w.stage.setHeight(from.stage.getHeight());
            w.stage.setX(screenX - 120);
            w.stage.setY(screenY - 40);
            w.tabs.set(0, screens);
            WINDOWS.add(w);
            w.show(screens);
            w.stage.show();
            onto = w;
        } else {
            if (onto.top() != null) onto.top().onPause();
            onto.tabs.add(screens);
            onto.show(screens);
        }
        onto.stage.toFront();
        onto.stage.requestFocus();
        for (Win w : WINDOWS) w.bar.refresh();
    }

    /** Every window's tabs, named anew (a note got a title). */
    static void refreshTabs() {
        for (Win w : WINDOWS) w.bar.refresh();
    }

    /** {@code editor} in a window of its own. */
    static void popOut(Screen editor) {
        Win w = window(editor);
        w.stage.setWidth(Math.min(w.stage.getWidth(), 900));
    }

    @Override
    public void stop() {
        TextEditorView.keepAll(); // Quit with windows still open (an update): the same as closing them.
        Reminders.stop();
    }

    @Override
    public void start(Stage stage) {
        app = this;
        Platform.setImplicitExit(false); // Background says when.
        Win main = new Win(stage);
        WINDOWS.add(main);
        use(main);
        // The window at once, then what's in it: together they'd show nothing for twice as long.
        stage.getScene().addPostLayoutPulseListener(new Runnable() {
            @Override
            public void run() {
                stage.getScene().removePostLayoutPulseListener(this);
                Platform.runLater(() -> fill(main));
            }
        });
        stage.show();
    }

    private void fill(Win main) {
        Instance.listen(NotesApp::openFile, NotesApp::shareToVault, NotesApp::newWindow);
        if (WINDOWS.isEmpty()) return; // Closed already.
        for (String face : new String[]{"Regular", "Medium", "Bold", "Light", "Italic", "BoldItalic"}) {
            try (InputStream in = NotesApp.class.getResourceAsStream("fonts/Roboto-" + face + ".ttf")) {
                if (in != null) Font.loadFont(in, 14);
            } catch (Exception ignored) {
                // Falls back to the system font.
            }
        }
        NoteStore.get().observe(NotesApp::refreshTabs);

        NoteStore.write(NoteStore::sweepTombstones);
        NoteStore.write(Bin::sweepAtStart);
        VaultStore.IO.execute(VaultVideo::sweep); // A crash may have left a playback copy.
        if (Account.uid() != null) NoteSync.startLive();
        NoteSync.startPeriodic();
        Reminders.start();
        Thread tidy = new Thread(() -> Setup.pruneUpdates(null), "np-tidy-updates"); // Older downloaded updates go.
        tidy.setDaemon(true);
        tidy.start();
        ChatStore.IO.execute(ChatMedia::sweepPlain); // A crash may have left a playing voice note.
        ChatSync.startPeriodic();
        ChatSync.schedule();
        open(new MainView());
        // The first run asks for the app's lock, as the phone does.
        if (!Vault.isSetupDone()) open(new SetupLockView());
        Updates.checkSoon();
        // The files and unsaved text the Editor had open, in tabs behind the notes.
        if (Vault.isSetupDone()) {
            for (EditorDrafts.Draft d : EditorDrafts.all()) {
                MainView m = MainView.editor(d);
                if (m != null) main.tabs.add(new ArrayDeque<>(List.of(m)));
                else EditorDrafts.drop(d.id());
            }
            main.bar.refresh();
        }
        // A text file double-clicked in Explorer (or "Open with Notes+").
        List<String> args = getParameters().getRaw();
        if (!args.isEmpty() && args.get(0).equals(VaultShare.FLAG)) {
            shareToVault(args.subList(1, args.size()).stream().map(a -> java.nio.file.Path.of(a).toAbsolutePath()).toList());
            args = List.of();
        }
        VaultShare.updateLater();
        for (String arg : args) {
            java.nio.file.Path p = java.nio.file.Path.of(arg);
            if (TextEditorView.openable(p)) openFile(p);
        }
        FileLinks.syncLater();
    }

    /** The current window's stage (for file choosers and the like). */
    static Stage stage() {
        return active == null ? null : active.stage;
    }

    /**
     * Opens a text file in the Editor, in a window showing the notes. If a note is open in
     * every window, the file gets a new window, so no note is closed to make room for it.
     */
    static void openFile(java.nio.file.Path file) {
        if (app == null) return;
        if (!Vault.isSetupDone()) return; // The first run's lock comes first.
        showNotesWindow();
        if (NoteExport.isExport(file)) NoteExport.importFile(file); // An exported note comes back as a note.
        else openInEditor(file);
    }

    /**
     * Photos and videos sent from a file manager ({@link VaultShare}): into the vault that is open, or the one
     * whose lock is entered now; {@link GalleryView} asks for the album.
     */
    static void shareToVault(List<java.nio.file.Path> files) {
        if (app == null) return;
        Win gallery = null;
        for (Win w : WINDOWS) if (w.top() instanceof GalleryView) gallery = w;
        if (gallery != null) front(gallery);
        else showNotesWindow();
        if (!Vault.isSetupDone()) {
            Ui.toast("Set a lock first, then send them again");
            return;
        }
        List<java.nio.file.Path> media = VaultShare.media(files);
        if (media.isEmpty()) {
            Ui.toast("Only photos and videos can go in the vault");
            return;
        }
        VaultShare.hold(media);
        Win open = gallery;
        // Coming to the front may lock a vault left open too long: then its lock screen is already there.
        javafx.animation.PauseTransition settled = new javafx.animation.PauseTransition(Duration.millis(300));
        settled.setOnFinished(e -> {
            if (open != null && open.top() instanceof GalleryView g) g.takeShared();
            else if (active != null && !(active.top() instanceof UnlockView u && u.forGallery())) open(new UnlockView());
        });
        settled.play();
    }

    private static void front(Win w) {
        if (w.stage.isIconified()) w.stage.setIconified(false);
        w.stage.show();
        w.stage.toFront();
        w.stage.requestFocus();
        use(w);
    }

    /** Brings a window showing the notes to the front, or makes one: nothing open is closed for it. */
    private static void showNotesWindow() {
        Win target = active != null && active.top() instanceof MainView ? active : null;
        for (int i = WINDOWS.size() - 1; target == null && i >= 0; i--) {
            if (WINDOWS.get(i).top() instanceof MainView) target = WINDOWS.get(i);
        }
        if (target == null) target = window(new MainView());
        front(target);
    }

    /** Shows {@code file} in the Editor: its own tab if it's open, an empty Editor page if that's showing, else a new tab. */
    static void openInEditor(java.nio.file.Path file) {
        for (Win w : WINDOWS) {
            for (Deque<Screen> t : w.tabs) {
                if (t.size() != 1 || w.holdsHiddenSpace() || !(t.peek() instanceof MainView m) || !m.holds(file)) continue;
                w.select(w.tabs.indexOf(t));
                m.showEditor(null);
                w.stage.toFront();
                w.stage.requestFocus();
                return;
            }
        }
        TextEditorView here = active.top() instanceof MainView m ? m.shownEditor() : null;
        if (here == null || !here.pristine()) {
            MainView tab = MainView.editor();
            active.addTab(tab);
            tab.showEditor(file);
        } else {
            here.openPath(file);
        }
    }

    /** The screen on top of the current window, or null. */
    static Screen current() {
        return active == null ? null : active.top();
    }

    /**
     * Opens {@code url} in the default browser, dispatched to the FX thread for HostServices
     * and proper Windows shell integration.
     */
    static void openInBrowser(String url) {
        javafx.application.Platform.runLater(() -> {
            try {
                if (app != null && app.getHostServices() != null) {
                    app.getHostServices().showDocument(url);
                    return;
                }
            } catch (Exception ignored) {
                // Fallback below.
            }
            try {
                if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE)) {
                    java.awt.Desktop.getDesktop().browse(java.net.URI.create(url));
                    return;
                }
            } catch (Exception ignored) {
                // Next way.
            }
            try {
                if (System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
                    new ProcessBuilder("cmd", "/c", "start", "", url).start();
                    return;
                }
            } catch (Exception ignored) {
                // Next way.
            }
            try {
                if (System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("mac")) {
                    new ProcessBuilder("open", url).start();
                    return;
                }
            } catch (Exception ignored) {
                // Next way.
            }
            try {
                new ProcessBuilder("xdg-open", url).start();
            } catch (Exception ignored) {
                // Out of ways.
            }
        });
    }

    /** Puts {@code screen} on top of the current window, pausing the one below. */
    static void open(Screen screen) {
        push(active, screen, true);
    }

    private static void push(Win w, Screen screen, boolean animate) {
        Screen below = w.top();
        if (below != null) below.onPause();
        Ui.closeSnack(false);
        w.stack.push(screen);
        Node view = screen.view();
        w.screens.getChildren().setAll(view);
        if (below != null && animate) enter(view);
        screen.onResume();
        w.bar.refresh();
    }

    /**
     * Leaves the notes open in the current window (each saves as it goes), back to its notes grid.
     * A note's own window keeps its note: there is no grid to go back to.
     */
    static void toHome() {
        Win w = active;
        if (w == null) return;
        while (w.stack.size() > 1 && w.top() instanceof NoteEditor) {
            Screen before = w.top();
            back(w);
            if (w.top() == before) return; // It asked to stay.
        }
    }

    /** Whether the current window shows a hidden space: links between notes never open over one. */
    static boolean hiddenSpaceOpen() {
        return active != null && active.holdsHiddenSpace();
    }

    /** The note open on top of the current window, or null. */
    static NoteEditor topEditor() {
        return active != null && active.top() instanceof NoteEditor ed ? ed : null;
    }

    /** Closes the top screen of the current window (asking it first) and resumes the one below. */
    static void back() {
        back(active);
    }

    /** Leaves {@code screen}, in whichever window it is on top of. */
    static void leave(Screen screen) {
        for (Win w : WINDOWS) {
            if (w.top() == screen) {
                back(w);
                return;
            }
            // On top of a tab that isn't showing: it goes without the window moving.
            for (Deque<Screen> t : w.tabs) {
                if (t == w.stack || t.peek() != screen) continue;
                if (t.size() == 1) {
                    w.closeTab(w.tabs.indexOf(t));
                } else {
                    t.pop();
                    screen.onPause();
                    screen.onDestroy();
                    w.bar.refresh();
                }
                return;
            }
        }
    }

    /** Closes an open note immediately across any window if its access was withdrawn or it was deleted remotely. */
    static void forceCloseNote(int noteId, String reason) {
        javafx.application.Platform.runLater(() -> {
            for (Win w : new java.util.ArrayList<>(WINDOWS)) {
                for (Screen s : w.all()) {
                    if (s instanceof NoteEditor ed && ed.note != null && ed.note.getId() == noteId) {
                        ed.forceClose();
                        if (w.tabs.size() == 1 && w.stack.size() <= 1 && w.home() == null) {
                            w.stage.close();
                        } else {
                            leave(ed);
                        }
                        if (reason != null) Ui.toast(reason);
                    }
                }
            }
        });
    }

    /** Returns the open editor for this note id if any, else null. */
    static NoteEditor findOpenEditor(int noteId) {
        for (Win w : WINDOWS) {
            for (Screen s : w.all()) {
                if (s instanceof NoteEditor ed && ed.note != null && ed.note.getId() == noteId) {
                    return ed;
                }
            }
        }
        return null;
    }

    private static void back(Win w) {
        if (w == null || w.top() == null) return;
        if (w.stack.size() <= 1) {
            // A note in a window (or a tab) of its own: leaving it closes that.
            if (w.home() != null || w.top().onBack()) return;
            if (w.tabs.size() > 1) w.closeTab(w.tab());
            else w.stage.fireEvent(new WindowEvent(w.stage, WindowEvent.WINDOW_CLOSE_REQUEST));
            return;
        }
        Screen top = w.stack.peek();
        if (top.onBack()) return;
        w.stack.pop();
        top.onPause();
        Ui.closeSnack(false);
        Screen below = w.stack.peek();
        Node topView = top.view();
        Node belowView = below.view();
        w.screens.getChildren().setAll(belowView, topView);
        exit(topView, () -> {
            top.onDestroy();
            // Another tab may have been chosen meanwhile.
            if (w.top() == below) {
                w.screens.getChildren().setAll(belowView);
                below.onResume();
            }
            w.bar.refresh();
        });
        w.bar.refresh();
    }

    /** Exit transition: a smooth fade and slide down. */
    private static void exit(Node view, Runnable onFinished) {
        FadeTransition fade = new FadeTransition(Duration.millis(160), view);
        fade.setToValue(0);
        TranslateTransition slide = new TranslateTransition(Duration.millis(180), view);
        slide.setToY(20);
        ParallelTransition anim = new ParallelTransition(fade, slide);
        anim.setOnFinished(e -> onFinished.run());
        anim.play();
    }

    /**
     * Closes the hidden space's screens (the vault's, when it locks) down to the notes, in the
     * window that holds them, and makes that window the current one.
     */
    static void backToNotes() {
        Win holder = null;
        for (Win w : WINDOWS) if (w.holdsHiddenSpace()) holder = w;
        if (holder == null) holder = active;
        if (holder == null || holder.top() == null) return;
        use(holder);
        for (Deque<Screen> t : holder.tabs) {
            if (t != holder.stack && t.stream().anyMatch(s -> !(s instanceof MainView) && !(s instanceof NoteEditor))) holder.stack = t;
        }
        while (holder.stack.size() > 1) {
            Screen top = holder.stack.pop();
            top.onPause();
            top.onDestroy();
        }
        Ui.closeSnack(false);
        while (Ui.hasModal()) Ui.dismissTop();
        Screen notes = holder.stack.peek();
        holder.screens.getChildren().setAll(notes.view());
        notes.onResume();
        holder.bar.refresh();
    }

    /** Replaces the top screen of the current window (the lock screen by the vault it opened). */
    static void replace(Screen screen) {
        Win w = active;
        Screen top = w.stack.pop();
        top.onPause();
        top.onDestroy();
        w.stack.push(screen);
        Node view = screen.view();
        w.screens.getChildren().setAll(view);
        enter(view);
        screen.onResume();
        w.bar.refresh();
    }

    /** The phone's activity transition: a short fade and rise. */
    private static void enter(Node view) {
        view.setOpacity(0);
        view.setTranslateY(24);
        FadeTransition fade = new FadeTransition(Duration.millis(180), view);
        fade.setToValue(1);
        TranslateTransition rise = new TranslateTransition(Duration.millis(220), view);
        rise.setToY(0);
        new ParallelTransition(fade, rise).play();
    }
}
