package org.flexstudios.notes.plus;

import javafx.animation.TranslateTransition;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import javafx.util.Duration;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * The vault's settings, the phone's GallerySettingsActivity: change lock, auto-lock, screenshots;
 * the vaults themselves, which of them sync, Drive and backup files (main vault only); and the
 * vault's and the lock screen's wallpapers.
 */
final class VaultSettingsView extends Screen {

    private final int vaultId;
    private final SettingsPane root = new SettingsPane(null);
    private final VBox vaultRows = new VBox(), syncRows = new VBox();
    private VaultStore.Vault vault;

    VaultSettingsView(int vaultId) {
        this.vaultId = vaultId;
        VaultStore.load(s -> s.vault(vaultId), v -> {
            vault = v;
            build();
        });
    }

    @Override
    Node view() {
        return root;
    }

    private void build() {
        if (vault == null) return;
        List<SettingsPane.Category> all = new ArrayList<>();
        all.add(new SettingsPane.Category("Security", Icons.LOCK, "tile_blue", this::security));
        if (vault.main) {
            all.add(new SettingsPane.Category("Vaults", Icons.FOLDER, "tile_green", this::vaults));
            all.add(new SettingsPane.Category("Sync", Icons.CLOUD, "tile_teal", this::sync));
            all.add(new SettingsPane.Category("Backup file", Icons.SAVE, "tile_orange", this::backupFile));
        }
        all.add(new SettingsPane.Category("Appearance", Icons.PALETTE, "tile_purple", this::appearance));
        root.show(all);
    }

    private List<Node> security() {
        List<Node> page = new ArrayList<>(List.of(lockCard()));
        if (VaultShare.possible()) {
            page.add(card(row(Icons.SHARE, "tile_green", "Show in the right-click menu",
                    Updates.LINUX ? "“Notes+ vault” for photos and videos in your file manager"
                            : "“Notes+ vault” for a photo or video, and in Send to for several",
                    toggle(VaultShare.offered(), VaultShare::offer), null)));
            page.add(footer("Anyone using this computer can see that name. The vault still asks for its lock."));
        }
        return page;
    }

    private Node lockCard() {
        return card(
                row(Icons.LOCK, "tile_blue", vault.main ? "Change main vault lock" : "Change lock",
                        "PIN, password or pattern for this vault", chevron(), () -> editVault(vault)),
                row(Icons.INFO, "tile_orange", "Auto-lock", "Lock the vault after you leave it", autoLock(), null),
                row(Icons.PHOTO, "tile_purple", "Allow screenshots",
                        "Off: these screens can't be captured, recorded or shared", toggle(Vault.screenshotsAllowed(),
                                Vault::setScreenshotsAllowed), null));
    }

    private List<Node> vaults() {
        loadVaults();
        return List.of(card(vaultRows,
                        row(Icons.ADD, "tile_green", "New vault", "A separate space with its own lock", null, () -> editVault(null))),
                footer("Each vault opens with its own lock from the same secret gesture."));
    }

