package org.flexstudios.notes.plus;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * The vault's Google Drive backup: the phone's CloudSync, on the same Drive layout and formats,
 * so the phone and this computer back up into one store and either restores the other's.
 *
 * <pre>
 * Notes-plus/Saved-Notes/Cloud/Remote/Backup/
 *   keyring.json                 plain: the backup key wrapped under vault locks / the backup password
 *   objects_index.json           encrypted: every stored object {name, driveId, size, sha256, uploadedAt}
 *   objects/&lt;fileName&gt;          encrypted media, write-once, named like the vault file
 *   snapshots/index.json         encrypted: the restore points
 *   snapshots/&lt;id&gt;.json         encrypted: one restore point ({@link Snapshot})
 *   backgrounds/bg_*&#47;&lt;file&gt;    encrypted wallpapers
 * </pre>
 *
 * Encrypted = the portable v3 stream under the backup key ({@link Portable}), which on the phone
 * is the vault data key. A backup uploads only what the index doesn't list. Nothing a retained
 * restore point names is ever deleted.
 *
 * Its Google account is the vault's own, kept encrypted in the vault ({@code vault/drive.bin}):
 * never the notes account, which never learns the vault exists.
 */
final class CloudBackup {

    private CloudBackup() {}

    private static final String[] ROOT_PATH = {"Notes-plus", "Saved-Notes", "Cloud", "Remote", "Backup"};
    private static final String OBJECTS = "objects", SNAPSHOTS = "snapshots", BACKGROUNDS = "backgrounds";
    private static final String INDEX = "objects_index.json", SNAPSHOT_INDEX = "index.json", KEYRING = "keyring.json";
    private static final String BINARY = "application/octet-stream";
    private static final String ACCOUNT_FILE = "drive.bin";
    private static final String PREF_LAST = "vault_drive_last_backup";

    private static final int CHECKPOINT_FILES = 20;
    private static final long CHECKPOINT_MS = 60_000;
    private static final int KEEP_RECENT = 3;
    private static final long KEEP_DAILY_FOR_MS = 30L * 24 * 60 * 60 * 1000;
    private static final long ORPHAN_GRACE_MS = 24L * 60 * 60 * 1000;

    /** Files moved at once. */
    private static final int LANES = 4;
    /** One look at Drive serves the steps of one run that follow within this. */
    private static final long LOOK_LASTS_MS = 20_000;
    private static final long DAY_MS = 24L * 60 * 60 * 1000;
    /** What this computer and the backup held when they last matched ({@link #state(Store)}). */
    private static final String PREF_MATCHED = "vault_drive_matched";
    /**
     * The locks this computer last wrote a keyring for, as a hash. Another device's keyring opens the same
     * backup: writing ours over it at every sync made each device's sync news to the other.
     */
    private static final String PREF_KEYRING = "vault_drive_keyring";
    private static final String PREF_FOLDERS = "vault_drive_folders";
    private static final String PREF_WALLPAPERS = "vault_drive_wallpapers";
    private static final String PREF_LAST_TIDY = "vault_drive_last_tidy";
    /** An upload began and hasn't ended well: files may be on Drive without the index knowing. */
    private static final String PREF_UPLOADING = "vault_drive_uploading";
    /** Why the last run didn't finish, in words; whether connecting again is the way out. */
    private static final String PREF_PROBLEM = "vault_drive_problem", PREF_RECONNECT = "vault_drive_reconnect";

    /** One Drive job at a time. */
    private static final ReentrantLock RUN = new ReentrantLock();

    /** A restore point as the snapshot index lists it. */
    static final class Summary {
        String id, device, installId;
        long createdAt, totalBytes;
        int itemCount;
        boolean pinned;
    }

    // =============================================================== account

    /** True when a Google account is connected for the vault's backups. */
    static boolean connected() {
        return Files.exists(VaultCrypto.dir().resolve(ACCOUNT_FILE));
    }

    /** The connected account's email, or null. The vault must be open. */
    static String email() {
        JSONObject a = account();
        return a == null ? null : a.optString("email", null);
    }

