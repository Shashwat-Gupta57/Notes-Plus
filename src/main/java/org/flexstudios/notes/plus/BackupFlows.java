package org.flexstudios.notes.plus;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import org.json.JSONObject;

import java.io.File;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The backup questions and progress, shared by the vault's settings and the first run: save a
 * .bak, restore one (asking for the lock that opens it), check one, and the backup password.
 * Jobs run on their own thread, one at a time, with a progress dialog, Cancel, and "Do in
 * background", which leaves a label in the corner. The vault doesn't auto-lock behind the dialog.
 */
final class BackupFlows {

    private BackupFlows() {}

    /** What opens the backup that just refused a password, when it says (Drive keyrings do). */
    private static volatile String lastWhy;

    interface Job {
        Backup.Result run(Backup.Progress progress) throws Exception;
    }

    /** Runs {@code job} with a progress dialog; {@code done} gets the result, or null with the error shown. */
    static void run(String title, Job job, Consumer<Backup.Result> done) {
        run(title, job, done, null);
    }

    /** As above; {@code wrongPassword} runs instead when the password didn't open the backup. */
    static void run(String title, Job job, Consumer<Backup.Result> done, Runnable wrongPassword) {
        if (running != null) {
            running.show();
            Ui.toast("One at a time: this one is still running");
            return;
        }
        running = new Running(title, done, wrongPassword);
        running.start(job);
    }

    /** The vault's screens closed: what's left of its job is a label that doesn't say what it is. */
    static void vaultClosed() {
        if (running != null) running.background();
    }

    private static Running running;

    /** One is under way. */
    static boolean busy() {
        return running != null;
    }

    /** One job: its dialog, or, once sent to the background, its label in the corner. */
    private static final class Running {
        private final String title;
        private final Consumer<Backup.Result> done;
        private final Runnable wrongPassword;
        private final int vault = Vault.openId();
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final ProgressBar bar = bar(), smallBar = bar();
        private final Label status = Ui.label("Starting…", 14, "secondary"), name = new Label();
        private final VBox label = new VBox(8, name, smallBar);
        private Ui.Modal dialog;

        Running(String title, Consumer<Backup.Result> done, Runnable wrongPassword) {
            this.title = title;
            this.done = done;
            this.wrongPassword = wrongPassword;
            label.getStyleClass().add("job-label");
            label.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
            label.setOnMouseClicked(e -> {
                if (atHome()) show();
            });
        }

        private static ProgressBar bar() {
            ProgressBar b = new ProgressBar(ProgressBar.INDETERMINATE_PROGRESS);
            b.setMaxWidth(Double.MAX_VALUE);
            b.getStyleClass().add("linear-busy");
            return b;
        }

        /** The vault it was started from is the one open: anywhere else, nothing says what it is. */
        private boolean atHome() {
            return Vault.openId() == vault;
        }

        void show() {
            if (dialog != null) return;
            Ui.uncorner(label);
            Vault.busy(true);
            Ui.DialogBuilder d = Ui.dialog().title(title).content(new VBox(12, status, bar)).width(420)
                    .negative("Cancel", () -> {
                        cancelled.set(true);
                        background(); // Until it has really stopped.
                    });
            // The first run has nothing behind its dialog to go back to.
            if (vault >= 0) d.positive("Do in background", this::background).onDismiss(this::background);
            dialog = d.show();
        }

        void background() {
            if (dialog == null) return;
            dialog.dismiss();
            dialog = null;
            Vault.busy(false);
            if (vault >= 0) place();
        }

        private void place() {
            name.setText(cancelled.get() ? "Stopping…" : atHome() ? title : "Finishing up…");
            Ui.corner(label);
        }

        void start(Job job) {
            Vault.working(true);
            show();
            Thread worker = new Thread(() -> {
                Backup.Result result = null;
                String error = null;
                try {
                    result = job.run(new Backup.Progress() {
                        private long last;

                        @Override
                        public void update(long done, long total, String message) {
                            long now = System.nanoTime();
                            if (now - last < 80_000_000L && done < total) return;
                            last = now;
                            double p = total > 0 ? (double) done / total : ProgressBar.INDETERMINATE_PROGRESS;
                            String text = message + (total > 0 ? "  ·  " + ViewerView.bytes(done) + " of " + ViewerView.bytes(total) : "");
                            Platform.runLater(() -> {
                                if (running != Running.this) return;
                                bar.setProgress(p);
                                smallBar.setProgress(p);
                                status.setText(text);
                                if (dialog == null && vault >= 0) place(); // Follows the window in use.
                            });
                        }

                        @Override
                        public boolean stopped() {
                            return cancelled.get();
                        }
                    });
                } catch (java.util.concurrent.CancellationException e) {
                    error = "";
                } catch (Backup.WrongPassword e) {
                    error = "WRONG";
                    lastWhy = e.getMessage() != null && e.getMessage().startsWith("This backup") ? e.getMessage() : null;
                } catch (Exception e) {
                    System.getLogger("Backup").log(System.Logger.Level.WARNING, title + " failed", e);
                    error = e.getMessage() == null ? "Something went wrong" : e.getMessage();
                }
                Backup.Result r = result;
                String err = error;
                Platform.runLater(() -> finished(r, err));
            }, "notes-backup");
            worker.setDaemon(true);
            worker.start();
        }