    private List<Node> sync() {
        List<Node> page = new ArrayList<>();
        if (CloudBackup.connected()) {
            String email = CloudBackup.email();
            page.add(header("Google Drive"));
            page.add(card(syncStatus()));
            page.add(header("Sync"));
            page.add(card(
                    row(Icons.CLOUD, "tile_teal", "Sync now", "Brings down what the backup has, then backs up what's new here",
                            chevron(), () -> BackupFlows.driveSync(null, this::build)),
                    row(Icons.CLOUD_UP, "tile_blue", "Back up now", "Only sends what's new here",
                            chevron(), () -> BackupFlows.driveBackup(null, this::build)),
                    row(Icons.SAVE, "tile_green", "Restore from Drive", "Pick a restore point, from here or the phone",
                            chevron(), () -> BackupFlows.driveRestore(null, this::build)),
                    row(Icons.CLOCK, "tile_gray", "Sync log", "What each sync did, how long it took, and why it stopped",
                            chevron(), BackupFlows::syncLog),
                    row(Icons.PERSON, "tile_gray", "Google account", email == null || email.isEmpty() ? "Connected" : email,
                            chevron(), () -> BackupFlows.driveAccount(this::build))));
            page.add(footer("Only new items are uploaded. Drive holds them encrypted, in the same backup as the phone's."));
        } else {
            page.add(header("Google Drive"));
            page.add(card(row(Icons.CLOUD, "tile_blue", "Connect Google Drive", "Back up to Drive and restore from it, with the phone",
                    chevron(), () -> BackupFlows.driveConnect(this::build))));
            page.add(footer("Use the Google account the phone's vault backs up to, and both share one backup."));
        }
        loadVaults();
        page.add(header("Vaults that sync"));
        page.add(card(syncRows));
        page.add(footer("This computer's own choice. A vault that's off stays here: it isn't backed up to Drive and nothing "
                + "is brought down for it."));
        if (CloudBackup.connected()) {
            page.add(header("Options"));
            page.add(card(
                    row(Icons.TIMER, "tile_orange", "Sync when unlocked", "At the first unlock each time Notes+ starts",
                            toggle("true".equals(Prefs.get(CloudBackup.PREF_SYNC_ON_START)),
                                    on -> Prefs.put(CloudBackup.PREF_SYNC_ON_START, String.valueOf(on))), null),
                    row(Icons.LOCK, "tile_purple", "Sync vault locks across devices",
                            "On: a lock changed on any device with this on becomes the lock everywhere. Off: this computer's locks are its own",
                            toggle(CloudBackup.syncLocks(), on -> Prefs.put(CloudBackup.PREF_SYNC_LOCKS, String.valueOf(on))), null)));
        }
        return page;
    }

    /** When it last worked, what is up and what waits, a sync under way, and what is wrong with the way out. */
    private Node syncStatus() {
        long last = CloudBackup.lastBackup();
        String problem = CloudBackup.problem();
        String when = last == 0 ? "Not backed up from this computer yet" : (problem != null ? "Not backed up since " : "Last backup: ") + when(last);
        Label figures = Ui.label("Looking…", 13, "secondary");
        figures.setWrapText(true);
        HBox head = row(Icons.CLOUD, problem == null ? "tile_teal" : "destructive", when, "", null, null);
        ((VBox) head.getChildren().get(1)).getChildren().set(1, figures);
        VBox box = new VBox(head);
        if (problem != null) {
            Label why = Ui.label(problem, 14);
            why.setWrapText(true);
            why.setStyle(why.getStyle() + "-fx-text-fill: " + Theme.ref("destructive") + ";");
            HBox.setHgrow(why, Priority.ALWAYS);
            why.setMaxWidth(Double.MAX_VALUE);
            HBox fix = new HBox(12, why, CloudBackup.needsReconnecting()
                    ? Ui.textButton("Reconnect", () -> BackupFlows.driveConnect(this::build))
                    : Ui.textButton("Try again", () -> BackupFlows.driveSync(null, this::build)));
            fix.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
            fix.setPadding(new Insets(0, 12, 10, 62));
            box.getChildren().add(fix);
        }
        Runnable count = () -> VaultStore.load(CloudBackup::known, k -> figures.setText(k == null ? "Sync once to see what's backed up."
                : "Backed up: " + items(k.items()) + (k.bytes() < 0 ? "" : " · " + ViewerView.bytes(k.bytes())) + "\n"
                // Deleted or taken out since, and still on Drive: said, or the numbers never add up.
                + (k.older() == 0 ? "" : "Also kept for older restore points: " + items(k.older())
                + (k.olderBytes() < 0 ? "" : " · " + ViewerView.bytes(k.olderBytes())) + "\n")
                + (k.waiting() == 0 ? "Everything on this computer is backed up."
                : "Waiting to go up: " + items(k.waiting()) + " · " + ViewerView.bytes(k.waitingBytes()))));
        count.run();
        // Follows a sync started anywhere (at unlock, on leaving the vault) for as long as this is shown.
        boolean[] was = {false};
        javafx.animation.Timeline follow = new javafx.animation.Timeline();
        follow.getKeyFrames().add(new javafx.animation.KeyFrame(Duration.millis(500), e -> {
            if (box.getScene() == null) {
                follow.stop();
                return;
            }
            String doing = CloudBackup.doing();
            if (doing != null) figures.setText(doing);
            else if (was[0]) build(); // It ended: when, and what is left, anew.
            was[0] = doing != null;
        }));
        follow.setCycleCount(javafx.animation.Animation.INDEFINITE);
        follow.play();
        return box;
    }

