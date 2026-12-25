package org.flexstudios.notes.plus;

import javafx.animation.FadeTransition;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;

/**
 * Notes+ with no window. After the last one closes it stays, with an icon by the clock and a small popup,
 * until what was still to sync is up: notes (hidden ones, deletions and their files too) and the gallery's
 * backup. Then it ends, unless "Keep Notes+ ready" is on, when it waits so the next window opens at once.
 */
final class Background {

    private Background() {}

    /** "Keep Notes+ ready": off unless turned on. */
    static final String PREF_READY = "keep_ready";
    /** With nothing getting through for this long, it ends; the rest goes at the next start. */
    private static final long GIVE_UP_MS = 30 * 60_000;

    private static boolean on, asking, leaving;
    /** Notes still to go up, as last counted; -1 before the first count. */
    private static int notes = -1;
    private static long progressAt, askedAt;
    /** Syncs that went through and left as many notes as before: waiting longer wouldn't help those. */
    private static int stuckPasses;
    private static long lastPass;
    private static Timeline watch;
    private static Popup popup;
    private static volatile java.awt.TrayIcon tray;

    static boolean ready() {
        return "true".equals(Prefs.get(PREF_READY));
    }

    /** Ending for good (an update): the next closing doesn't stay behind. */
    static void leave() {
        leaving = true;
    }

    /** The last window closed. */
    static void lastWindowClosed() {
        if (on) return;
        if (leaving) {
            end();
            return;
        }
        on = true;
        notes = -1;
        stuckPasses = 0;
        progressAt = askedAt = System.currentTimeMillis();
        lastPass = lastPass();
        watch = new Timeline(new KeyFrame(Duration.seconds(1), e -> count()));
        watch.setCycleCount(Timeline.INDEFINITE);
        watch.play();
        count(); // After the writes the closing screens queued: the same thread runs both.
    }

    /** A window opens again. */
    static void windowOpened() {
        if (!on) return;
        on = false;
        watch.stop();
        if (popup != null) popup.close();
        popup = null;
        removeTray();
    }

    private static long lastPass() {
        String uid = Account.uid();
        return uid == null ? 0 : NoteSync.lastSynced(uid);
    }

    private static void count() {
        if (asking) return;
        asking = true;
        NoteStore.load(NoteSync::waiting, n -> {
            asking = false;
            if (on) look(n);
        });
    }

    private static void look(int now) {
        long time = System.currentTimeMillis();
        boolean first = notes < 0, gallery = VaultSync.running() || BackupFlows.busy();
        if (now != notes || gallery) progressAt = time;
        long pass = lastPass();
        if (pass != lastPass) {
            stuckPasses = now >= notes && !first ? stuckPasses + 1 : 0;
            lastPass = pass;
        }
        notes = now;
        boolean more = now > 0 && stuckPasses < 2 && time - progressAt < GIVE_UP_MS;
        if (!more && !gallery) {
            finished(first);
            return;
        }
        if (popup == null) {
            popup = new Popup();
            addTray();
        }
        // NoteSync tries again by itself a few times; past that, once a minute.
        if (more && !NoteSync.isRunning() && (first || time - askedAt > 60_000)) {
            askedAt = time;
            NoteSync.now();
        }
        popup.show(now, gallery);
    }

    /** {@code nothing}: there was nothing to wait for, so nothing is said. */
    private static void finished(boolean nothing) {
        watch.stop();
        if (nothing) {
            rest();
            return;
        }
        String left = VaultSync.trouble() != null ? "The gallery's backup didn't finish. It goes on the next time you open it."
                : notes > 0 ? "Some notes couldn't sync yet. They will the next time Notes+ is open." : null;
        AppLog.info("[BACKGROUND] Sync after closing ended" + (left == null ? "" : ", not all of it"));
        popup.done(left);
        PauseTransition read = new PauseTransition(Duration.seconds(left == null ? 2.5 : 8));
        read.setOnFinished(e -> {
            if (on) rest();
        });
        read.play();
    }

    private static void rest() {
        if (popup != null) popup.close();
        popup = null;
        if (ready() && trayPossible()) {
            addTray();
            System.gc(); // What the closed windows held goes back to the computer.
            return;
        }
        end();
    }

    private static void end() {
        on = false;
        if (watch != null) watch.stop();
        Instance.stop();
        VaultSync.stop();
        NoteSync.stopLive();
        NoteStore.drain();
        removeTray();
        Platform.exit();
    }

    // ================================================================== tray

    private static boolean trayPossible() {
        try {
            return java.awt.SystemTray.isSupported();
        } catch (Throwable e) {
            return false;
        }
    }