        private void finished(Backup.Result r, String err) {
            running = null;
            if (dialog != null) {
                dialog.dismiss();
                dialog = null;
                Vault.busy(false);
            }
            Ui.uncorner(label);
            Vault.working(false);
            if (!atHome()) {
                if (err == null) Ui.toast("Finished");
                else if (!err.isEmpty()) Ui.toast("Couldn't finish");
                return;
            }
            if ("WRONG".equals(err) && wrongPassword != null) {
                wrongPassword.run();
                return;
            }
            if (err != null) {
                String text = "WRONG".equals(err) ? "That password doesn't open this backup" : err;
                if (!text.isEmpty()) Ui.dialog().title(title + " failed").message(text).positive("OK", null).show();
                done.accept(null);
                return;
            }
            done.accept(r);
        }
    }

    // ================================================================== save

    static void save() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Save a backup file");
        chooser.setInitialFileName("Notes-Plus-" + new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()) + ".bak");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Notes+ backup", "*.bak"));
        Vault.expectExternal();
        File file = chooser.showSaveDialog(NotesApp.stage());
        if (file == null) return;
        run("Saving backup", p -> Backup.create(file.toPath(), p), r -> {
            if (r == null) return;
            Ui.dialog().title("Backup saved")
                    .message(r.items() + (r.items() == 1 ? " item" : " items") + " · " + ViewerView.bytes(r.bytes())
                            + "\n\nChecked after saving: it will restore.\n\n" + file
                            + (hasPassword() ? "\n\nIt opens only with your backup password."
                            : "\n\nIt opens with any vault's lock, on this computer or the phone."))
                    .positive("Done", null).width(460).show();
        });
    }

    // =============================================================== restore

    /** Picks a .bak and restores it into the open vault; {@code after} runs when it's over. */
    static void restore(Runnable after) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Restore a backup");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Notes+ backup", "*.bak"));
        Vault.expectExternal();
        File file = chooser.showOpenDialog(NotesApp.stage());
        if (file == null) {
            after.run();
            return;
        }
        Ui.dialog().title("Restore this backup?")
                .message("Items already here stay. The backup's vaults open with the locks they had.")
                .positive("Restore", () -> restore(file.toPath(), null, false, after))
                .neutral("Use its settings too", () -> restore(file.toPath(), null, true, after))
                .negative("Cancel", after).width(460).show();
    }

    private static void restore(Path file, String password, boolean replace, Runnable after) {
        run("Restoring backup", p -> Backup.restore(file, password, replace, p), r -> {
            if (r == null) {
                after.run();
                return;
            }
            Ui.dialog().title("Restored").message(r.items() + (r.items() == 1 ? " item" : " items")
                    + " brought back. Each restored vault opens with the lock it had in the backup.")
                    .positive("Done", after).show();
        }, () -> askKey(password != null, key -> restore(file, key, replace, after), after));
    }

    // ================================================================= check

    static void check() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Check a backup file");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Notes+ backup", "*.bak"));
        Vault.expectExternal();
        File file = chooser.showOpenDialog(NotesApp.stage());
        if (file != null) check(file.toPath(), null);
    }

    private static void check(Path file, String password) {
        run("Checking backup", p -> Backup.verify(file, password, p), r -> {
            if (r == null) return;
            Ui.dialog().title("This backup is good")
                    .message("Every part of it was read and verified.\n\n" + r.items() + (r.items() == 1 ? " item" : " items")
                            + " · " + ViewerView.bytes(r.bytes()))
                    .positive("Done", null).show();
        }, () -> askKey(password != null, key -> check(file, key), () -> { }));
    }

    /**
     * Asks for whatever opens a backup: the backup password, or any vault's PIN, password or
     * pattern (drawn, not typed).
     */
    static void askKey(boolean retry, Consumer<String> onKey, Runnable onCancel) {
        String why = lastWhy;
        lastWhy = null;
        askKey(retry, why, onKey, onCancel);
    }

    /** As above, saying what opens this backup ({@code why}, or the general rule when null). */
    static void askKey(boolean retry, String why, Consumer<String> onKey, Runnable onCancel) {
        Ui.Field field = new Ui.Field("PIN or password", null, true);
        PatternView pattern = new PatternView(240);
        StackPane slot = new StackPane(field);
        Button toggle = Ui.textButton("Draw a pattern instead", () -> { });
        toggle.setOnAction(e -> {
            boolean drawing = slot.getChildren().get(0) != pattern;
            slot.getChildren().setAll(drawing ? pattern : field);
            toggle.setText(drawing ? "Type a password or PIN instead" : "Draw a pattern instead");
        });
        VBox box = new VBox(8, slot, toggle);
        box.setPadding(new Insets(4, 0, 0, 0));
        Ui.Modal[] m = new Ui.Modal[1];
        pattern.setOnPattern(p -> {
            m[0].dismiss();
            onKey.accept(p);
        });
        field.input.setOnAction(e -> {
            m[0].dismiss();
            onKey.accept(field.input.getText());
        });
        m[0] = Ui.dialog().title("Unlock backup")
                .message((retry ? "That didn't open it. " : "") + (why != null ? why
                        : "Enter the backup lock, or the lock of any vault in that backup."))
                .content(box).width(420)
                .positive("Open", () -> onKey.accept(field.input.getText()))
                .negative("Cancel", onCancel).show();
        Platform.runLater(field.input::requestFocus);
    }

    // ========================================================== Google Drive

    /** Signs the vault's own Google account in for Drive, in the browser. */
    static void driveConnect(Runnable changed) {
        Ui.Modal[] waiting = {AccountView.browserWait(
                "Choose the Google account for your vault's backups, and allow Notes+ to keep its own files in your Drive.", null)};
        Vault.busy(true);
        Vault.expectExternal();
        Thread worker = new Thread(() -> {
            String error = null;
            try {
                CloudBackup.connect();
            } catch (Exception e) {
                error = "cancelled".equals(e.getMessage()) ? "" : e.getMessage() == null ? "Couldn't connect" : e.getMessage();
            }
            String err = error;
            Platform.runLater(() -> {
                Vault.busy(false);
                GoogleAuth.setUrlListener(null);
                waiting[0].dismiss();
                if (err == null) {
                    Ui.toast("Google Drive connected");
                    changed.run();
                    driveBackup(null, changed);
                } else if (!err.isEmpty()) {
                    Ui.dialog().title("Couldn't connect").message(err).positive("OK", null).show();
                }
            });
        }, "notes-drive-connect");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * Backs up to Drive. {@code password}: null at first; when the Drive backup was started by
     * the phone, it is asked for once (a phone vault's lock, or its backup password).
     */
    static void driveBackup(String password, Runnable changed) {
        run("Backing up to Google Drive", p -> CloudBackup.backup(password, p), r -> {
            changed.run();
            if (r == null) return;
            Ui.toast("Backed up · " + r.items() + (r.items() == 1 ? " item" : " items") + " on Drive");
        }, () -> askKey(password != null, key -> driveBackup(key, changed), () -> { }));
    }

    /** Pull, then push: what the backup has comes here, then what's new here goes up. */
    static void driveSync(String password, Runnable changed) {
        run("Syncing with Google Drive", p -> CloudBackup.pullThenPush(password, p), r -> {
            changed.run();
            if (r == null) return;
            Ui.toast("In sync · " + r.items() + (r.items() == 1 ? " item" : " items") + " on Drive");
        }, () -> askKey(password != null, key -> driveSync(key, changed), () -> { }));
    }

    /** Lists the restore points on Drive, then restores the one picked. */
    static void driveRestore(String password, Runnable after) {
        if (password == null) {
            // What this computer already knows, at once; Drive is asked only when that's nothing.
            VaultStore.load(CloudBackup::known, k -> {
                if (k != null && !k.points().isEmpty()) pickRestorePoint(k.points(), after);
                else askForRestorePoints(null, after);
            });
            return;
        }
        askForRestorePoints(password, after);
    }

    private static void askForRestorePoints(String password, Runnable after) {
        java.util.concurrent.atomic.AtomicReference<java.util.List<CloudBackup.Summary>> found = new java.util.concurrent.atomic.AtomicReference<>();
        run("Restore from Google Drive", p -> {
            found.set(CloudBackup.restorePoints(password, p));
            return new Backup.Result(found.get().size(), 0);
        }, r -> {
            if (r == null) return;
            java.util.List<CloudBackup.Summary> points = found.get();
            if (points.isEmpty()) {
                Ui.dialog().title("No restore points yet").message("Back up from this computer or the phone first.")
                        .positive("OK", null).show();
                return;
            }
            pickRestorePoint(points, after);
        }, () -> askKey(password != null, key -> driveRestore(key, after), () -> { }));
    }

    /** The latest three, then "Older", by month, as on the phone. */
    private static void pickRestorePoint(java.util.List<CloudBackup.Summary> points, Runnable after) {
        int latest = points.size() <= 4 ? points.size() : 3;
        java.util.Map<String, java.util.List<CloudBackup.Summary>> months = new java.util.LinkedHashMap<>();
        SimpleDateFormat month = new SimpleDateFormat("LLLL yyyy", Locale.getDefault());
        for (CloudBackup.Summary x : points.subList(latest, points.size())) {
            months.computeIfAbsent(month.format(new Date(x.createdAt)), k -> new java.util.ArrayList<>()).add(x);
        }
        java.util.List<String> labels = new java.util.ArrayList<>();
        java.util.List<Runnable> actions = new java.util.ArrayList<>();
        addPoints(points.subList(0, latest), labels, actions, after);
        if (!months.isEmpty()) {
            labels.add("Older…  (" + (points.size() - latest) + ")");
            actions.add(() -> {
                java.util.List<String> names = new java.util.ArrayList<>();
                java.util.List<Runnable> opens = new java.util.ArrayList<>();
                months.forEach((name, in) -> {
                    names.add(name + "  (" + in.size() + ")");
                    opens.add(() -> {
                        java.util.List<String> l = new java.util.ArrayList<>();
                        java.util.List<Runnable> a = new java.util.ArrayList<>();
                        addPoints(in, l, a, after);
                        Ui.dialog().title(name).items(l, a).negative("Cancel", null).width(520).show();
                    });
                });
                Ui.dialog().title("Older restore points").items(names, opens).negative("Cancel", null).width(520).show();
            });
        }
        Ui.dialog().title("Pick a restore point").items(labels, actions).negative("Cancel", null).width(520).show();
    }

    private static void addPoints(java.util.List<CloudBackup.Summary> points, java.util.List<String> labels,
                                  java.util.List<Runnable> actions, Runnable after) {
        SimpleDateFormat when = new SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault());
        for (CloudBackup.Summary x : points) {
            labels.add(when.format(new Date(x.createdAt)) + "  ·  " + (x.device == null ? "Unknown device" : x.device)
                    + "  ·  " + x.itemCount + (x.itemCount == 1 ? " item" : " items") + (x.pinned ? "  ·  kept" : ""));
            actions.add(() -> confirmDriveRestore(x, after));
        }
    }

    /** What each sync did, newest first, to read here or copy for whoever helps. */
    static void syncLog() {
        VaultStore.load(s -> SyncLog.read(), log -> {
            java.util.List<String> lines = new java.util.ArrayList<>(log.lines().toList());
            java.util.Collections.reverse(lines);
            String text = "Notes+ " + Updates.VERSION + ", " + System.getProperty("os.name") + "\n\n"
                    + String.join("\n", lines.subList(0, Math.min(600, lines.size())));
            javafx.scene.control.TextArea area = new javafx.scene.control.TextArea(lines.isEmpty() ? "Nothing has synced since this log began." : text);
            area.setEditable(false);
            area.setStyle("-fx-control-inner-background: " + Theme.ref("app_background") + "; -fx-text-fill: " + Theme.ref("text_primary") + ";");
            area.setWrapText(true);
            area.setPrefSize(600, 380);
            Ui.DialogBuilder d = Ui.dialog().title("Sync log").content(area).width(660).negative("Close", null);
            if (!lines.isEmpty()) d.positive("Copy", () -> {
                javafx.scene.input.ClipboardContent c = new javafx.scene.input.ClipboardContent();
                c.putString(text);
                javafx.scene.input.Clipboard.getSystemClipboard().setContent(c);
                Ui.toast("Sync log copied");
            });
            d.show();
        });
    }

    private static void confirmDriveRestore(CloudBackup.Summary point, Runnable after) {
        Ui.dialog().title("Restore this point?")
                .message("Items already here stay; only missing ones are downloaded. The backup's vaults open with the locks they had.")
                .positive("Restore", () -> driveRestore(point, false, after))
                .neutral("Use its settings too", () -> driveRestore(point, true, after))
                .negative("Cancel", null).width(460).show();
    }

    private static void driveRestore(CloudBackup.Summary point, boolean replace, Runnable after) {
        run("Restoring from Google Drive", p -> CloudBackup.restore(point.id, replace, p), r -> {
            after.run();
            if (r == null) return;
            Ui.dialog().title("Restored").message(r.items() + (r.items() == 1 ? " item" : " items")
                    + " brought back. Each restored vault opens with the lock it had in the backup.")
                    .positive("Done", null).show();
        });
    }

    /** The connected account: disconnect it here (the backup on Drive stays). */
    static void driveAccount(Runnable changed) {
        String email = CloudBackup.email();
        Ui.dialog().title("Google Drive")
                .message("Backing up to " + (email == null || email.isEmpty() ? "your Google Drive" : email)
                        + ".\n\nDisconnecting stops backups from this computer. What's on Drive stays, and connecting again picks it up.")
                .positive("Done", null)
                .neutral("Disconnect", () -> {
                    try {
                        CloudBackup.disconnect();
                        Ui.toast("Google Drive disconnected");
                    } catch (Exception e) {
                        Ui.toast("Couldn't disconnect");
                    }
                    changed.run();
                }).width(460).show();
    }

    // ======================================================= backup password

    static boolean hasPassword() {
        try {
            return VaultCrypto.backupPasswordWrap() != null;
        } catch (Exception e) {
            return false;
        }
    }

    /** PIN, PASSWORD or PATTERN; null when backups open with the vault locks. */
    static String lockType() {
        try {
            JSONObject w = VaultCrypto.backupPasswordWrap();
            return w == null ? null : w.optString("lockType", LockInput.PASSWORD);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The backup lock: by default backups (Drive and .bak) open with the vault locks, the main
     * one included; set one, of any kind, and it is their only key.
     */
    static void password(Runnable changed) {
        String type = lockType();
        if (type != null) {
            Ui.dialog().title("Backup lock")
                    .message("Your Drive and file backups open only with your backup " + LockInput.label(type).toLowerCase(Locale.ROOT)
                            + ". Keep it safe: without it, a backup can't be opened on a new device.")
                    .positive("Change", () -> setLock(changed))
                    .neutral("Use the vault lock", () -> store(null, null, changed))
                    .negative("Cancel", null).width(440).show();
        } else {
            Ui.dialog().title("Backup lock")
                    .message("Your Drive and file backups open with your main vault lock. Set a backup lock (a PIN, "
                            + "password or pattern) and only it will open them.")
                    .positive("Set a backup lock", () -> setLock(changed))
                    .negative("Cancel", null).width(440).show();
        }
    }

    /** PIN / Password / Pattern, entered twice. */
    private static void setLock(Runnable changed) {
        Ui.Tabs tabs = new Ui.Tabs("m3_primary", "PIN", "Password", "Pattern");
        LockInput[] inputs = new LockInput[3];
        for (int i = 0; i < 3; i++) inputs[i] = new LockInput(LockInput.TYPES[i], null, null);
        StackPane slot = new StackPane(inputs[0]);
        slot.setMinHeight(300);
        tabs.selected.addListener((o, a, b) -> slot.getChildren().setAll(inputs[b.intValue()]));
        tabs.selected.set(0);
        Ui.dialog().title("New backup lock").content(new VBox(12, tabs, slot)).width(440)
                .positive("Next", () -> {
                    LockInput first = inputs[tabs.selected.get()];
                    String value = first.value();
                    String problem = LockInput.problem(first.type, value);
                    if (problem != null) {
                        Ui.toast(problem);
                        return;
                    }
                    LockInput again = new LockInput(first.type, "Once more", null);
                    StackPane confirm = new StackPane(again);
                    confirm.setMinHeight(300);
                    Ui.dialog().title("Once more, to confirm").content(confirm).width(440)
                            .positive("Save", () -> {
                                if (!value.equals(again.value())) {
                                    Ui.toast("Those didn't match. Try again.");
                                    return;
                                }
                                store(first.type, value, changed);
                            })
                            .negative("Cancel", null).show();
                    again.focus();
                })
                .negative("Cancel", null).show();
        inputs[0].focus();
    }

    private static void store(String type, String password, Runnable changed) {
        VaultStore.load(s -> {
            try {
                VaultCrypto.setBackupPasswordWrap(password == null ? null
                        : Backup.wrap(VaultCrypto.backupKey(), password, "Backup lock").put("lockType", type));
                return true;
            } catch (Exception e) {
                return false;
            }
        }, ok -> {
            Ui.toast(Boolean.TRUE.equals(ok) ? (password == null ? "Backups open with your vault lock" : "Backup lock saved")
                    : "Couldn't change the backup lock");
            changed.run();
        });
    }
}