    private static String items(int n) {
        return n + (n == 1 ? " item" : " items");
    }

    private static String when(long at) {
        java.util.Calendar now = java.util.Calendar.getInstance(), then = java.util.Calendar.getInstance();
        then.setTimeInMillis(at);
        boolean today = now.get(java.util.Calendar.YEAR) == then.get(java.util.Calendar.YEAR)
                && now.get(java.util.Calendar.DAY_OF_YEAR) == then.get(java.util.Calendar.DAY_OF_YEAR);
        return (today ? "today, " : "") + new java.text.SimpleDateFormat(today ? "HH:mm" : "d MMM, HH:mm", java.util.Locale.getDefault()).format(then.getTime());
    }

    private List<Node> backupFile() {
        return List.of(card(
                row(Icons.SAVE, "tile_blue", "Save a backup file", "One encrypted .bak to keep, or to open on another device",
                        chevron(), BackupFlows::save),
                row(Icons.CLOUD, "tile_green", "Restore", "From a .bak file, made here or on the phone", chevron(),
                        () -> BackupFlows.restore(() -> { })),
                row(Icons.CHECK, "tile_teal", "Check a backup file", "Reads it end to end and confirms it will restore",
                        chevron(), BackupFlows::check),
                row(Icons.LOCK, "tile_orange", "Backup lock", BackupFlows.hasPassword()
                                ? "On: only it opens new backups, on Drive too" : "Off: backups open with your main vault lock",
                        chevron(), () -> BackupFlows.password(this::build))));
    }

    private List<Node> appearance() {
        return List.of(card(
                wallpaperRow("Vault wallpaper", "Behind this vault's gallery", (type, value) -> {
                    vault.bgType = type;
                    vault.bgValue = value;
                    VaultStore.write(s -> s.updateVault(vault));
                    Ui.toast("Vault background updated");
                }, "bg_vault_" + vault.id),
                wallpaperRow("Lock screen wallpaper", "Shared by every vault", (type, value) -> {
                    Prefs.put(Vault.KEY_LOCK_BG_TYPE, type);
                    Prefs.put(Vault.KEY_LOCK_BG_VALUE, value);
                    Ui.toast("Lock screen background updated");
                }, "bg_lock"),
                lockOptions()));
    }

    // ============================================================ security

    private Node autoLock() {
        long delay = Vault.autoLockDelay();
        String[] labels = {"At once", "30 s", "1 min"};
        long[] values = {0, 30_000, 60_000};
        HBox group = new HBox();
        group.getStyleClass().add("segmented");
        group.setMaxHeight(Region.USE_PREF_SIZE);
        Button[] buttons = new Button[3];
        for (int i = 0; i < 3; i++) {
            int index = i;
            Button b = new Button(labels[i]);
            b.getStyleClass().setAll("segment");
            if (i == 0) b.getStyleClass().add("first");
            if (i == 2) b.getStyleClass().add("last");
            if (values[i] == delay || (i == 0 && delay != 30_000 && delay != 60_000)) b.getStyleClass().add("on");
            b.setOnAction(e -> {
                Vault.setAutoLockDelay(values[index]);
                for (Button o : buttons) o.getStyleClass().remove("on");
                b.getStyleClass().add("on");
            });
            buttons[i] = b;
            group.getChildren().add(b);
        }
        return group;
    }