    private static JSONObject account() {
        try {
            if (!connected()) return null;
            return new JSONObject(new String(VaultCrypto.readAll(VaultCrypto.dir().resolve(ACCOUNT_FILE)), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    /** Signs a Google account in for Drive (browser). Blocking. */
    static void connect() throws IOException {
        GoogleAuth.Tokens t = GoogleAuth.authorize("openid email " + GoogleAuth.SCOPE_DRIVE, null);
        if (t.refreshToken() == null) throw new IOException("Google didn't grant lasting access. Try again.");
        try (OutputStream out = VaultCrypto.write(VaultCrypto.dir(), ACCOUNT_FILE)) {
            out.write(new JSONObject().put("refresh", t.refreshToken()).put("email", t.email() == null ? "" : t.email())
                    .toString().getBytes(StandardCharsets.UTF_8));
        }
        forget(); // Maybe another account's Drive.
    }

    /** Forgets the account here (the backup on Drive stays). */
    static void disconnect() throws IOException {
        // Not revoked at Google: that ends every Notes+ connection of the account, the notes' pictures' too.
        Files.deleteIfExists(VaultCrypto.dir().resolve(ACCOUNT_FILE));
        Prefs.put(PREF_LAST, null);
        forget();
    }

    /** What is remembered of one Drive says nothing about another. */
    private static void forget() {
        for (String key : new String[] {PREF_STATE, PREF_MATCHED, PREF_KEYRING, PREF_FOLDERS, PREF_WALLPAPERS,
                PREF_LAST_TIDY, PREF_UPLOADING, PREF_PROBLEM, PREF_RECONNECT}) Prefs.put(key, null);
        store = null;
        JUST_STORED.clear();
        try (Stream<Path> files = Files.exists(keptDir()) ? Files.list(keptDir()) : Stream.empty()) {
            for (Path f : files.toList()) Files.deleteIfExists(f);
        } catch (IOException e) {
            System.getLogger("CloudBackup").log(System.Logger.Level.INFO, "Couldn't clear the kept lists", e);
        }
    }

    /** What the last whole backup carried, as a hash: {@link #changed}. */
    private static final String PREF_STATE = "vault_drive_state";

    /** Something here differs from what the last backup carried. The vault must be open. */
    static boolean changed() throws Exception {
        return !state(Snapshot.capture(VaultStore.get())).equals(Prefs.get(PREF_STATE));
    }

    /** Everything a backup says of this computer's vaults, but for which one it is and when. */
    static String state(Snapshot captured) throws Exception {
        JSONObject all = captured.toJson();
        all.remove("id");
        all.remove("createdAt");
        return hash(all + "\n" + new java.util.TreeSet<>(LocalVaults.uuids()) + syncLocks());
    }

    static long lastBackup() {
        return Prefs.getLong(PREF_LAST);
    }

    private static Drive drive() throws IOException {
        JSONObject a = account();
        if (a == null || a.optString("refresh").isEmpty()) throw new IOException("Connect a Google account first");
        return new Drive(a.optString("refresh"));
    }

    // ================================================================ session

    /** The backup's folders, and its lists with the checksums Drive gave for them. */
    private static final class Store {
        final Drive drive;
        final long lookedAt = System.currentTimeMillis();
        String root, objects, snapshots, backgrounds;
        /** By name (the three lists' names differ): {id, md5Checksum}. */
        final Map<String, JSONObject> lists = new ConcurrentHashMap<>();

        Store(Drive drive) throws IOException {
            this.drive = drive;
            if (lookAtPinned()) return;
            if (!look()) {
                // A folder is missing (a first run), or there are two of the first: one by one, making what isn't there.
                String parent = "root";
                for (String part : ROOT_PATH) parent = drive.folder(part, parent);
                root = parent;
                objects = drive.folder(OBJECTS, root);
                snapshots = drive.folder(SNAPSHOTS, root);
                for (String name : List.of(INDEX, KEYRING, SNAPSHOT_INDEX)) {
                    String id = drive.newest(name, SNAPSHOT_INDEX.equals(name) ? snapshots : root);
                    if (id != null) lists.put(name, new JSONObject().put("id", id));
                }
                SyncLog.line("Found the backup's folders step by step");
            }
            pin();
            lookAtPinned(); // Drive's search can still give a list's old checksum a minute after another device wrote it.
        }

        void pin() {
            JSONObject ids = new JSONObject();
            lists.forEach((name, f) -> ids.put(name, f.getString("id")));
            Prefs.put(PREF_FOLDERS, new JSONObject().put("root", root).put("objects", objects).put("snapshots", snapshots)
                    .put("backgrounds", backgrounds).put("lists", ids).put("at", System.currentTimeMillis()).toString());
        }

        /** Everything in one request, when the folders can be told apart from one listing. */
        private boolean look() throws IOException {
            List<String> names = new ArrayList<>(List.of(ROOT_PATH));
            names.addAll(List.of(OBJECTS, SNAPSHOTS, BACKGROUNDS, INDEX, KEYRING, SNAPSHOT_INDEX));
            List<JSONObject> found = drive.list("trashed = false and (" + named(names) + ")",
                    "id,name,mimeType,parents,createdTime,md5Checksum");
            Map<String, String> folders = folders(found);
            if (folders.isEmpty()) return false;
            root = folders.get("");
            objects = folders.get(OBJECTS);
            snapshots = folders.get(SNAPSHOTS);
            backgrounds = folders.get(BACKGROUNDS);
            for (JSONObject f : found) {
                if (!isFolder(f) && inside(f, SNAPSHOT_INDEX.equals(f.getString("name")) ? snapshots : root)) lists.putIfAbsent(f.getString("name"), f);
            }
            return true;
        }

        /** Each list, asked by its id. False when they aren't all known, or one is gone: then they're searched for. */
        private boolean lookAtPinned() throws IOException {
            JSONObject pin = Prefs.get(PREF_FOLDERS) == null ? new JSONObject() : new JSONObject(Prefs.get(PREF_FOLDERS));
            long age = System.currentTimeMillis() - pin.optLong("at");
            JSONObject ids = pin.optJSONObject("lists");
            if (age < 0 || age > DAY_MS || ids == null || ids.length() < 3) return false; // Another device may use newer folders by now.
            Map<String, JSONObject> now = new ConcurrentHashMap<>();
            try {
                lanes(ids.keySet(), 3, name -> {
                    JSONObject f = drive.get(ids.getString(name));
                    if (f != null) now.put(name, f);
                });
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException(e);
            }
            if (now.size() < 3) return false;
            root = pin.getString("root");
            objects = pin.getString("objects");
            snapshots = pin.getString("snapshots");
            backgrounds = pin.optString("backgrounds", null);
            lists.clear();
            lists.putAll(now);
            return true;
        }

        /** Another device wrote this list since it was last looked at. What is known of it is then what it is now. */
        boolean changedMeanwhile(String list) throws IOException {
            JSONObject before = lists.get(list), now = before == null ? null : drive.get(before.getString("id"));
            if (now == null || now.optString("md5Checksum").equals(before.optString("md5Checksum"))) return false;
            lists.put(list, now);
            return true;
        }

        String checksum(String list) {
            JSONObject f = lists.get(list);
            return f == null ? "" : f.optString("md5Checksum", "");
        }

        String backgrounds() throws IOException {
            if (backgrounds == null) backgrounds = drive.folder(BACKGROUNDS, root);
            return backgrounds;
        }

        private static String named(List<String> names) {
            return String.join(" or ", names.stream().map(n -> "name = '" + Drive.escape(n) + "'").toList());
        }
    }

    private static boolean isFolder(JSONObject f) {
        return "application/vnd.google-apps.folder".equals(f.optString("mimeType"));
    }

    private static boolean inside(JSONObject f, String parent) {
        JSONArray parents = f.optJSONArray("parents");
        return parents != null && parents.toList().contains(parent);
    }

    /**
     * The backup's folders out of one listing (newest first): objects, snapshots and backgrounds by name,
     * the backup folder itself as "". Of two with one name, the newest, on every device; but two of the
     * path's first can't be told apart here (one may not be in My Drive), so that is empty, as when any is missing.
     */
    static Map<String, String> folders(List<JSONObject> found) {
        Map<String, String> out = new HashMap<>();
        String parent = null;
        for (String part : ROOT_PATH) {
            String at = parent;
            List<JSONObject> same = found.stream().filter(f -> isFolder(f) && part.equals(f.getString("name")) && (at == null || inside(f, at))).toList();
            if (same.isEmpty() || (at == null && same.size() > 1)) return Map.of();
            parent = same.get(0).getString("id");
        }
        out.put("", parent);
        for (String name : new String[] {OBJECTS, SNAPSHOTS, BACKGROUNDS}) {
            String root = parent;
            found.stream().filter(f -> isFolder(f) && name.equals(f.getString("name")) && inside(f, root)).findFirst()
                    .ifPresent(f -> out.put(name, f.getString("id")));
        }
        return out.containsKey(OBJECTS) && out.containsKey(SNAPSHOTS) ? out : Map.of();
    }

    private static Store store;

    /** Under {@link #RUN}. */
    private static Store look() throws IOException {
        if (store == null || System.currentTimeMillis() - store.lookedAt >= LOOK_LASTS_MS) {
            Drive drive = store == null ? drive() : store.drive; // The same one for a whole run: it counts its requests.
            store = null;
            store = new Store(drive);
            lap("look");
        }
        return store;
    }

    // ================================================================= status

    private static final StringBuilder laps = new StringBuilder();
    private static long lapAt;
    /** Items the run couldn't move. */
    private static int failedItems;

    private static void lap(String what) {
        long now = System.currentTimeMillis();
        if (now - lapAt >= 50) {
            laps.append(laps.isEmpty() ? "" : ", ").append(what).append(' ').append(String.format(Locale.US, "%.1f", (now - lapAt) / 1000.0));
        }
        lapAt = now;
    }

    private static volatile String doing;

    /** What a sync under way is at, for the settings; null when none is. */
    static String doing() {
        return doing;
    }

    /** What stopped the last one, or null when it went through. */
    static String problem() {
        return Prefs.get(PREF_PROBLEM);
    }

    static boolean needsReconnecting() {
        return "true".equals(Prefs.get(PREF_RECONNECT));
    }

    private static void problem(String text, boolean reconnect) {
        Prefs.put(PREF_PROBLEM, text);
        Prefs.put(PREF_RECONNECT, reconnect ? "true" : null);
    }

    /** One job from its start to its end: alone, logged, and what stopped it kept for the settings. */
    private static <T> T run(String what, Backup.Progress progress, java.util.function.Function<Backup.Progress, Work<T>> job) throws Exception {
        Backup.Progress told = new Backup.Progress() {
            @Override
            public void update(long done, long total, String message) {
                doing = message;
                progress.update(done, total, message);
            }

            @Override
            public boolean stopped() {
                return progress.stopped();
            }
        };
        return exclusive(told, () -> {
            long started = System.currentTimeMillis();
            laps.setLength(0);
            lapAt = started;
            failedItems = 0;
            store = null;
            SyncLog.line("Start: " + what);
            try {
                T result = job.apply(told).run();
                SyncLog.line("Done in " + seconds(started) + (laps.isEmpty() ? "" : " (" + laps + ")")
                        + (store == null ? "" : "; " + store.drive.asked()));
                if (failedItems > 0) problem(failedItems + (failedItems == 1 ? " item" : " items") + " couldn't be synced. The rest is safe.", false);
                else problem(null, false);
                tidySoon();
                return result;
            } catch (CancellationException e) {
                SyncLog.line("Stopped after " + seconds(started) + "; the next one goes on from there");
                throw e;
            } catch (Exception e) {
                SyncLog.failed("Stopped after " + seconds(started), e);
                problem(e instanceof Drive.AuthException ? "Google Drive needs reconnecting."
                        : e instanceof Drive.QuotaException ? "Google Drive is full. Free some space, then sync again."
                        : e instanceof Backup.WrongPassword ? "The backup needs unlocking: Sync now asks for its lock."
                        : e instanceof Unsent ? e.getMessage()
                        : e instanceof IOException ? "Couldn't reach Google Drive." : "The sync didn't finish. The sync log says why.",
                        e instanceof Drive.AuthException);
                throw e;
            } finally {
                doing = null;
                stored();
            }
        });
    }

    /** Some items couldn't be sent; everything else is in. */
    private static final class Unsent extends IOException {
        Unsent(String message) {
            super(message);
        }
    }

    private static String seconds(long since) {
        return String.format(Locale.US, "%.1f s", (System.currentTimeMillis() - since) / 1000.0);
    }

    // ---------------------------------------------------- without asking Drive

    /**
     * The backup as this computer last knew it. {@code items}: in the newest restore point, so what the
     * vaults hold; {@code older}: deleted or taken out since, kept for older points. {@code waiting}: here, and
     * not in it. {@code bytes} and {@code olderBytes} are -1 when the newest point isn't at hand.
     */
    record Known(int items, long bytes, int older, long olderBytes, int waiting, long waitingBytes, List<Summary> points) {}

    /** For showing at once; null when nothing is known yet. The vault must be open; off the FX thread. */
    static Known known(VaultStore vault) {
        try {
            byte[] raw = kept(INDEX), list = kept(SNAPSHOT_INDEX);
            if (raw == null) return null;
            Index index = Index.of(open(raw));
            long waitingBytes = 0;
            List<Path> waiting = toUpload(vault, index);
            for (Path f : waiting) waitingBytes += Files.size(f);
            List<Summary> points = list == null ? List.of() : summaries(open(list));
            int items = points.isEmpty() ? 0 : points.get(0).itemCount;
            byte[] newest = points.isEmpty() ? null : kept(points.get(0).id + ".json");
            long bytes = points.isEmpty() ? 0 : -1;
            if (newest != null) {
                bytes = 0;
                for (Snapshot.MediaRecord m : Snapshot.fromJson(open(newest)).media) {
                    JSONObject e = index.entries.get(m.fileName);
                    if (e != null) bytes += e.optLong("size");
                }
            }
            return new Known(items, bytes, Math.max(0, index.entries.size() - items), bytes < 0 ? -1 : index.bytes() - bytes,
                    waiting.size(), waitingBytes, points);
        } catch (Exception e) {
            return null; // Under another key, or damaged: the next sync reads it from Drive.
        }
    }

    /** Uploaded in this process, before the list here says so. */
    private static final Set<String> JUST_STORED = ConcurrentHashMap.newKeySet();

    /** Names the backup holds, as far as this computer knows; null when it can't tell. Off the FX thread. */
    static Set<String> storedNames() {
        if (!connected()) return null;
        try {
            byte[] raw = kept(INDEX);
            if (raw == null) return null;
            Set<String> names = new HashSet<>(Index.of(open(raw)).entries.keySet());
            names.addAll(JUST_STORED);
            return names;
        } catch (Exception e) {
            return null;
        }
    }

    /** Told on the FX thread when what is stored may have changed: the gallery's marks. */
    static volatile Runnable onStored;

    private static void stored() {
        Runnable r = onStored;
        if (r != null) javafx.application.Platform.runLater(r);
    }

    // -------------------------------------------------------- several at once

    interface Job<T> {
        void run(T item) throws Exception;
    }

    /** Runs {@code job} on every item, a few at a time. The first failure stops the rest and is thrown. */
    static <T> void lanes(Collection<T> all, int lanes, Job<T> job) throws Exception {
        List<T> items = new ArrayList<>(all);
        if (items.isEmpty()) return;
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(lanes, items.size()), r -> {
            Thread t = new Thread(r, "vault-sync-lane");
            t.setDaemon(true);
            return t;
        });
        AtomicInteger next = new AtomicInteger();
        AtomicReference<Exception> failure = new AtomicReference<>();
        try {
            List<Future<?>> running = new ArrayList<>();
            for (int lane = 0; lane < Math.min(lanes, items.size()); lane++) {
                running.add(pool.submit(() -> {
                    int i;
                    while (failure.get() == null && (i = next.getAndIncrement()) < items.size()) {
                        try {
                            job.run(items.get(i));
                        } catch (Exception e) {
                            failure.compareAndSet(null, e);
                        }
                    }
                }));
            }
            for (Future<?> lane : running) lane.get();
        } finally {
            pool.shutdownNow();
        }
        if (failure.get() != null) throw failure.get();
    }

    /** Several transfers as one figure, reported as they move; stopping stops them mid-file. */
    private static final class Meter {
        private final Backup.Progress progress;
        private final String verb;
        private final int count;
        private final long total;
        private final AtomicInteger done = new AtomicInteger();
        private final AtomicLong bytes = new AtomicLong();

        Meter(Backup.Progress progress, String verb, int count, long total) {
            this.progress = progress;
            this.verb = verb;
            this.count = count;
            this.total = total;
        }

        void check() {
            if (progress.stopped()) throw new CancellationException("Stopped; the next one goes on from here");
        }

        /** One transfer, which counts as {@code size} once it's over, whatever was sent. */
        final class One implements Drive.Moved {
            private final long size;
            private long counted;

            One(long size) {
                this.size = size;
            }

            @Override
            public synchronized void at(long now) throws IOException {
                if (progress.stopped()) throw new IOException("Stopped");
                move(Math.min(now, size));
            }

            synchronized void over() {
                done.incrementAndGet();
                move(size);
            }

            private void move(long to) {
                bytes.addAndGet(to - counted);
                counted = to;
                progress.update(bytes.get(), total, verb + " " + Math.min(done.get() + 1, count) + " of " + count);
            }
        }
    }

    // ------------------------------------------------------ did anything change

    /** One request: neither this computer nor the backup changed since they last matched. */
    private static boolean unchanged(Store s) throws Exception {
        String matched = Prefs.get(PREF_MATCHED);
        // Deletions and revivals still have to be carried by a few more backups (VaultMarks).
        return matched != null && !s.checksum(SNAPSHOT_INDEX).isEmpty() && VaultMarks.removedMarks().isEmpty()
                && VaultMarks.revivedMarks().isEmpty() && matched.equals(state(s));
    }

    /** This computer's vaults, files, locks, wallpapers and choices, and the backup's lists, in one hash. */
    private static String state(Store s) throws Exception {
        VaultStore vault = VaultStore.get();
        StringBuilder out = new StringBuilder(state(Snapshot.capture(vault)));
        for (VaultStore.Secret x : vault.allSecrets()) {
            if (x.fileName != null && !Files.exists(VaultCrypto.mediaDir().resolve(x.fileName))) out.append("gone").append(x.fileName);
        }
        for (Path f : wallpapers()) out.append('\n').append(f);
        out.append(keyringState());
        for (String list : new String[] {INDEX, SNAPSHOT_INDEX, KEYRING}) out.append('\n').append(s.checksum(list));
        return hash(out.toString());
    }

    private static String hash(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    /** They match: the settings say so, and the next run can stop after one request. */
    private static Backup.Result matched(Store s, boolean complete) throws Exception {
        Prefs.put(PREF_LAST, System.currentTimeMillis());
        Prefs.put(PREF_MATCHED, complete ? state(s) : null);
        List<Summary> points = readSnapshotIndex(s);
        return points.isEmpty() ? new Backup.Result(0, 0) : new Backup.Result(points.get(0).itemCount, points.get(0).totalBytes);
    }

    /** A backup, sync or restore is under way, the quiet one at start included. */
    static boolean working() {
        return RUN.isLocked();
    }

    private interface Work<T> {
        T run() throws Exception;
    }

    private static <T> T exclusive(Backup.Progress progress, Work<T> work) throws Exception {
        if (!RUN.tryLock()) {
            progress.update(0, 0, "Waiting for the backup in progress");
            RUN.lockInterruptibly();
        }
        try {
            return work.run();
        } finally {
            RUN.unlock();
        }
    }

    /**
     * Makes this computer's backup key the store's. One the phone started keeps its own, and its key is
     * taken here once, opened with {@code password} (a vault lock from the phone, or its backup
     * password). False when the store has no keyring yet: ours has to be written before anything else.
     *
     * @throws Backup.WrongPassword when the store is another installation's and the password is
     *                              missing or doesn't open it
     */
    private static boolean settleKey(Store s, String password) throws Exception {
        byte[] raw = read(s, KEYRING, s.root, true);
        JSONObject keyring = raw == null ? null : new JSONObject(new String(raw, StandardCharsets.UTF_8));
        String theirs = keyring == null ? "" : keyring.optString("keyId", "");
        if (theirs.isEmpty()) return false;
        if (theirs.equals(VaultCrypto.backupKeyId())) return true;
        String tried = password != null ? password : mainLock();
        byte[] key;
        try {
            key = Backup.unwrap(keyring, tried);
        } catch (Backup.WrongPassword e) {
            throw new Backup.WrongPassword(Backup.describe(keyring));
        }
        // The phone's backup password (its only wrap when set) becomes this computer's too.
        JSONObject passwordWrap = null;
        JSONArray wraps = keyring.optJSONArray("wraps");
        for (int i = 0; wraps != null && i < wraps.length(); i++) {
            JSONObject w = wraps.getJSONObject(i);
            if (w.optString("label").startsWith("Backup")) passwordWrap = w;
        }
        VaultCrypto.adoptBackupKey(key, theirs, passwordWrap);
        return true;
    }

    /** Everything {@link Backup#keyring} depends on: the same text, the same ways in. Never stored or sent as is. */
    private static String keyringState() throws Exception {
        StringBuilder out = new StringBuilder(VaultCrypto.backupKeyId());
        JSONObject passwordWrap = VaultCrypto.backupPasswordWrap();
        if (passwordWrap != null) return out.append(passwordWrap).toString();
        Set<String> local = LocalVaults.uuids();
        for (VaultStore.Vault v : VaultStore.get().vaults()) {
            if (!local.contains(v.uuid)) out.append('\n').append(v.name).append('\n').append(v.lockType).append('\n').append(VaultCrypto.lockValue(v.uuid));
        }
        return out.toString();
    }

    /** Unless {@code always}, only when a lock changed here: wrapping the key is slow on purpose. */
    private static void publishKeyring(Store s, boolean always) throws Exception {
        String locks = keyringState();
        if (!always && hash(locks).equals(Prefs.get(PREF_KEYRING))) return;
        write(s, KEYRING, s.root, "application/json", Backup.keyring(VaultStore.get(), LocalVaults.uuids()).toString().getBytes(StandardCharsets.UTF_8));
        Prefs.put(PREF_KEYRING, hash(locks));
    }

    /** The main vault's lock: tried first, so the usual case needs no question at all. */
    private static String mainLock() {
        try {
            for (VaultStore.Vault v : VaultStore.get().vaults()) if (v.main) return VaultCrypto.lockValue(v.uuid);
        } catch (Exception ignored) {
            // Then the person is asked.
        }
        return null;
    }

    // ================================================================= backup

    /**
     * Uploads what Drive doesn't have, then publishes a restore point. Objects go first, then the index and
     * the restore point, and last the list that names it, so a run that stops part-way leaves a consistent
     * store holding fewer objects; the next run carries on.
     */
    static Backup.Result backup(String password, Backup.Progress progress) throws Exception {
        return run("backup", progress, p -> () -> {
            p.update(0, 0, "Checking");
            Store s = look();
            if (unchanged(s)) return nothingNew(s);
            fetchLists(s);
            return push(s, password, p, 0);
        });
    }

    /**
     * Pull, then push, as git does: what the backup holds that this computer doesn't comes
     * down and is added (nothing here removed or changed), then what's new here goes up.
     * Afterwards both hold everything.
     */
    static Backup.Result pullThenPush(String password, Backup.Progress progress) throws Exception {
        return run("sync", progress, p -> () -> {
            p.update(0, 0, "Checking");
            Store s = look();
            if (unchanged(s)) return nothingNew(s);
            fetchLists(s);
            settleKey(s, password);
            Snapshot newest = newest(s, readSnapshotIndex(s));
            int failed = 0;
            if (newest != null) {
                failed = bringBack(s, newest, false, true, p);
                lap("bring down");
            }
            return push(s, password, p, failed);
        });
    }

    private static Backup.Result nothingNew(Store s) throws Exception {
        SyncLog.line("Nothing changed on either side");
        return matched(s, true);
    }

    /** The three lists at once: each that changed is a download, and none needs another. */
    private static void fetchLists(Store s) throws Exception {
        lanes(s.lists.keySet(), LANES, name -> read(s, name, SNAPSHOT_INDEX.equals(name) ? s.snapshots : s.root, true));
        lap("lists");
    }

    /** What isn't in {@code index} and should be: never what is kept only on this computer. */
    private static List<Path> toUpload(VaultStore vault, Index index) {
        Set<String> here = LocalVaults.keys(vault);
        List<Path> out = new ArrayList<>();
        for (VaultStore.Secret x : vault.allSecrets()) {
            if (x.fileName == null || here.contains(x.fileName) || index.entries.containsKey(x.fileName) || !Snapshot.safe(x.fileName)) continue;
            Path f = VaultCrypto.mediaDir().resolve(x.fileName);
            if (Files.exists(f)) out.add(f);
        }
        return out;
    }

    /** {@code notDown}: items a pull just before this couldn't bring. */
    private static Backup.Result push(Store found, String password, Backup.Progress progress, int notDown) throws Exception {
        VaultStore vault = VaultStore.get();
        if (!settleKey(found, password)) publishKeyring(found, true); // Before anything is stored under its key.
        Index index = loadIndex(found);
        int unsent = upload(found, vault, index, progress);

        // The uploads may have taken hours: what another device stored meanwhile is taken in.
        Store s = look();
        if (s != found) index.addMissing(loadIndex(s));

        progress.update(0, 0, "Finishing");
        Snapshot snapshot = Snapshot.capture(vault);
        String state = state(snapshot);
        snapshot.keepOut(LocalVaults.uuids(), Set.of());
        // A restore point names only what is stored, with the hash recorded at upload.
        snapshot.media.removeIf(r -> !index.entries.containsKey(r.fileName));
        for (Snapshot.MediaRecord r : snapshot.media) {
            JSONObject e = index.entries.get(r.fileName);
            if (r.sha256 == null && !e.isNull("sha256")) r.sha256 = e.optString("sha256", null);
        }
        // What the newest restore point holds stays, whatever this computer has, except what was
        // deleted (here, or on another device); this computer's marks go with it.
        List<Summary> all = readSnapshotIndex(s);
        Snapshot previous = newest(s, all);
        snapshot.settle(previous, index.entries.keySet(), VaultMarks.removedMarks(), VaultMarks.revivedMarks(),
                syncLocks(), System.currentTimeMillis());
        boolean same = snapshot.sameContentAs(previous);

        // None of these needs another: a restore point doesn't exist until the list below names it.
        List<Work<Void>> writes = List.of(() -> {
            publishKeyring(s, false);
            return null;
        }, () -> {
            if (index.changed || s.checksum(INDEX).isEmpty()) {
                if (s.changedMeanwhile(INDEX)) index.addMissing(loadIndex(s));
                saveIndex(s, index);
            }
            Prefs.put(PREF_UPLOADING, null);
            return null;
        }, () -> {
            if (!same) writeEncrypted(s, snapshot.id + ".json", s.snapshots, snapshot.toJson());
            return null;
        }, () -> {
            uploadBackgrounds(s);
            return null;
        });
        lanes(writes, writes.size(), Work::run);
        lap("write");
        boolean crossed = false;
        if (same) {
            SyncLog.line("The newest restore point already holds all of this");
        } else {
            Summary mine = new Summary();
            mine.id = snapshot.id;
            mine.createdAt = snapshot.createdAt;
            mine.device = snapshot.device;
            mine.installId = snapshot.installId;
            mine.itemCount = snapshot.media.size();
            mine.totalBytes = index.bytes();
            if (s.changedMeanwhile(SNAPSHOT_INDEX)) {
                // Another device published while this one worked: its point stays on the list, and the
                // next sync brings the two together.
                crossed = true;
                SyncLog.line("Another device backed up at the same time; the next sync joins the two");
                all = readSnapshotIndex(s);
            }
            all.add(mine);
            writeSnapshotIndex(s, retain(all, System.currentTimeMillis()));
            lap("publish");
            SyncLog.line("New restore point: " + mine.itemCount + " items");
        }
        VaultMarks.confirmed();
        failedItems = notDown + unsent;
        if (unsent == 0) Prefs.put(PREF_STATE, state);
        Backup.Result result = matched(s, failedItems == 0 && !crossed);
        if (unsent > 0) throw new Unsent(unsent + (unsent == 1 ? " item" : " items") + " couldn't be uploaded this time; the rest are backed up.");
        return result;
    }

    /**
     * Uploads what {@code index} doesn't have, a few at a time, saving the index as it goes and whenever it
     * has to stop. Returns how many items couldn't be sent.
     */
    private static int upload(Store s, VaultStore vault, Index index, Backup.Progress progress) throws Exception {
        List<Path> files = toUpload(vault, index);
        if (files.isEmpty()) return 0;
        long total = 0, started = System.currentTimeMillis();
        for (Path f : files) total += Files.size(f);
        Meter meter = new Meter(progress, "Uploading", files.size(), total);
        AtomicInteger failed = new AtomicInteger();
        long[] checkpoint = {0, started}; // [files since the last save, when it was]; guarded by index, like the index itself.
        boolean fresh = Prefs.get(PREF_UPLOADING) == null;
        Prefs.put(PREF_UPLOADING, "true");
        try {
            lanes(files, LANES, f -> {
                meter.check();
                String name = f.getFileName().toString();
                Meter.One one = meter.new One(Files.size(f));
                Path staged = stage(name);
                try {
                    MessageDigest sha = MessageDigest.getInstance("SHA-256");
                    try (InputStream in = new DigestInputStream(VaultCrypto.read(f), sha);
                         OutputStream file = Files.newOutputStream(staged);
                         OutputStream enc = Portable.encrypting(file, VaultCrypto.backupKey(), VaultCrypto.backupKeyId())) {
                        in.transferTo(enc);
                    } catch (IOException unreadable) {
                        throw new GeneralSecurityException("Couldn't read an item here", unreadable); // This one only.
                    }
                    JSONObject at = s.drive.put(staged, name, BINARY, s.objects, fresh ? null : s.drive.newest(name, s.objects), one);
                    synchronized (index) {
                        index.put(new JSONObject().put("name", name).put("driveId", at.getString("id")).put("size", Files.size(staged))
                                .put("sha256", HexFormat.of().formatHex(sha.digest())).put("uploadedAt", System.currentTimeMillis()));
                        checkpoint[0]++;
                    }
                    JUST_STORED.add(name);
                    stored();
                } catch (Drive.RefusedException | GeneralSecurityException e) {
                    failed.incrementAndGet(); // This one file; the others can still go.
                    SyncLog.failed("Could not upload an item; going on", e);
                } catch (IOException e) {
                    meter.check(); // Stopped by the person, not by the connection.
                    throw e;
                } finally {
                    Files.deleteIfExists(staged);
                }
                one.over();
                synchronized (index) {
                    long now = System.currentTimeMillis();
                    if (checkpoint[0] >= CHECKPOINT_FILES || (checkpoint[0] > 0 && now - checkpoint[1] >= CHECKPOINT_MS)) {
                        saveIndex(s, index);
                        checkpoint[0] = 0;
                        checkpoint[1] = now;
                    }
                }
            });
        } catch (Exception stopped) {
            synchronized (index) {
                try {
                    if (index.changed) saveIndex(s, index);
                } catch (IOException offline) {
                    SyncLog.failed("Could not save the index before stopping", offline);
                }
            }
            throw stopped;
        }
        lap("upload");
        SyncLog.line("Uploaded " + (files.size() - failed.get()) + " items, " + ViewerView.bytes(total) + ", in " + seconds(started));
        return failed.get();
    }

    /** The newest restore point, or null (none yet, or a damaged one). */
    private static Snapshot newest(Store s, List<Summary> all) throws Exception {
        if (all.isEmpty()) return null;
        String name = all.get(0).id + ".json";
        try {
            JSONObject doc;
            try {
                doc = readEncrypted(s, name, s.snapshots, true);
            } catch (GeneralSecurityException stale) {
                // The copy here may be from before another device gave the backup a new key.
                if (!Files.deleteIfExists(keptDir().resolve(name))) throw stale;
                doc = readEncrypted(s, name, s.snapshots, true);
            }
            return doc == null ? null : Snapshot.fromJson(doc);
        } catch (GeneralSecurityException | org.json.JSONException damaged) {
            // Not a lost connection: that would mean publishing one without what others stored.
            SyncLog.failed("Couldn't open the newest restore point", damaged);
            return null;
        }
    }

    /** At the first vault unlock after Notes+ starts, if switched on: a quiet pull, then push. */
    static void syncAfterUnlock() {
        if (syncedThisRun || !connected() || !"true".equals(Prefs.get(PREF_SYNC_ON_START))) return;
        syncedThisRun = true;
        Vault.working(true); // Left meanwhile, the vault keeps its key until this ends.
        Thread t = new Thread(() -> {
            try {
                pullThenPush(null, new Backup.Progress() {
                    @Override
                    public void update(long done, long total, String message) {
                    }

                    @Override
                    public boolean stopped() {
                        return false;
                    }
                });
            } catch (Exception e) {
                System.getLogger("CloudBackup").log(System.Logger.Level.WARNING, "Vault sync at start didn't finish", e);
            } finally {
                javafx.application.Platform.runLater(() -> Vault.working(false));
            }
        }, "vault-sync-start");
        t.setDaemon(true);
        t.start();
    }

    static final String PREF_SYNC_ON_START = "vault_sync_on_start";
    /** "Sync vault locks across devices": the newest lock of each vault wins everywhere it's on. */
    static final String PREF_SYNC_LOCKS = "vault_sync_locks";

    static boolean syncLocks() {
        return "true".equals(Prefs.get(PREF_SYNC_LOCKS));
    }
    private static volatile boolean syncedThisRun;

    // ================================================================ restore

    /** The restore points on Drive, newest first. May need the key (see {@link #settleKey}). */
    static List<Summary> restorePoints(String password, Backup.Progress progress) throws Exception {
        return run("list restore points", progress, p -> () -> {
            p.update(0, 0, "Reading your Drive backup");
            Store s = look();
            fetchLists(s);
            settleKey(s, password);
            return readSnapshotIndex(s);
        });
    }

    /**
     * Restores one point. Only items missing here are downloaded, each checked against the hash
     * recorded when it was uploaded; nothing local is deleted. {@code replaceLocal} lets the
     * backup's vault names, locks and wallpapers win.
     */
    static Backup.Result restore(String snapshotId, boolean replaceLocal, Backup.Progress progress) throws Exception {
        return run("restore", progress, p -> () -> {
            p.update(0, 0, "Reading the restore point");
            Store s = look();
            JSONObject doc = readEncrypted(s, snapshotId + ".json", s.snapshots, false);
            if (doc == null) throw new IOException("That restore point is no longer on Drive");
            Snapshot snapshot = Snapshot.fromJson(doc);
            int failed = bringBack(s, snapshot, replaceLocal, false, p);
            if (failed > 0) {
                throw new Unsent(failed + (failed == 1 ? " item" : " items") + " couldn't be restored. Everything else is back."
                        + " (Items from very old phone backups open only on the phone.)");
            }
            return new Backup.Result(snapshot.media.size(), 0);
        });
    }

    /**
     * {@code pull}: the newest point, as part of a sync: what this computer deleted isn't brought
     * back, and what the backup says was deleted goes from here. Otherwise (a restore point picked
     * by hand) everything it brings back is marked as revived, so the next backups un-delete it.
     * Returns how many items couldn't be brought.
     */
    private static int bringBack(Store s, Snapshot snapshot, boolean replaceLocal, boolean pull, Backup.Progress progress) throws Exception {
        Set<String> local = LocalVaults.uuids();
        snapshot.keepOut(pull ? local : Set.of(), LocalVaults.keys(VaultStore.get()));
        Index index = loadIndex(s);
        Set<String> deletedHere = pull ? VaultMarks.removedMarks().keySet() : Set.of();
        List<Snapshot.MediaRecord> missing = new ArrayList<>();
        long total = 0, started = System.currentTimeMillis();
        for (Snapshot.MediaRecord r : snapshot.media) {
            if (!Snapshot.safe(r.fileName) || Files.exists(VaultCrypto.mediaDir().resolve(r.fileName))) continue;
            if (deletedHere.contains(r.fileName) || (pull && snapshot.removed.containsKey(r.fileName))) continue;
            missing.add(r);
            JSONObject e = index.entries.get(r.fileName);
            if (e != null) total += e.optLong("size");
        }
        Set<Path> written = ConcurrentHashMap.newKeySet();
        AtomicInteger failed = new AtomicInteger();
        Meter meter = new Meter(progress, "Downloading", missing.size(), total);
        try {
            List<Work<Void>> both = List.of(() -> {
                lanes(missing, LANES, r -> {
                    meter.check();
                    JSONObject e = index.entries.get(r.fileName);
                    Meter.One one = meter.new One(e == null ? 0 : e.optLong("size"));
                    if (e == null || !bring(s, r, e, one, meter, written)) failed.incrementAndGet();
                    one.over();
                });
                return null;
            }, () -> {
                // A sync only needs them for a vault that isn't here yet: it never changes the others' looks.
                boolean arriving = false;
                for (Snapshot.VaultRecord v : snapshot.vaults) arriving |= v.uuid != null && !v.isMain && VaultStore.get().vaultByUuid(v.uuid) == null;
                if (!pull || arriving) downloadBackgrounds(s);
                return null;
            });
            lanes(both, both.size(), Work::run);
            if (!missing.isEmpty()) SyncLog.line("Brought down " + (missing.size() - failed.get()) + " of " + missing.size() + " items in " + seconds(started));
            progress.update(0, 0, "Updating your vaults");
            snapshot.media.removeIf(r -> !Files.exists(VaultCrypto.mediaDir().resolve(r.fileName)));
            if (!pull) {
                // Picked by hand: what it brings back is wanted again, here and everywhere.
                Set<String> kept = new HashSet<>();
                for (Snapshot.MediaRecord r : snapshot.media) if (local.contains(r.vaultUuid)) kept.add(r.fileName);
                for (Path f : written) if (!kept.contains(f.getFileName().toString())) VaultMarks.revived(f.getFileName().toString());
                for (Snapshot.AlbumRecord a : snapshot.albums) if (!local.contains(a.vaultUuid)) if (snapshot.removed.containsKey("album:" + a.uuid) || VaultMarks.removedMarks().containsKey("album:" + a.uuid)) VaultMarks.revived("album:" + a.uuid);
                for (Snapshot.VaultRecord v : snapshot.vaults) if (!local.contains(v.uuid) && VaultMarks.removedMarks().containsKey("vault:" + v.uuid)) VaultMarks.revived("vault:" + v.uuid);
            }
            snapshot.apply(VaultStore.get(), replaceLocal, pull && syncLocks(), VaultMarks.revivedMarks());
            written.clear(); // Rows point at them now; they stay.
        } finally {
            // A failed or cancelled restore leaves no file without a row.
            for (Path f : written) Files.deleteIfExists(f);
        }
        return failed.get();
    }

    /** One item, checked against the hash recorded when it was uploaded. False when this one can't be had. */
    private static boolean bring(Store s, Snapshot.MediaRecord r, JSONObject e, Meter.One one, Meter meter, Set<Path> written) throws Exception {
        Path staged = stage(r.fileName), target = VaultCrypto.mediaDir().resolve(r.fileName);
        try {
            try {
                s.drive.download(e.getString("driveId"), staged, one);
            } catch (Drive.RefusedException gone) {
                SyncLog.failed("An item couldn't be fetched from Drive", gone);
                return false;
            } catch (IOException ex) {
                meter.check(); // Stopped by the person, not by the connection.
                throw ex;
            }
            try {
                String expected = r.sha256 != null ? r.sha256 : e.isNull("sha256") ? null : e.optString("sha256", null);
                MessageDigest sha = MessageDigest.getInstance("SHA-256");
                try (InputStream raw = Files.newInputStream(staged);
                     InputStream plain = decrypting(raw);
                     OutputStream out = new DigestOutputStream(VaultCrypto.write(VaultCrypto.mediaDir(), r.fileName), sha)) {
                    plain.transferTo(out);
                }
                if (expected != null && !expected.equalsIgnoreCase(HexFormat.of().formatHex(sha.digest()))) {
                    Files.deleteIfExists(target);
                    throw new IOException("It didn't match its recorded hash");
                }
                written.add(target);
                return true;
            } catch (Exception damaged) {
                SyncLog.failed("Could not restore an item", damaged);
                return false;
            }
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    /** Keeps a restore point regardless of age, or lets it age out again. */
    static void setPinned(String snapshotId, boolean pinned, Backup.Progress progress) throws Exception {
        run("keep a restore point", progress, p -> () -> {
            Store s = look();
            List<Summary> all = readSnapshotIndex(s);
            for (Summary x : all) if (x.id.equals(snapshotId)) x.pinned = pinned;
            writeSnapshotIndex(s, all);
            return null;
        });
    }

    // ====================================================== retention and GC

    /** The phone's rule: anything pinned, the 3 newest per installation, one a day for 30 days. */
    static List<Summary> retain(List<Summary> all, long now) {
        Map<String, List<Summary>> byInstall = new LinkedHashMap<>();
        for (Summary x : all) {
            String key = x.installId != null ? x.installId : x.device != null ? x.device : "unknown";
            byInstall.computeIfAbsent(key, k -> new ArrayList<>()).add(x);
        }
        SimpleDateFormat day = new SimpleDateFormat("yyyyMMdd", Locale.US);
        List<Summary> kept = new ArrayList<>();
        for (List<Summary> bucket : byInstall.values()) {
            bucket.sort((a, b) -> Long.compare(b.createdAt, a.createdAt));
            Set<String> days = new HashSet<>();
            for (int i = 0; i < bucket.size(); i++) {
                Summary x = bucket.get(i);
                boolean daily = now - x.createdAt < KEEP_DAILY_FOR_MS && days.add(day.format(new Date(x.createdAt)));
                if (x.pinned || i < KEEP_RECENT || daily) kept.add(x);
            }
        }
        kept.sort((a, b) -> Long.compare(b.createdAt, a.createdAt));
        return kept;
    }

    private static final java.util.concurrent.atomic.AtomicBoolean TIDYING = new java.util.concurrent.atomic.AtomicBoolean();

    /** Once a day, two minutes after a sync and only while the vault is open: nobody waits for it. */
    private static void tidySoon() {
        if (System.currentTimeMillis() - Prefs.getLong(PREF_LAST_TIDY) < DAY_MS || !TIDYING.compareAndSet(false, true)) return;
        java.util.concurrent.CompletableFuture.delayedExecutor(2, java.util.concurrent.TimeUnit.MINUTES).execute(() ->
                javafx.application.Platform.runLater(() -> {
                    if (!Vault.isOpen() || !connected()) {
                        TIDYING.set(false);
                        return;
                    }
                    Vault.working(true);
                    Thread t = new Thread(() -> {
                        try {
                            tidy();
                        } catch (Exception e) {
                            SyncLog.failed("Not tidied this time", e);
                        } finally {
                            TIDYING.set(false);
                            javafx.application.Platform.runLater(() -> Vault.working(false));
                        }
                    }, "vault-sync-tidy");
                    t.setDaemon(true);
                    t.start();
                }));
    }

    static void tidy() throws Exception {
        RUN.lockInterruptibly();
        try {
            long started = System.currentTimeMillis();
            Store s = look();
            if (s.checksum(SNAPSHOT_INDEX).isEmpty() || !settleKey(s, null)) return;
            boolean matched = unchanged(s);
            List<Summary> kept = readSnapshotIndex(s);
            Snapshot newest = newest(s, kept);
            if (newest == null) return;
            collectGarbage(s, loadIndex(s), newest, kept);
            if (matched) Prefs.put(PREF_MATCHED, state(s)); // The lists changed, not what they say of us.
            SyncLog.line("Tidied in " + seconds(started));
        } finally {
            RUN.unlock();
        }
    }

    /**
     * Removes restore points the list no longer names, then objects no restore point names; neither
     * within a day, since another device may be mid-backup. If any point can't be read, nothing goes.
     */
    private static void collectGarbage(Store s, Index index, Snapshot newest, List<Summary> kept) throws Exception {
        long now = System.currentTimeMillis();
        Set<String> orphans = ConcurrentHashMap.newKeySet(), names = new HashSet<>();
        orphans.addAll(index.entries.keySet());
        for (Snapshot.MediaRecord r : newest.media) orphans.remove(r.fileName);
        orphans.removeIf(name -> {
            long at = index.entries.get(name).optLong("uploadedAt");
            return at > 0 && now - at < ORPHAN_GRACE_MS;
        });
        for (Summary x : kept) names.add(x.id + ".json");
        List<JSONObject> files = new ArrayList<>();
        for (JSONObject f : s.drive.children(s.snapshots)) {
            if (!isRestorePoint(f.getString("name"))) continue;
            boolean aged = !names.contains(f.getString("name")) && f.has("createdTime")
                    && now - java.time.Instant.parse(f.getString("createdTime")).toEpochMilli() > ORPHAN_GRACE_MS;
            if (aged) s.drive.delete(f.getString("id"));
            else files.add(f);
        }
        if (!orphans.isEmpty()) {
            lanes(files, LANES, f -> {
                for (Snapshot.MediaRecord r : Snapshot.fromJson(open(fetch(s, f.getString("id"), f.getString("name")))).media) orphans.remove(r.fileName);
            });
        }
        for (String name : orphans) {
            s.drive.delete(index.entries.get(name).getString("driveId"));
            index.remove(name);
            JUST_STORED.remove(name);
        }
        if (index.changed) saveIndex(s, index);
        Prefs.put(PREF_LAST_TIDY, now);
    }

    private static boolean isRestorePoint(String name) {
        return name.matches("\\d{8}T.*\\.json");
    }

    // =============================================================== documents

    /** What the backup holds: by name, {name, driveId, size, sha256, uploadedAt}. */
    private static final class Index {
        final Map<String, JSONObject> entries = new LinkedHashMap<>();
        /** Differs from what is on Drive: only then is it written. */
        boolean changed;

        static Index of(JSONObject doc) {
            Index index = new Index();
            JSONArray objects = doc.optJSONArray("objects");
            for (int i = 0; objects != null && i < objects.length(); i++) {
                JSONObject o = objects.optJSONObject(i);
                if (o != null && o.has("name") && o.has("driveId")) index.entries.put(o.getString("name"), o);
            }
            return index;
        }

        void put(JSONObject entry) {
            entries.put(entry.getString("name"), entry);
            changed = true;
        }

        void remove(String name) {
            entries.remove(name);
            changed = true;
        }

        /** Takes in what another device stored since this was read. */
        void addMissing(Index newer) {
            for (JSONObject e : newer.entries.values()) if (!entries.containsKey(e.getString("name"))) put(e);
        }

        long bytes() {
            long sum = 0;
            for (JSONObject e : entries.values()) sum += e.optLong("size");
            return sum;
        }
    }

    private static Index loadIndex(Store s) throws Exception {
        try {
            JSONObject doc = readEncrypted(s, INDEX, s.root, true);
            if (doc != null) return Index.of(doc);
        } catch (GeneralSecurityException | org.json.JSONException unreadable) {
            SyncLog.failed("The list of stored items is unreadable; rebuilding it", unreadable); // As the phone does.
        }
        Index index = new Index();
        for (JSONObject f : s.drive.children(s.objects)) {
            index.put(new JSONObject().put("name", f.getString("name")).put("driveId", f.getString("id"))
                    .put("size", f.optLong("size")).put("sha256", JSONObject.NULL).put("uploadedAt", 0));
        }
        return index;
    }

    private static void saveIndex(Store s, Index index) throws Exception {
        writeEncrypted(s, INDEX, s.root, new JSONObject().put("formatVersion", 2)
                .put("generation", System.currentTimeMillis()).put("objects", new JSONArray(index.entries.values())));
        index.changed = false;
    }

    private static List<Summary> readSnapshotIndex(Store s) throws Exception {
        return summaries(readEncrypted(s, SNAPSHOT_INDEX, s.snapshots, true));
    }

    /** Newest first. */
    private static List<Summary> summaries(JSONObject doc) {
        List<Summary> out = new ArrayList<>();
        JSONArray array = doc == null ? null : doc.optJSONArray("snapshots");
        for (int i = 0; array != null && i < array.length(); i++) {
            JSONObject o = array.optJSONObject(i);
            if (o == null || o.isNull("id")) continue;
            Summary x = new Summary();
            x.id = o.optString("id");
            x.createdAt = o.optLong("createdAt");
            x.device = o.isNull("device") ? null : o.optString("device", null);
            x.installId = o.isNull("installId") ? null : o.optString("installId", null);
            x.itemCount = o.optInt("itemCount");
            x.totalBytes = o.optLong("totalBytes");
            x.pinned = o.optBoolean("pinned");
            out.add(x);
        }
        out.sort((a, b) -> Long.compare(b.createdAt, a.createdAt));
        return out;
    }

    private static void writeSnapshotIndex(Store s, List<Summary> list) throws Exception {
        JSONArray array = new JSONArray();
        for (Summary x : list) {
            array.put(new JSONObject().put("id", x.id).put("createdAt", x.createdAt)
                    .put("device", x.device == null ? JSONObject.NULL : x.device)
                    .put("installId", x.installId == null ? JSONObject.NULL : x.installId)
                    .put("itemCount", x.itemCount).put("totalBytes", x.totalBytes).put("pinned", x.pinned));
        }
        writeEncrypted(s, SNAPSHOT_INDEX, s.snapshots, new JSONObject().put("formatVersion", Snapshot.FORMAT_VERSION)
                .put("snapshots", array));
    }

    private static void writeEncrypted(Store s, String name, String parent, JSONObject doc) throws Exception {
        java.io.ByteArrayOutputStream sealed = new java.io.ByteArrayOutputStream();
        try (OutputStream enc = Portable.encrypting(sealed, VaultCrypto.backupKey(), VaultCrypto.backupKeyId())) {
            enc.write(doc.toString().getBytes(StandardCharsets.UTF_8));
        }
        write(s, name, parent, BINARY, sealed.toByteArray());
    }

    private static void write(Store s, String name, String parent, String mime, byte[] raw) throws Exception {
        Path staged = stage("doc_" + name);
        try {
            Files.write(staged, raw);
            // A restore point's name is new and random: nothing to look for.
            JSONObject there = isRestorePoint(name) ? null : s.lists.get(name);
            String existing = there != null ? there.getString("id") : isRestorePoint(name) ? null : s.drive.newest(name, parent);
            JSONObject at = s.drive.put(staged, name, mime, parent, existing, null);
            if (!isRestorePoint(name)) {
                s.lists.put(name, at);
                if (existing == null) s.pin(); // Its first time.
            }
        } finally {
            Files.deleteIfExists(staged);
        }
        keep(name, raw);
    }

    /** The lists as Drive holds them (still encrypted), so an unchanged one isn't downloaded again. */
    private static Path keptDir() {
        return VaultCrypto.dir().resolve("cloud_docs");
    }

    private static byte[] kept(String name) throws IOException {
        Path f = keptDir().resolve(name);
        return Files.exists(f) ? Files.readAllBytes(f) : null;
    }

    /** Only one restore point is kept beside the lists: the last one read or written, which is the newest. */
    private static void keep(String name, byte[] raw) throws IOException {
        Files.createDirectories(keptDir());
        Path part = keptDir().resolve(name + ".part");
        Files.write(part, raw);
        Files.move(part, keptDir().resolve(name), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        if (!isRestorePoint(name)) return;
        try (Stream<Path> files = Files.list(keptDir())) {
            for (Path f : files.toList()) {
                String other = f.getFileName().toString();
                if (isRestorePoint(other) && !other.equals(name)) Files.deleteIfExists(f);
            }
        }
    }

    /** From this computer's copy when Drive's is the same; null when there is no such document. */
    private static byte[] read(Store s, String name, String parent, boolean keep) throws IOException {
        byte[] raw = kept(name);
        String id;
        if (isRestorePoint(name)) {
            if (raw != null) return raw; // Written once, never changed.
            id = s.drive.newest(name, parent);
        } else {
            JSONObject there = s.lists.get(name);
            if (there != null && raw != null && there.optString("md5Checksum").equals(md5(raw))) return raw;
            id = there != null ? there.getString("id") : null;
        }
        if (id == null) return null;
        raw = fetch(s, id, name);
        if (keep) keep(name, raw);
        return raw;
    }

    private static byte[] fetch(Store s, String id, String name) throws IOException {
        Path staged = stage("dl_" + name);
        try {
            s.drive.download(id, staged);
            return Files.readAllBytes(staged);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static String md5(byte[] raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(raw));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static JSONObject readEncrypted(Store s, String name, String parent, boolean keep) throws Exception {
        byte[] raw = read(s, name, parent, keep);
        return raw == null ? null : open(raw);
    }

    /** A plain-JSON document (very old) is read as it is. What can't be opened isn't a lost connection. */
    private static JSONObject open(byte[] raw) throws Exception {
        if (raw.length > 0 && raw[0] == '{') return new JSONObject(new String(raw, StandardCharsets.UTF_8));
        try (InputStream plain = decrypting(new ByteArrayInputStream(raw))) {
            return new JSONObject(new String(plain.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException damaged) {
            throw new GeneralSecurityException("Unreadable document", damaged);
        }
    }

    /** The plaintext of a v3 payload under this computer's backup key. */
    private static InputStream decrypting(InputStream raw) throws IOException {
        PushbackInputStream in = new PushbackInputStream(raw, 11);
        byte[] header = Portable.header(in);
        if (!Portable.keyId(header).equals(VaultCrypto.backupKeyId())) {
            throw new IOException("Made with another vault key");
        }
        return Portable.decrypting(in, header, VaultCrypto.backupKey());
    }

    // ============================================================ wallpapers

    /** Wallpaper files of the vaults that sync (their folder's name says whose), in a stable order. */
    private static List<Path> wallpapers() throws Exception {
        Set<String> skip = new HashSet<>(), local = LocalVaults.uuids();
        for (VaultStore.Vault v : VaultStore.get().vaults()) if (local.contains(v.uuid)) skip.add("bg_vault_" + v.id);
        List<Path> out = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(VaultCrypto.dir())) {
            for (Path dir : dirs.filter(d -> Files.isDirectory(d) && d.getFileName().toString().startsWith("bg_")).toList()) {
                if (skip.contains(dir.getFileName().toString())) continue;
                try (Stream<Path> files = Files.list(dir)) {
                    files.filter(Files::isRegularFile).forEach(out::add);
                }
            }
        }
        java.util.Collections.sort(out);
        return out;
    }

    /** Wallpapers (vault backgrounds), each uploaded once by name, as the phone does, and remembered here. */
    private static void uploadBackgrounds(Store s) throws Exception {
        List<Path> files = wallpapers();
        if (files.isEmpty()) return;
        String bgRoot = s.backgrounds();
        JSONObject sent = Prefs.get(PREF_WALLPAPERS) == null ? new JSONObject() : new JSONObject(Prefs.get(PREF_WALLPAPERS));
        for (Path f : files) {
            String dir = f.getParent().getFileName().toString(), name = f.getFileName().toString();
            String mark = bgRoot + "/" + dir + "/" + name;
            if (sent.has(mark)) continue;
            Path staged = stage("bg_" + name);
            try {
                String remote = s.drive.folder(dir, bgRoot);
                if (s.drive.newest(name, remote) == null) {
                    try (InputStream in = Files.newInputStream(f);
                         OutputStream file = Files.newOutputStream(staged);
                         OutputStream enc = Portable.encrypting(file, VaultCrypto.backupKey(), VaultCrypto.backupKeyId())) {
                        in.transferTo(enc);
                    }
                    s.drive.put(staged, name, BINARY, remote, null, null);
                }
                Prefs.put(PREF_WALLPAPERS, sent.put(mark, true).toString());
            } catch (Drive.AuthException | Drive.QuotaException fatal) {
                throw fatal;
            } catch (Exception e) {
                SyncLog.failed("Could not upload a wallpaper", e);
            } finally {
                Files.deleteIfExists(staged);
            }
        }
    }

    /** Wallpapers this computer doesn't have yet. */
    private static void downloadBackgrounds(Store s) {
        try {
            String bgRoot = s.backgrounds;
            if (bgRoot == null) return;
            for (JSONObject dir : s.drive.children(bgRoot)) {
                String dirName = dir.getString("name");
                if (!dirName.startsWith("bg_") || !Snapshot.safe(dirName)) continue;
                Path local = VaultCrypto.dir().resolve(dirName);
                for (JSONObject f : s.drive.children(dir.getString("id"))) {
                    String name = f.getString("name");
                    if (!Snapshot.safe(name) || Files.exists(local.resolve(name))) continue;
                    Path staged = stage("bg_" + name);
                    try {
                        s.drive.download(f.getString("id"), staged);
                        Files.createDirectories(local);
                        Path part = local.resolve(name + ".part");
                        try (InputStream raw = Files.newInputStream(staged); InputStream plain = decrypting(raw)) {
                            Files.copy(plain, part, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        }
                        Files.move(part, local.resolve(name), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    } catch (Exception e) {
                        System.getLogger("CloudBackup").log(System.Logger.Level.INFO, "Wallpaper " + name + " skipped", e);
                    } finally {
                        Files.deleteIfExists(staged);
                    }
                }
            }
        } catch (Exception e) {
            System.getLogger("CloudBackup").log(System.Logger.Level.INFO, "Wallpapers not restored", e);
        }
    }

    // ================================================================ plumbing

    /** A staging file for ciphertext only: plaintext never touches the disk. */
    private static Path stage(String name) throws IOException {
        Path dir = Storage.root().resolve("cache").resolve("cloudstage");
        Files.createDirectories(dir);
        Path f = dir.resolve(name.replaceAll("[^A-Za-z0-9._-]", "_"));
        Files.deleteIfExists(f);
        return f;
    }

    /** Leftovers of a run that was killed. */
    static void clearStaging() {
        Path dir = Storage.root().resolve("cache").resolve("cloudstage");
        try (Stream<Path> files = Files.exists(dir) ? Files.list(dir) : Stream.empty()) {
            for (Path f : files.toList()) Files.deleteIfExists(f);
        } catch (IOException ignored) {
            // Next time.
        }
    }

}