    /** AWT's, off the JavaFX thread. */
    private static void addTray() {
        Thread t = new Thread(() -> {
            synchronized (Background.class) {
                if (tray != null || !trayPossible()) return;
                try (var in = NotesApp.class.getResourceAsStream("icon.png")) {
                    if (in == null) return;
                    java.awt.TrayIcon icon = new java.awt.TrayIcon(javax.imageio.ImageIO.read(in), "Notes+");
                    icon.setImageAutoSize(true);
                    java.awt.MenuItem open = new java.awt.MenuItem("Open Notes+"), quit = new java.awt.MenuItem("Quit now");
                    open.addActionListener(e -> Platform.runLater(Background::openNotes));
                    quit.addActionListener(e -> Platform.runLater(() -> {
                        if (on) end();
                    }));
                    java.awt.PopupMenu menu = new java.awt.PopupMenu();
                    menu.add(open);
                    menu.add(quit);
                    icon.setPopupMenu(menu);
                    icon.addMouseListener(new java.awt.event.MouseAdapter() {
                        @Override
                        public void mouseClicked(java.awt.event.MouseEvent e) {
                            if (e.getButton() == java.awt.event.MouseEvent.BUTTON1) Platform.runLater(Background::clicked);
                        }
                    });
                    java.awt.SystemTray.getSystemTray().add(icon);
                    tray = icon;
                } catch (Exception e) {
                    System.getLogger("Background").log(System.Logger.Level.INFO, "No tray icon", e);
                }
            }
            Platform.runLater(() -> {
                if (!on) removeTray(); // Opened again meanwhile.
            });
        }, "np-tray");
        t.setDaemon(true);
        t.start();
    }

    private static void removeTray() {
        synchronized (Background.class) {
            if (tray == null) return;
            java.awt.SystemTray.getSystemTray().remove(tray);
            tray = null;
        }
    }

    /** While syncing, the icon shows how far it is; otherwise it opens Notes+. */
    private static void clicked() {
        if (!on) return;
        if (popup != null) popup.reveal();
        else openNotes();
    }

    private static void openNotes() {
        if (on) NotesApp.newWindow();
    }

    // ================================================================= popup

    /** Bottom right of the screen; goes by itself while the tray icon stays, and comes back from it. */
    private static final class Popup {
        private final Stage owner = new Stage(StageStyle.UTILITY), stage = new Stage(StageStyle.TRANSPARENT);
        private final Label title = Ui.label("Syncing with Google Drive", 15), detail = Ui.label("", 13, "secondary");
        private final ProgressBar bar = new ProgressBar(ProgressBar.INDETERMINATE_PROGRESS);
        private final VBox card = new VBox(8);
        private final PauseTransition away = new PauseTransition(Duration.seconds(8));

        Popup() {
            // Its owner is never seen: without one the popup would get a button on the taskbar.
            owner.setOpacity(0);
            owner.setWidth(1);
            owner.setHeight(1);
            owner.setX(-32000);
            owner.setY(-32000);
            owner.show();
            stage.initOwner(owner);
            stage.setAlwaysOnTop(true);
            stage.setTitle("Notes+ is syncing");
            title.setStyle(title.getStyle() + "-fx-font-weight: bold;");
            detail.setWrapText(true);
            bar.setMaxWidth(Double.MAX_VALUE);
            bar.getStyleClass().add("linear-busy");
            Region gap = new Region();
            HBox.setHgrow(gap, javafx.scene.layout.Priority.ALWAYS);
            HBox head = new HBox(10, title, gap, Ui.iconButton(Icons.CLOSE, 28, 14, "text_secondary", "Hide", this::hide));
            head.setAlignment(Pos.CENTER_LEFT);
            card.getChildren().setAll(head, detail, bar);
            card.getStyleClass().add("sync-popup");
            VBox root = new VBox(card);
            root.setStyle("-fx-background-color: transparent; -fx-padding: 16;"); // Room for its shadow.
            Scene scene = new Scene(root, 372, Region.USE_COMPUTED_SIZE, Color.TRANSPARENT);
            scene.getStylesheets().add(NotesApp.class.getResource("styles.css").toExternalForm());
            Theme.attach(scene);
            stage.setScene(scene);
            away.setOnFinished(e -> {
                if (tray != null) hide(); // With no icon to come back from, it stays.
            });
        }

        void show(int notes, boolean gallery) {
            List<String> what = new ArrayList<>();
            if (notes > 0) what.add(notes == 1 ? "1 note" : notes + " notes");
            String how = VaultSync.running() ? VaultSync.message() : "";
            if (gallery) what.add("gallery photos" + (how.isEmpty() ? "" : " (" + how.substring(0, 1).toLowerCase() + how.substring(1) + ")"));
            detail.setText(String.join(" and ", what) + (ready() ? "." : ". Notes+ closes by itself when it's done."));
            bar.setProgress(gallery && notes == 0 ? VaultSync.progress() : ProgressBar.INDETERMINATE_PROGRESS);
            java.awt.TrayIcon icon = tray;
            if (icon != null) icon.setToolTip("Notes+ is syncing");
            if (!stage.isShowing() && away.getStatus() == javafx.animation.Animation.Status.STOPPED && !hidden) reveal();
        }

        private boolean hidden;

        void reveal() {
            hidden = false;
            if (!stage.isShowing()) stage.show();
            stage.sizeToScene();
            Rectangle2D screen = Screen.getPrimary().getVisualBounds();
            stage.setX(screen.getMaxX() - stage.getWidth());
            stage.setY(screen.getMaxY() - stage.getHeight());
            card.setOpacity(0);
            FadeTransition in = new FadeTransition(Duration.millis(180), card);
            in.setToValue(1);
            in.play();
            away.playFromStart();
        }

        private void hide() {
            hidden = true;
            away.stop();
            stage.hide();
        }

        void done(String left) {
            title.setText(left == null ? "All synced" : "Not everything synced");
            detail.setText(left == null ? "Your notes and gallery are up to date." : left);
            card.getChildren().remove(bar);
            away.stop();
            if (left != null || stage.isShowing()) reveal();
            away.stop();
        }

        void close() {
            away.stop();
            Theme.detach(stage.getScene());
            stage.close();
            owner.close();
        }
    }
}