    /** A Material switch. */
    static Node toggle(boolean on, Consumer<Boolean> changed) {
        StackPane track = new StackPane();
        track.getStyleClass().add("switch-track");
        track.setMinSize(52, 32);
        track.setMaxSize(52, 32);
        Region thumb = new Region();
        thumb.getStyleClass().add("switch-thumb");
        track.getChildren().add(thumb);
        boolean[] state = {on};
        Runnable show = () -> {
            if (state[0]) track.getStyleClass().add("on");
            else track.getStyleClass().remove("on");
            double size = state[0] ? 24 : 16;
            thumb.setMinSize(size, size);
            thumb.setMaxSize(size, size);
            TranslateTransition t = new TranslateTransition(Duration.millis(140), thumb);
            t.setToX(state[0] ? 10 : -10);
            t.play();
        };
        track.setOnMouseClicked(e -> {
            state[0] = !state[0];
            show.run();
            changed.accept(state[0]);
        });
        show.run();
        return track;
    }

    // ============================================================== vaults

    private void loadVaults() {
        VaultStore.load(s -> {
            List<VaultStore.Vault> all = s.vaults();
            int[] counts = new int[all.size()];
            String[] same = new String[all.size()];
            for (int i = 0; i < all.size(); i++) counts[i] = s.countFor(all.get(i).id);
            for (int i = 0; i < all.size(); i++) same[i] = sameLockAs(all.get(i), all);
            return new Object[]{all, counts, same};
        }, r -> {
            @SuppressWarnings("unchecked") List<VaultStore.Vault> all = (List<VaultStore.Vault>) r[0];
            int[] counts = (int[]) r[1];
            String[] same = (String[]) r[2];
            vaultRows.getChildren().clear();
            syncRows.getChildren().clear();
            for (int i = 0; i < all.size(); i++) {
                VaultStore.Vault v = all.get(i);
                String sub = LockInput.label(v.lockType) + "  ·  " + counts[i] + (counts[i] == 1 ? " item" : " items")
                        + (v.main ? "  ·  Main" : "") + (LocalVaults.contains(v.uuid) ? "  ·  Only on this computer" : "") + same[i];
                Node end = v.main ? chevron() : Ui.iconButton(Icons.DELETE, 40, 20, "text_secondary", "Delete vault", () -> deleteVault(v));
                if (!vaultRows.getChildren().isEmpty()) vaultRows.getChildren().add(divider());
                vaultRows.getChildren().add(row(Icons.LOCK, v.main ? "tile_blue" : "tile_gray", v.name, sub, end, () -> editVault(v)));
                boolean synced = !LocalVaults.contains(v.uuid);
                Node sw = v.main ? null : toggle(synced, on -> { });
                if (sw != null) sw.setMouseTransparent(true); // The row asks first; the switch follows what was chosen.
                if (!syncRows.getChildren().isEmpty()) syncRows.getChildren().add(divider());
                syncRows.getChildren().add(row(Icons.LOCK, v.main ? "tile_blue" : "tile_gray", v.name,
                        v.main ? "The main vault always syncs" : synced ? "Syncs" : "Only on this computer",
                        sw, v.main ? null : () -> localOnly(v)));
            }
        });
    }

    /** Two vaults made on two devices can end up with one lock: it opens both, so it's said here. Off the FX thread. */
    private static String sameLockAs(VaultStore.Vault v, List<VaultStore.Vault> all) {
        List<String> names = new ArrayList<>();
        try {
            String mine = VaultCrypto.lockValue(v.uuid);
            for (VaultStore.Vault o : all) {
                if (o.id != v.id && mine != null && java.util.Objects.equals(o.lockType, v.lockType) && mine.equals(VaultCrypto.lockValue(o.uuid))) {
                    names.add("“" + o.name + "”");
                }
            }
        } catch (java.io.IOException locked) {
            return "";
        }
        return names.isEmpty() ? "" : "\nSame lock as " + String.join(", ", names);
    }

    /** Creates a vault ({@code v} null) or edits one: its name and lock. */
    private void editVault(VaultStore.Vault v) {
        boolean creating = v == null;
        Ui.Field name = new Ui.Field("Vault name", creating ? null : v.name);
        Ui.Tabs tabs = new Ui.Tabs("m3_primary", "PIN", "Password", "Pattern");
        LockInput[] inputs = new LockInput[3];
        for (int i = 0; i < 3; i++) {
            String type = LockInput.TYPES[i];
            String hint = creating ? null : LockInput.PIN.equals(type) ? "New PIN (blank = keep)"
                    : LockInput.PASSWORD.equals(type) ? "New password (blank = keep)" : null;
            inputs[i] = new LockInput(type, hint, null);
        }
        StackPane slot = new StackPane();
        slot.setMinHeight(300);
        tabs.selected.addListener((o, a, b) -> slot.getChildren().setAll(inputs[b.intValue()]));
        int start = 0;
        if (!creating) for (int i = 0; i < 3; i++) if (LockInput.TYPES[i].equals(v.lockType)) start = i;
        tabs.selected.set(start);
        slot.getChildren().setAll(inputs[start]);
        VBox box = new VBox(12, name, tabs, slot);
        Ui.DialogBuilder dialog = Ui.dialog().title(creating ? "New Secret Vault" : "Edit Vault Settings").content(box).width(460);
        dialog.positive(creating ? "Create" : "Save", () -> {
                    LockInput input = inputs[tabs.selected.get()];
                    String value = input.value();
                    boolean typeChanged = !creating && !input.type.equals(v.lockType);
                    boolean keep = !creating && value.isEmpty() && !typeChanged;
                    if (!keep) {
                        String problem = LockInput.problem(input.type, value);
                        if (problem != null) {
                            Ui.toast(problem);
                            return;
                        }
                    }
                    saveVault(v, name.text(), input.type, keep ? null : value);
                })
                .negative("Cancel", null).show();
    }

    private void saveVault(VaultStore.Vault v, String name, String type, String newLock) {
        VaultStore.load(s -> {
            try {
                if (newLock != null) {
                    for (VaultStore.Vault other : s.vaults()) {
                        if ((v == null || other.id != v.id) && type.equals(other.lockType)
                                && VaultCrypto.matches(other.lockHash, type, newLock)) {
                            return "Another vault already uses that lock";
                        }
                    }
                }
                VaultStore.Vault target = v;
                if (target == null) {
                    target = new VaultStore.Vault();
                    target.name = name.isEmpty() ? "New Vault" : name;
                    target.sortOrder = s.vaults().size();
                    target.lockType = type;
                    target.lockHash = VaultCrypto.hashLock(type, newLock);
                    target.lockChangedAt = System.currentTimeMillis();
                    s.insertVault(target);
                } else {
                    if (!name.isEmpty()) target.name = name;
                    if (newLock != null) {
                        target.lockType = type;
                        target.lockHash = VaultCrypto.hashLock(type, newLock);
                        target.lockChangedAt = System.currentTimeMillis();
                    }
                    s.updateVault(target);
                }
                // The data key, wrapped under the new lock: a few hundred bytes, no media moves.
                if (newLock != null) VaultCrypto.wrapFor(target.uuid, type, newLock);
                if (newLock != null && target.main) ChatVaults.rememberInitialLock(type, newLock);
                return null;
            } catch (Exception e) {
                return "Couldn't save the vault";
            }
        }, error -> {
            if (error != null) {
                Ui.toast(error);
                return;
            }
            VaultStore.load(s -> s.vault(vaultId), fresh -> {
                vault = fresh;
                build();
            });
        });
    }

    /** Keep a vault only on this computer (out of the backup and sync), or sync it again. */
    private void localOnly(VaultStore.Vault v) {
        if (LocalVaults.contains(v.uuid)) {
            Ui.dialog().title("Sync " + v.name + " again?")
                    .message("Everything in it goes to your Drive backup and your other devices at the next sync.")
                    .positive("Sync it", () -> setLocalOnly(v, false, false)).negative("Cancel", null).show();
            return;
        }
        Ui.dialog().title("Keep " + v.name + " only on this computer?")
                .message("It stops backing up to Drive and syncing, both ways. If this device is lost, so is what's in it (a .bak backup still includes it).\n\nIf it's already on your other devices, leave it there, or remove it from them at their next sync. Restore points made before keep their encrypted copy until they age out.")
                .positive("Leave it there", () -> setLocalOnly(v, true, false))
                .negative("Remove it there", () -> setLocalOnly(v, true, true))
                .neutral("Cancel", null).width(480).show();
    }

    private void setLocalOnly(VaultStore.Vault v, boolean only, boolean elsewhere) {
        VaultStore.load(s -> {
            LocalVaults.set(s, v, only, elsewhere);
            return true;
        }, ok -> {
            Ui.toast(only ? "Kept only on this computer" : "It syncs from now on");
            loadVaults();
        });
    }

    private void deleteVault(VaultStore.Vault v) {
        VaultStore.load(s -> s.countFor(v.id), count -> {
            if (count > 0) {
                Ui.dialog().title("Delete " + v.name + "?")
                        .message("There are " + count + " items still inside. What would you like to do?")
                        .neutral("Cancel", null)
                        .negative("Delete Everything", () -> eraseVault(v, false))
                        .positive("Move out, then Delete", () -> eraseVault(v, true))
                        .width(460).show();
            } else {
                Ui.dialog().title("Delete Vault?").message("Are you sure you want to delete this empty vault?")
                        .positive("Delete", () -> eraseVault(v, false)).negative("Cancel", null).show();
            }
        });
    }

    /** Items that couldn't be moved out would be stranded, so the vault stays until they are out. */
    private void eraseVault(VaultStore.Vault v, boolean moveOut) {
        VaultStore.load(s -> {
            int stuck = 0;
            for (VaultStore.Secret secret : s.secretsFor(v.id)) {
                if (moveOut) {
                    try {
                        VaultMedia.moveOut(secret);
                    } catch (Exception e) {
                        stuck++;
                    }
                } else {
                    VaultMedia.remove(secret);
                }
            }
            if (stuck == 0) {
                s.deleteVault(v.id);
                if (!LocalVaults.contains(v.uuid)) VaultMarks.removed("vault:" + v.uuid);
                Storage.deleteRecursive(VaultCrypto.dir().resolve("bg_vault_" + v.id));
                try {
                    VaultCrypto.forget(v.uuid);
                } catch (Exception ignored) {
                    // An orphaned wrap opens nothing without its vault's lock and row.
                }
            }
            return stuck;
        }, stuck -> {
            Ui.toast(stuck == 0 ? "Vault deleted" : stuck + " item(s) couldn't be moved out, so the vault was kept");
            loadVaults();
        });
    }

    // ========================================================== wallpapers

    static Node wallpaperRow(String title, String subtitle, BiConsumer<String, String> set, String folder) {
        FlowPane chips = new FlowPane(8, 8);
        String[] labels = {"Default", "Colour", "Image", "Video", "Link"};
        for (String l : labels) {
            Button b = new Button(l);
            b.getStyleClass().setAll("tonal-button");
            b.setMinHeight(40);
            b.setOnAction(e -> {
                switch (l) {
                    case "Default" -> set.accept("DEFAULT", null);
                    case "Colour" -> Ui.prompt("Colour", "A hex colour, like #1C1C1E.", "#RRGGBB", "#", "Use it", c -> {
                        try {
                            Color.web(c);
                            set.accept("COLOR", c);
                        } catch (Exception ex) {
                            Ui.toast("That isn't a colour like #RRGGBB");
                        }
                    }, null, null, null);
                    case "Image", "Video" -> pickWallpaper(l.equals("Video"), folder, set);
                    default -> Ui.prompt("Wallpaper from a link", "An image, GIF or video on the web.", "https://…", null,
                            "Use it", url -> set.accept("URL", url), null, null, null);
                }
            });
            chips.getChildren().add(b);
        }
        VBox texts = new VBox(1, Ui.label(title, 16), Ui.label(subtitle, 13, "secondary"), chips);
        VBox.setMargin(chips, new Insets(10, 0, 0, 0));
        HBox row = new HBox(texts);
        row.setPadding(new Insets(12, 16, 14, 16));
        return row;
    }

    /** Copies the chosen file next to the vault, so the wallpaper survives the original moving. */
    static void pickWallpaper(boolean video, String folder, BiConsumer<String, String> set) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle(video ? "Choose a video" : "Choose a picture");
        chooser.getExtensionFilters().add(video ? new FileChooser.ExtensionFilter("Videos", "*.mp4", "*.m4v", "*.mov")
                : new FileChooser.ExtensionFilter("Pictures", "*.jpg", "*.jpeg", "*.png", "*.gif", "*.bmp"));
        Vault.expectExternal();
        ChatSpace.expectExternal();
        File file = chooser.showOpenDialog(NotesApp.stage());
        if (file == null) return;
        VaultStore.load(s -> {
            try {
                Path dir = VaultCrypto.dir().resolve(folder);
                Storage.deleteRecursive(dir);
                Files.createDirectories(dir);
                Path target = dir.resolve("wallpaper_" + System.currentTimeMillis() + file.getName().substring(Math.max(0, file.getName().lastIndexOf('.'))));
                Files.copy(file.toPath(), target, StandardCopyOption.REPLACE_EXISTING);
                return target.toString();
            } catch (Exception e) {
                return null;
            }
        }, path -> {
            if (path == null) Ui.toast("Couldn't use that file");
            else set.accept(video ? "VIDEO" : "IMAGE", path);
        });
    }

    static Node lockOptions() {
        VBox box = new VBox(
                check("Blur the image", Vault.KEY_LOCK_BG_BLUR),
                check("Dim it for contrast", Vault.KEY_LOCK_BG_DIM));
        box.setPadding(new Insets(0, 16, 12, 16));
        return box;
    }

    static Node check(String text, String key) {
        StackPane box = new StackPane(Ui.icon(Icons.CHECK, 16, "white"));
        box.getStyleClass().add("check");
        box.setMinSize(18, 18);
        box.setMaxSize(18, 18);
        boolean[] on = {"true".equals(Prefs.get(key))};
        Runnable show = () -> {
            if (on[0]) box.getStyleClass().add("on");
            else box.getStyleClass().remove("on");
            box.getChildren().get(0).setVisible(on[0]);
        };
        show.run();
        HBox row = new HBox(box, Ui.label(text, 15));
        row.getStyleClass().add("check-row");
        row.setOnMouseClicked(e -> {
            on[0] = !on[0];
            Prefs.put(key, String.valueOf(on[0]));
            show.run();
        });
        return row;
    }

    // ============================================================= helpers

    static Label header(String text) {
        Label l = new Label(text.toUpperCase());
        l.getStyleClass().add("settings-header");
        l.setMaxWidth(Double.MAX_VALUE);
        return l;
    }

    static Label footer(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("settings-footer");
        l.setWrapText(true);
        return l;
    }

    static VBox card(Node... rows) {
        VBox card = new VBox();
        card.getStyleClass().add("settings-card");
        for (Node r : rows) {
            if (!card.getChildren().isEmpty()) card.getChildren().add(divider());
            card.getChildren().add(r);
        }
        VBox.setMargin(card, new Insets(0, 16, 0, 16));
        return card;
    }

    static Region divider() {
        Region d = new Region();
        d.getStyleClass().add("settings-divider");
        VBox.setMargin(d, new Insets(0, 0, 0, 62));
        return d;
    }

    static Node chevron() {
        return Ui.icon(Icons.CHEVRON_RIGHT, 20, "text_secondary");
    }

    static HBox row(Icons.Icon icon, String color, String title, String subtitle, Node end, Runnable action) {
        StackPane tile = new StackPane(Ui.icon(icon, 20, "white"));
        tile.setStyle("-fx-background-color: " + Theme.ref(color) + "; -fx-background-radius: 8;");
        tile.setMinSize(30, 30);
        tile.setMaxSize(30, 30);
        Label sub = Ui.label(subtitle, 13, "secondary");
        sub.setWrapText(true);
        VBox texts = new VBox(1, Ui.label(title, 16), sub);
        HBox.setHgrow(texts, Priority.ALWAYS);
        HBox row = new HBox(tile, texts);
        if (end != null) row.getChildren().add(end);
        row.getStyleClass().add("settings-row");
        if (action != null) row.setOnMouseClicked(e -> action.run());
        else row.setStyle("-fx-cursor: default;");
        return row;
    }
}
