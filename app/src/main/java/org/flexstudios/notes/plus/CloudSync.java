package org.flexstudios.notes.plus;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.google.android.gms.auth.api.signin.GoogleSignInAccount;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.security.DigestInputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import javax.crypto.SecretKey;

/**
 * Backup, restore and retention against the Drive object store.
 *
 * The upload set is {@code local − alreadyStored}, read from {@link ObjectIndex} in one API
 * call. With 5 GB stored and 300 MB new, 300 MB is read, encrypted and sent.
 *
 * Three rules keep it safe:
 * <ul>
 *   <li><b>One operation at a time.</b> Every mutating call holds {@link #RUN}, so the
 *       background worker and a restore started from Settings can never interleave their
 *       read-modify-write of the index.</li>
 *   <li><b>Progress is durable.</b> The index is saved every {@link #CHECKPOINT_FILES} files
 *       or {@link #CHECKPOINT_MS}, and when the run is asked to stop. A multi-gigabyte first
 *       backup that the system interrupts resumes where it was instead of starting over.</li>
 *   <li><b>Nothing a restore point names is deleted.</b> Restore points are kept by age (see
 *       {@link #applyRetention}); an object is collectable only once none of them names it.</li>
 * </ul>
 */
public class CloudSync {

    private static final String TAG = "CloudSync";
    private static final String SNAPSHOT_INDEX = "index.json";
    private static final String BASELINE_FILE = "last_synced_manifest.json";
    static final String PREF_LAST_SYNC = "drive_last_sync";
    /** "Sync vault locks across devices": the newest lock of each vault wins everywhere it's on. */
    static final String PREF_SYNC_LOCKS = "vault_sync_locks";

    static boolean syncLocks(Context context) {
        return SecurityHelper.getAppPrefs(context).getBoolean(PREF_SYNC_LOCKS, false);
    }

    /** What this phone and the backup held when they last matched ({@link #state}). */
    static final String PREF_MATCHED = "drive_matched";
    /**
     * The locks this phone last wrote a keyring for, as a hash. Another device's keyring opens the same
     * backup: writing ours over it at every sync made each device's sync news to the other.
     */
    private static final String PREF_KEYRING = "drive_keyring";
    private static final String PREF_LAST_TIDY = "drive_last_tidy";
    private static final String PREF_WALLPAPERS = "drive_wallpapers";

    /** Files moved at once. */
    private static final int LANES = 3;
    /** One look at Drive serves the steps of one run that follow within this. */
    private static final long LOOK_LASTS_MS = 20_000;
    /** An upload began and hasn't ended well: some files may be on Drive without the index knowing. */
    private static final String PREF_UPLOADING = "drive_uploading";

    private static final int CHECKPOINT_FILES = 20;
    private static final long CHECKPOINT_MS = TimeUnit.SECONDS.toMillis(60);

    /** The newest restore points of each installation, kept regardless of age. */
    private static final int KEEP_RECENT = 3;
    /** Beyond those, one per day is kept for this long. */
    private static final long KEEP_DAILY_FOR_MS = TimeUnit.DAYS.toMillis(30);
    /**
     * Objects younger than this are never collected, even if no restore point names them
     * yet: another device may be mid-backup and about to publish one that does.
     */
    private static final long ORPHAN_GRACE_MS = TimeUnit.HOURS.toMillis(24);

    /** Serialises every mutating operation in the process. */
    private static final ReentrantLock RUN = new ReentrantLock();

    public interface Progress {
        void onStage(String message);

        void onItem(int done, int total, long bytesDone, long bytesTotal);

        /** Polled between files; return true to checkpoint and stop. */
        default boolean isStopped() {
            return false;
        }
    }

    /** What a backup is about to do, computed before anything is transferred. */
    public static class Plan {
        public int localCount;
        public int storedCount;
        public long storedBytes;
        public final List<String> toUpload = new ArrayList<>();
        public long uploadBytes;
        /** This device has never synced against a store that already holds data. */
        public boolean needsChoice;
    }

    /** How a first-time mismatch between device and store should be settled. */
    public enum Resolution {
        /** Union of both. Nothing is deleted anywhere. The safe default. */
        MERGE,
        /** The store wins; local media missing from it is left alone but not backed up. */
        DOWNLOAD,
        /** The device wins; objects no retained snapshot names become collectable. */
        UPLOAD
    }

    private interface Operation<T> {
        T run() throws Exception;
    }

    private final Context context;
    private final DriveStore store;
    private final AppDatabase db;

    private String rootId;
    private String objectsId;
    private String snapshotsId;
    private long lookedAt;
    /** Items the last run couldn't move, for the worker to report. */
    int failedItems;

    public CloudSync(Context context, GoogleSignInAccount account) {
        this(context, new DriveStore(context, account));
    }

    CloudSync(Context context, DriveStore store) {
        this.context = context.getApplicationContext();
        this.store = store;
        this.db = AppDatabase.getInstance(this.context);
    }

    private <T> T exclusive(Progress progress, Operation<T> operation) throws Exception {
        if (!RUN.tryLock()) {
            stage(progress, "Waiting for the backup in progress");
            RUN.lockInterruptibly();
        }
        try {
            return operation.run();
        } finally {
            RUN.unlock();
        }
    }

    /** Where the backup is and the checksums of its documents, in one request. */
    private void look() throws IOException {
        if (rootId != null && System.currentTimeMillis() - lookedAt < LOOK_LASTS_MS) return;
        List<String> inRoot = java.util.Arrays.asList(ObjectIndex.FILE_NAME, VaultCrypto.KEYRING_FILE);
        List<String> inSnapshots = java.util.Collections.singletonList(SNAPSHOT_INDEX);
        boolean found = store.look(inRoot, inSnapshots);
        rootId = store.rootFolder();
        objectsId = store.folder(DriveStore.FOLDER_OBJECTS, rootId);
        snapshotsId = store.folder(DriveStore.FOLDER_SNAPSHOTS, rootId);
        if (!found) {
            // Without the lists' checksums nothing could be compared, so the look is taken again from there.
            log("Found the backup's folders step by step");
            store.pin(rootId, objectsId, snapshotsId, inRoot, inSnapshots);
        }
        lookedAt = System.currentTimeMillis();
        lap("look");
    }

    private SharedPreferences prefs() {
        return SecurityHelper.getAppPrefs(context);
    }

    String asked() {
        return store.asked();
    }

    /** Where the time went, for the sync log: "look 0.8, lists 1.9, ...". */
    private final StringBuilder laps = new StringBuilder();
    private long lapAt = System.currentTimeMillis();

    private void lap(String what) {
        long now = System.currentTimeMillis();
        if (now - lapAt < 50) return; // Nothing to do there: said by its absence.
        laps.append(laps.length() == 0 ? "" : ", ").append(what).append(' ')
                .append(String.format(Locale.US, "%.1f", (now - lapAt) / 1000.0));
        lapAt = now;
    }

    String laps() {
        return laps.toString();
    }

    /** The three lists at once: each that changed is a download, and they don't depend on each other. */
    private void fetchLists() throws Exception {
        lanes(java.util.Arrays.asList(ObjectIndex.FILE_NAME, VaultCrypto.KEYRING_FILE, SNAPSHOT_INDEX), LANES,
                name -> store.fetch(name, name.equals(SNAPSHOT_INDEX) ? snapshotsId : rootId));
        lap("lists");
    }

    private void log(String text) {
        SyncLog.line(context, text);
    }

    // --------------------------------------------------------- without asking Drive

    /** What this phone last knew of the backup, for showing at once; null when it knows nothing yet. */
    static final class Known {
        final Plan plan;
        final List<Snapshot.Summary> points;
        /** In the newest restore point: what the vaults hold. The rest is only kept for older points. */
        final int items;
        /** -1 when this phone doesn't have that point's own list. */
        final long bytes;

        Known(Plan plan, List<Snapshot.Summary> points, int items, long bytes) {
            this.plan = plan;
            this.points = points;
            this.items = items;
            this.bytes = bytes;
        }
    }

    static Known known(Context context) {
        JSONObject index = DriveStore.keptDocument(context, ObjectIndex.FILE_NAME);
        if (index == null) return null;
        try {
            ObjectIndex stored = ObjectIndex.fromJson(index);
            List<Snapshot.Summary> points = summaries(DriveStore.keptDocument(context, SNAPSHOT_INDEX));
            int items = points.isEmpty() ? 0 : points.get(0).itemCount;
            long bytes = points.isEmpty() ? 0 : -1;
            JSONObject newest = points.isEmpty() ? null : DriveStore.keptDocument(context, points.get(0).id + ".json");
            if (newest != null) {
                bytes = 0;
                for (String name : Snapshot.fromJson(newest).mediaFileNames()) {
                    ObjectIndex.Entry entry = stored.get(name);
                    if (entry != null) bytes += entry.size;
                }
            }
            return new Known(plan(context, stored), points, items, bytes);
        } catch (Exception e) {
            Log.w(TAG, "Couldn't read what was kept of the backup", e);
            return null;
        }
    }

    /** Uploaded in this process, before the list on this phone says so. */
    private static final Set<String> JUST_STORED = ConcurrentHashMap.newKeySet();

    /** Names the backup holds, as far as this phone knows; null when it can't tell. Background thread. */
    static synchronized Set<String> storedNames(Context context) {
        // The grid asks at every change: the list is only opened again when it was written again.
        long stamp = DriveStore.keptStamp(context, ObjectIndex.FILE_NAME);
        if (stamp == 0) return null;
        try {
            if (stamp != listedStamp) {
                JSONObject index = DriveStore.keptDocument(context, ObjectIndex.FILE_NAME);
                if (index == null) return null;
                listed = new HashSet<>(ObjectIndex.fromJson(index).names());
                listedStamp = stamp;
            }
            Set<String> names = new HashSet<>(listed);
            names.addAll(JUST_STORED);
            return names;
        } catch (Exception e) {
            return null;
        }
    }

    private static Set<String> listed;
    private static long listedStamp;

    // --------------------------------------------------------- did anything change

    /** One request: neither this phone nor the backup changed since they last matched. */
    private boolean unchanged() throws Exception {
        String matched = prefs().getString(PREF_MATCHED, null);
        // Deletions and revivals still have to be carried by a few more backups (VaultMarks).
        return matched != null && !store.checksum(SNAPSHOT_INDEX, snapshotsId).isEmpty() && VaultMarks.removedMarks(context).isEmpty()
                && VaultMarks.revivedMarks(context).isEmpty() && matched.equals(state());
    }

    /** This phone's vaults, items, locks, wallpapers and choices, and the backup's documents, in one hash. */
    private String state() throws Exception {
        List<String> lines = new ArrayList<>(Snapshot.capture(context, db, null).lines());
        File vaultDir = VaultMedia.vaultDir(context);
        String[] files = vaultDir.list();
        if (files != null) {
            java.util.Arrays.sort(files);
            for (String file : files) if (!file.endsWith(".part")) lines.add(file);
        }
        List<String> here = new ArrayList<>(LocalVaults.uuids(context));
        java.util.Collections.sort(here);
        lines.addAll(here);
        for (File wallpaper : wallpapers()) lines.add(wallpaper.getPath());
        lines.add(String.valueOf(syncLocks(context)));
        lines.add(VaultCrypto.keyringState(context, syncedVaults()));
        lines.add(store.checksum(SNAPSHOT_INDEX, snapshotsId));
        lines.add(store.checksum(ObjectIndex.FILE_NAME, rootId));
        lines.add(store.checksum(VaultCrypto.KEYRING_FILE, rootId));
        return hash(String.join("\n", lines));
    }

    private static String hash(String text) throws Exception {
        return VaultCrypto.bytesToHex(MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    /** The phone and the backup match: said on the settings screen, and the next run can stop there. */
    private void matched(boolean complete) throws Exception {
        SharedPreferences.Editor editor = prefs().edit().putLong(PREF_LAST_SYNC, System.currentTimeMillis());
        if (complete) editor.putString(PREF_MATCHED, state());
        else editor.remove(PREF_MATCHED);
        editor.apply();
    }

    // ------------------------------------------------------------- several at once

    interface Job<T> {
        void run(T item) throws Exception;
    }

    /** Runs {@code job} on every item, a few at a time. The first failure stops the rest and is thrown. */
    static <T> void lanes(List<T> items, int lanes, Job<T> job) throws Exception {
        if (items.isEmpty()) return;
        int n = Math.min(lanes, items.size());
        ExecutorService pool = Executors.newFixedThreadPool(n);
        AtomicInteger next = new AtomicInteger();
        AtomicReference<Exception> failure = new AtomicReference<>();
        try {
            List<Future<?>> running = new ArrayList<>();
            for (int lane = 0; lane < n; lane++) {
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

    /** The bytes of several transfers as one figure, reported as they move. */
    private static final class Meter {
        private final Progress progress;
        private final String verb;
        private final int total;
        private final long bytesTotal;
        private final AtomicInteger done = new AtomicInteger();
        private final AtomicLong bytes = new AtomicLong();

        Meter(Progress progress, String verb, int total, long bytesTotal) {
            this.progress = progress;
            this.verb = verb;
            this.total = total;
            this.bytesTotal = bytesTotal;
        }

        void check() throws IOException {
            if (progress != null && progress.isStopped()) throw new InterruptedIOException("Stopped; it will resume");
        }

        /** Follows one transfer, which counts as {@code size} once it's over, whatever was sent. */
        final class One implements DriveStore.Bytes {
            private final long size;
            private long counted;

            One(long size) {
                this.size = size;
            }

            @Override
            public synchronized void at(long now) throws IOException {
                check();
                move(Math.min(now, size));
            }

            private void move(long to) {
                bytes.addAndGet(to - counted);
                counted = to;
                report();
            }

            synchronized void over() {
                done.incrementAndGet();
                move(size);
            }
        }

        private void report() {
            stage(progress, verb + " " + Math.min(done.get() + 1, total) + " of " + total);
            item(progress, done.get(), total, bytes.get(), bytesTotal);
        }
    }

    // -------------------------------------------------------------------- plan

    /** Reads the store inventory and works out what a backup would cost. Transfers nothing. */
    public Plan plan() throws Exception {
        look();
        return plan(context, loadIndex());
    }

    private static Plan plan(Context context, ObjectIndex index) {
        List<SecretEntity> secrets = AppDatabase.getInstance(context).secretDao().getAllSecretsDirect();
        Set<String> here = LocalVaults.keys(context); // Vaults kept only on this phone never go up.
        secrets.removeIf(s -> here.contains(s.getFileName()));

        Plan plan = new Plan();
        plan.localCount = secrets.size();
        plan.storedCount = index.size();
        plan.storedBytes = index.totalBytes();

        File vaultDir = VaultMedia.vaultDir(context);
        for (SecretEntity secret : secrets) {
            String name = secret.getFileName();
            if (name == null || index.contains(name)) continue;
            File local = new File(vaultDir, name);
            if (!local.exists()) continue;
            plan.toUpload.add(name);
            plan.uploadBytes += local.length();
        }

        plan.needsChoice = !hasBaseline(context) && index.size() > 0;
        return plan;
    }

    // ------------------------------------------------------------------ backup

    /**
     * Uploads what the plan says is missing, then publishes a new restore point.
     *
     * Objects go first, then the index, then the restore point, so a run that dies part-way
     * leaves a consistent store that simply holds fewer objects. The restore point lists only
     * objects that are actually stored.
     */
    public Snapshot backup(Plan plan, Resolution resolution, Progress progress) throws Exception {
        return exclusive(progress, () -> {
            look();
            if (plan.toUpload.isEmpty() && unchanged()) {
                log("Nothing changed on either side");
                matched(true);
                stage(progress, "Up to date");
                return null;
            }
            fetchLists();
            boolean keyringThere = adoptKeyFromKeyring(null);

            if (!keyringThere) publishKeyring(true); // Before anything is stored under its key.

            ObjectIndex index = loadIndex();
            stage(progress, "Preparing");
            int failed = upload(plan, index, progress);
            if (!plan.toUpload.isEmpty()) lap("upload");

            // The uploads may have taken hours: what another device stored meanwhile is taken in.
            look();
            index.addMissing(loadIndex());

            stage(progress, "Finishing");
            Snapshot snapshot = Snapshot.capture(context, db, index.names());
            snapshot.keepOut(LocalVaults.uuids(context), java.util.Collections.<String>emptySet());
            // What the newest restore point holds stays, whatever this device has, except what was
            // deleted (here, or on another device); this device's marks go with it.
            List<Snapshot.Summary> summaries = readSnapshotIndex();
            Snapshot previous = newestRemote(summaries, VaultCrypto.localResolver(context, null));
            snapshot.settle(previous, index.names(), VaultMarks.removedMarks(context),
                    VaultMarks.revivedMarks(context), syncLocks(context), System.currentTimeMillis());

            List<Snapshot.Summary> retained = summaries;
            boolean same = snapshot.sameContentAs(previous);
            // None of these needs another: a restore point doesn't exist until the list below names it.
            List<Operation<Void>> writes = new ArrayList<>();
            writes.add(() -> {
                publishKeyring(false);
                return null;
            });
            writes.add(() -> {
                if (index.isChanged() || store.checksum(ObjectIndex.FILE_NAME, rootId).isEmpty()) {
                    if (store.changedMeanwhile(ObjectIndex.FILE_NAME, rootId)) index.addMissing(loadIndex());
                    index.save(store, rootId);
                }
                prefs().edit().remove(PREF_UPLOADING).apply();
                return null;
            });
            writes.add(() -> {
                if (!same) store.writeEncrypted(snapshot.fileName(), snapshotsId, snapshot.toJson());
                return null;
            });
            writes.add(() -> {
                uploadBackgrounds(VaultCrypto.getOrCreateDataKey(context), VaultCrypto.getKeyId(context));
                return null;
            });
            lanes(writes, writes.size(), Operation::run);
            lap("write");
            boolean crossed = false;
            if (same) {
                log("The newest restore point already holds all of this");
            } else {
                Snapshot.Summary summary = new Snapshot.Summary();
                summary.id = snapshot.id;
                summary.createdAt = snapshot.createdAt;
                summary.device = snapshot.device;
                summary.installId = snapshot.installId;
                summary.itemCount = snapshot.media.size();
                summary.totalBytes = index.totalBytes();
                if (store.changedMeanwhile(SNAPSHOT_INDEX, snapshotsId)) {
                    // Another device published while this one worked: its point stays on the list, and the
                    // next sync brings the two together.
                    crossed = true;
                    log("Another device backed up at the same time; the next sync joins the two");
                    summaries = readSnapshotIndex();
                }
                summaries.add(summary);
                retained = applyRetention(summaries, System.currentTimeMillis());
                writeSnapshotIndex(retained);
                lap("publish");
                log("New restore point: " + summary.itemCount + " items");
            }
            VaultMarks.confirmed(context);
            writeBaseline(snapshot.mediaFileNames());

            // Replacing what's on Drive was asked for; otherwise tidying is tidy()'s, when nobody waits.
            if (resolution == Resolution.UPLOAD) {
                stage(progress, "Tidying up");
                collectGarbage(index, snapshot.mediaFileNames(), retained);
            }
            failedItems += failed;
            matched(failed == 0 && !crossed);
            if (failed > 0) log("! " + failed + " items could not be uploaded this time");
            stage(progress, "Done");
            return snapshot;
        });
    }

    /**
     * Uploads what {@code plan} lists and {@code index} doesn't have, a few at a time, saving the
     * index as it goes and whenever it has to stop. Returns how many items couldn't be sent.
     */
    private int upload(Plan plan, ObjectIndex index, Progress progress) throws Exception {
        if (plan.toUpload.isEmpty()) return 0;
        SecretKey dataKey = VaultCrypto.getOrCreateDataKey(context);
        String keyId = VaultCrypto.getKeyId(context);
        File vaultDir = VaultMedia.vaultDir(context);
        Map<String, SecretEntity> byName = new HashMap<>();
        for (SecretEntity secret : db.secretDao().getAllSecretsDirect()) {
            if (secret.getFileName() != null) byName.put(secret.getFileName(), secret);
        }

        Meter meter = new Meter(progress, "Uploading", plan.toUpload.size(), plan.uploadBytes);
        AtomicInteger failed = new AtomicInteger();
        // [files since the last save, when it was]; guarded by index, like the index itself.
        long[] checkpoint = {0, System.currentTimeMillis()};
        long started = System.currentTimeMillis();
        boolean fresh = !prefs().getBoolean(PREF_UPLOADING, false);
        prefs().edit().putBoolean(PREF_UPLOADING, true).commit();
        try {
            lanes(plan.toUpload, LANES, name -> {
                meter.check();
                File local = new File(vaultDir, name);
                Meter.One one = meter.new One(local.length());
                boolean have;
                synchronized (index) {
                    have = index.contains(name);
                }
                if (have || !local.exists()) {
                    one.over();
                    return;
                }
                if (context.getCacheDir().getUsableSpace() < local.length() + SPARE_BYTES) {
                    throw new DriveStore.QuotaException("This phone's storage is full. Free some space and the backup will go on.");
                }
                File staged = stagingFile(name);
                try {
                    String sha256 = transcodeForUpload(local, staged, dataKey, keyId);
                    String driveId = store.putFile(staged, name, "application/octet-stream", objectsId, fresh, one);
                    synchronized (index) {
                        index.put(new ObjectIndex.Entry(name, driveId, staged.length(), sha256,
                                System.currentTimeMillis()));
                        checkpoint[0]++;
                    }
                    JUST_STORED.add(name);

                    SecretEntity secret = byName.get(name);
                    if (secret != null && secret.getContentHash() == null) {
                        secret.setContentHash(sha256);
                        db.secretDao().update(secret);
                    }
                } catch (com.google.api.client.http.HttpResponseException refused) {
                    if (refused.getStatusCode() >= 500 || refused.getStatusCode() == 429) throw refused;
                    failed.incrementAndGet(); // This one file; the others can still go.
                    SyncLog.failed(context, "Drive refused an item; going on", refused);
                } catch (IOException e) {
                    throw e; // The connection, Drive or a stop: keep what made it, the worker decides.
                } catch (Exception e) {
                    failed.incrementAndGet();
                    SyncLog.failed(context, "Could not upload an item; going on", e);
                } finally {
                    delete(staged);
                }
                one.over();

                synchronized (index) {
                    long now = System.currentTimeMillis();
                    if (checkpoint[0] >= CHECKPOINT_FILES || (checkpoint[0] > 0 && now - checkpoint[1] >= CHECKPOINT_MS)) {
                        index.save(store, rootId);
                        checkpoint[0] = 0;
                        checkpoint[1] = now;
                    }
                }
            });
        } catch (Exception stopped) {
            synchronized (index) {
                try {
                    if (index.isChanged()) index.save(store, rootId);
                } catch (IOException offline) {
                    SyncLog.failed(context, "Could not save the index before stopping", offline);
                }
            }
            throw stopped;
        }
        log("Uploaded " + (plan.toUpload.size() - failed.get()) + " items, "
                + GallerySettingsActivity.formatBytes(plan.uploadBytes) + ", in " + seconds(started));
        return failed.get();
    }

    /** Left free on this phone while a file is prepared. */
    private static final long SPARE_BYTES = 100L * 1024 * 1024;

    static String seconds(long since) {
        return String.format(Locale.US, "%.1f s", (System.currentTimeMillis() - since) / 1000.0);
    }

    /** The newest restore point, or null (none yet, or a damaged one). */
    private Snapshot newestRemote(List<Snapshot.Summary> summaries, VaultCrypto.KeyResolver resolver) throws IOException {
        if (summaries.isEmpty()) return null;
        String name = summaries.get(0).id + ".json";
        try {
            JSONObject document;
            try {
                document = store.readEncrypted(name, snapshotsId, resolver);
            } catch (IOException network) {
                throw network;
            } catch (Exception stale) {
                // The copy here may be from before another device gave the backup a new key.
                if (!store.forgetKept(name)) throw stale;
                document = store.readEncrypted(name, snapshotsId, resolver);
            }
            return document == null ? null : Snapshot.fromJson(document);
        } catch (IOException network) {
            // Not "there is none": going on would publish a restore point without what others stored.
            throw network;
        } catch (Exception e) {
            SyncLog.failed(context, "Couldn't open the newest restore point", e);
            return null;
        }
    }

    /**
     * Pull, then push, as git does: first what the backup holds that this device doesn't
     * (downloaded and added, nothing here removed or changed), then what this device holds
     * that the backup doesn't. Afterwards both hold everything. The backup opens with this
     * device's keys or the main vault lock; one under another lock asks for it in Settings.
     */
    public void pullThenPush(Progress progress) throws Exception {
        exclusive(progress, () -> {
            stage(progress, "Checking");
            look();
            if (unchanged()) {
                log("Nothing changed on either side");
                matched(true);
                stage(progress, "Up to date");
                return null;
            }
            fetchLists();
            adoptKeyFromKeyring(null);
            VaultCrypto.KeyResolver resolver = VaultCrypto.localResolver(context, null);
            Snapshot newest = newestRemote(readSnapshotIndex(), resolver);
            int failed = 0;
            if (newest != null) {
                newest.keepOut(LocalVaults.uuids(context), LocalVaults.keys(context));
                List<Snapshot.MediaRecord> missing = new ArrayList<>();
                Set<String> deletedHere = VaultMarks.removedMarks(context).keySet();
                for (Snapshot.MediaRecord record : newest.media) {
                    // Deleted here (not yet in the backup), or deleted elsewhere: never brought down.
                    if (deletedHere.contains(record.fileName) || newest.removed.containsKey(record.fileName)) continue;
                    if (!new File(VaultMedia.vaultDir(context), record.fileName).exists()) missing.add(record);
                }
                failed = download(missing, resolver, progress);
                newest.apply(context, db, false, syncLocks(context), VaultMarks.revivedMarks(context));
                writeBaseline(newest.mediaFileNames());
                lap("bring down");
            }
            backup(plan(), Resolution.MERGE, progress);
            if (failed > 0) {
                failedItems += failed;
                prefs().edit().remove(PREF_MATCHED).apply(); // Look again next time.
            }
            return null;
        });
    }

    /** Brings {@code missing} here, a few at a time. Returns how many failed. */
    private int download(List<Snapshot.MediaRecord> missing, VaultCrypto.KeyResolver resolver, Progress progress) throws Exception {
        if (missing.isEmpty()) return 0;
        ObjectIndex index = loadIndex();
        File vaultDir = VaultMedia.vaultDir(context);
        long bytesTotal = 0;
        for (Snapshot.MediaRecord record : missing) {
            ObjectIndex.Entry entry = index.get(record.fileName);
            if (entry != null) bytesTotal += entry.size;
        }
        Meter meter = new Meter(progress, "Downloading", missing.size(), bytesTotal);
        AtomicInteger failed = new AtomicInteger();
        long started = System.currentTimeMillis();
        lanes(missing, LANES, record -> {
            meter.check();
            ObjectIndex.Entry entry = index.get(record.fileName);
            Meter.One one = meter.new One(entry == null ? 0 : entry.size);
            if (entry == null) {
                failed.incrementAndGet();
                one.over();
                return;
            }
            File staged = stagingFile(record.fileName);
            try {
                store.downloadFile(entry.driveId, staged, one);
                String expected = record.sha256 != null ? record.sha256 : entry.sha256;
                transcodeForStorage(staged, new File(vaultDir, record.fileName), resolver, expected);
            } catch (com.google.api.client.http.HttpResponseException refused) {
                if (refused.getStatusCode() != 404) throw refused;
                failed.incrementAndGet(); // Gone from Drive; the others can still come.
                SyncLog.failed(context, "An item is no longer on Drive", refused);
            } catch (IOException network) {
                throw network;
            } catch (Exception e) {
                failed.incrementAndGet();
                SyncLog.failed(context, "Could not bring down an item", e);
            } finally {
                delete(staged);
            }
            one.over();
        });
        log("Brought down " + (missing.size() - failed.get()) + " of " + missing.size() + " items in " + seconds(started));
        return failed.get();
    }

    // ----------------------------------------------------------------- restore

    public List<Snapshot.Summary> listRestorePoints() throws Exception {
        return listRestorePoints(null);
    }

    /**
     * The restore points. A backup made by another installation (a reinstall, the desktop) is
     * unlocked first with {@code password}, or the main vault lock when that is null.
     *
     * @throws VaultCrypto.WrongPasswordException carrying {@link VaultCrypto#describeKeyring}
     */
    public List<Snapshot.Summary> listRestorePoints(String password) throws Exception {
        return exclusive(null, () -> {
            look();
            adoptKeyFromKeyring(password);
            return readSnapshotIndex();
        });
    }

    /**
     * Applies a restore point. Only objects genuinely absent locally are downloaded, so
     * restoring onto the same phone after a crash pulls almost nothing. Each download is
     * checked against the content hash recorded when it was uploaded.
     *
     * @param lockValue a vault lock or the backup password; opens the keyring
     */
    public void restore(String snapshotId, boolean replaceLocal, String lockValue,
                        Progress progress) throws Exception {
        exclusive(progress, () -> {
            look();

            stage(progress, "Unlocking backup");
            adoptKeyFromKeyring(lockValue == null || lockValue.isEmpty() ? null : lockValue);

            stage(progress, "Reading restore point");
            VaultCrypto.KeyResolver resolver = VaultCrypto.localResolver(context, lockValue);
            JSONObject document = store.readOnce(snapshotId + ".json", snapshotsId, resolver);
            if (document == null) throw new IOException("That restore point is no longer on Drive");
            Snapshot snapshot = Snapshot.fromJson(document);
            Set<String> local = LocalVaults.uuids(context);
            snapshot.keepOut(java.util.Collections.<String>emptySet(), LocalVaults.keys(context));

            File vaultDir = VaultMedia.vaultDir(context);
            List<Snapshot.MediaRecord> missing = new ArrayList<>();
            for (Snapshot.MediaRecord record : snapshot.media) {
                if (!new File(vaultDir, record.fileName).exists()) missing.add(record);
            }
            int failed;
            try {
                failed = download(missing, resolver, progress);
            } catch (InterruptedIOException e) {
                if (progress != null && progress.isStopped()) {
                    throw new java.util.concurrent.CancellationException("Restore cancelled");
                }
                throw e;
            }

            stage(progress, "Updating your vaults");
            // Picked by hand: what it brings back is wanted again, here and everywhere.
            Map<String, Long> marked = VaultMarks.removedMarks(context);
            for (Snapshot.MediaRecord record : missing) {
                if (!local.contains(record.vaultUuid) && new File(vaultDir, record.fileName).exists()) VaultMarks.revived(context, record.fileName);
            }
            for (Snapshot.AlbumRecord a : snapshot.albums) {
                if (!local.contains(a.vaultUuid) && marked.containsKey("album:" + a.uuid)) VaultMarks.revived(context, "album:" + a.uuid);
            }
            for (Snapshot.VaultRecord v : snapshot.vaults) {
                if (!local.contains(v.uuid) && marked.containsKey("vault:" + v.uuid)) VaultMarks.revived(context, "vault:" + v.uuid);
            }
            snapshot.apply(context, db, replaceLocal, false, VaultMarks.revivedMarks(context));
            ThumbnailStore.get(context).clearAll();
            writeBaseline(snapshot.mediaFileNames());
            if (failed > 0) {
                throw new IOException(failed + " of " + snapshot.media.size()
                        + " items could not be restored. Everything else is back.");
            }
            stage(progress, "Done");
            return null;
        });
    }

    /** Empties the store so the next backup rewrites everything in the current format. */
    public void discardStore(Progress progress) throws Exception {
        exclusive(progress, () -> {
            look();
            stage(progress, "Clearing the old backup");
            for (com.google.api.services.drive.model.File file : store.listChildren(objectsId)) {
                store.deleteFile(file.getId());
            }
            for (com.google.api.services.drive.model.File file : store.listChildren(snapshotsId)) {
                store.deleteFile(file.getId());
            }
            String indexId = store.findFile(ObjectIndex.FILE_NAME, rootId);
            if (indexId != null) store.deleteFile(indexId);

            clearBaseline(context);
            publishKeyring(true);
            VaultCrypto.markLegacyPayloadsCleared(context, true);
            return null;
        });
    }

    // ------------------------------------------------------------- legacy re-key

    /**
     * Objects that may still be in the pre-key-hierarchy format: ones inherited from an older
     * backup carry no content hash, everything this build uploads does.
     */
    public List<String> legacyCandidates() throws Exception {
        look();
        List<String> candidates = new ArrayList<>();
        for (ObjectIndex.Entry entry : loadIndex().all()) {
            if (entry.sha256 == null) candidates.add(entry.name);
        }
        return candidates;
    }

    /**
     * Rewrites objects still encrypted with a lock value so they use the vault data key.
     * Streamed end to end: no plaintext copy is written. Safe to interrupt.
     *
     * @param legacyPassword the lock value those objects were written with
     */
    public void rekeyLegacyObjects(String legacyPassword, Progress progress) throws Exception {
        exclusive(progress, () -> {
            look();
            ObjectIndex index = loadIndex();
            SecretKey dataKey = VaultCrypto.getOrCreateDataKey(context);
            String keyId = VaultCrypto.getKeyId(context);
            VaultCrypto.KeyResolver resolver = VaultCrypto.localResolver(context, legacyPassword);

            List<ObjectIndex.Entry> candidates = new ArrayList<>();
            for (ObjectIndex.Entry entry : index.all()) {
                if (entry.sha256 == null) candidates.add(entry);
            }

            int total = candidates.size();
            int done = 0;
            for (ObjectIndex.Entry entry : candidates) {
                stage(progress, "Updating " + (done + 1) + " of " + total);
                File downloaded = stagingFile("rk_" + entry.name);
                File rewritten = stagingFile("rw_" + entry.name);
                try {
                    store.downloadFile(entry.driveId, downloaded);
                    MessageDigest digest = MessageDigest.getInstance("SHA-256");
                    boolean legacy;
                    try (PushbackInputStream in = new PushbackInputStream(new FileInputStream(downloaded), 3)) {
                        VaultCrypto.Header header = VaultCrypto.readHeader(in);
                        legacy = header.isLegacy();
                        try (InputStream plain = new DigestInputStream(
                                VaultCrypto.openDecrypted(in, header, resolver), digest)) {
                            if (legacy) {
                                try (OutputStream out = new FileOutputStream(rewritten)) {
                                    VaultCrypto.encrypt(plain, out, dataKey, keyId);
                                }
                            } else {
                                // Already current: read it through once so the digest covers
                                // it, and it is never reconsidered.
                                byte[] buffer = new byte[64 * 1024];
                                while (plain.read(buffer) != -1) {
                                    // The digest updates as a side effect of reading.
                                }
                            }
                        }
                    }
                    String hash = VaultCrypto.bytesToHex(digest.digest());
                    if (legacy) {
                        String driveId = store.putFile(rewritten, entry.name, "application/octet-stream", objectsId);
                        index.put(new ObjectIndex.Entry(entry.name, driveId, rewritten.length(), hash,
                                System.currentTimeMillis()));
                    } else {
                        index.put(new ObjectIndex.Entry(entry.name, entry.driveId, entry.size, hash,
                                entry.uploadedAt));
                    }
                } catch (VaultCrypto.WrongPasswordException e) {
                    throw e;
                } catch (Exception e) {
                    SyncLog.failed(context, "Could not re-key an item", e);
                } finally {
                    delete(downloaded);
                    delete(rewritten);
                }
                done++;
                item(progress, done, total, done, total);
            }

            stage(progress, "Saving index");
            index.save(store, rootId);
            publishKeyring(false);

            boolean remaining = false;
            for (ObjectIndex.Entry entry : index.all()) {
                if (entry.sha256 == null) {
                    remaining = true;
                    break;
                }
            }
            if (!remaining) VaultCrypto.markLegacyPayloadsCleared(context, true);
            stage(progress, "Done");
            return null;
        });
    }

    // ------------------------------------------------------------- retention/GC

    /**
     * Which restore points survive.
     *
     * Kept: anything pinned; the {@link #KEEP_RECENT} newest of each installation; and the
     * newest of each calendar day for {@link #KEEP_DAILY_FOR_MS}. The old rule kept the five
     * newest per phone model, and with auto-backup after every import five runs could happen
     * in minutes — an accidental delete aged out before anyone noticed.
     */
    static List<Snapshot.Summary> applyRetention(List<Snapshot.Summary> all, long now) {
        Map<String, List<Snapshot.Summary>> byInstall = new LinkedHashMap<>();
        for (Snapshot.Summary summary : all) {
            String key = summary.installId != null ? summary.installId
                    : summary.device != null ? summary.device : "unknown";
            List<Snapshot.Summary> bucket = byInstall.get(key);
            if (bucket == null) {
                bucket = new ArrayList<>();
                byInstall.put(key, bucket);
            }
            bucket.add(summary);
        }

        SimpleDateFormat day = new SimpleDateFormat("yyyyMMdd", Locale.US);
        List<Snapshot.Summary> retained = new ArrayList<>();
        for (List<Snapshot.Summary> bucket : byInstall.values()) {
            bucket.sort((a, b) -> Long.compare(b.createdAt, a.createdAt));
            Set<String> daysKept = new HashSet<>();
            for (int i = 0; i < bucket.size(); i++) {
                Snapshot.Summary summary = bucket.get(i);
                String dayKey = day.format(new Date(summary.createdAt));
                boolean recent = i < KEEP_RECENT;
                boolean daily = now - summary.createdAt < KEEP_DAILY_FOR_MS && daysKept.add(dayKey);
                if (summary.pinned || recent || daily) retained.add(summary);
            }
        }
        retained.sort((a, b) -> Long.compare(b.createdAt, a.createdAt));
        return retained;
    }

    static boolean tidyIsDue(Context context) {
        return System.currentTimeMillis() - SecurityHelper.getAppPrefs(context).getLong(PREF_LAST_TIDY, 0) >= TimeUnit.DAYS.toMillis(1);
    }

    /** Once a day, some time after a sync: what no restore point needs goes. It reads all of them, so nobody waits for it. */
    void tidy() throws Exception {
        exclusive(null, () -> {
            look();
            if (hasBaseline(context) && VaultCrypto.getKeyId(context).equals(VaultCrypto.keyIdOf(store.readPlain(VaultCrypto.KEYRING_FILE, rootId)))) {
                boolean matched = unchanged();
                List<Snapshot.Summary> points = readSnapshotIndex();
                Snapshot newest = newestRemote(points, VaultCrypto.localResolver(context, null));
                if (newest != null) collectGarbage(loadIndex(), newest.mediaFileNames(), points);
                if (matched) prefs().edit().putString(PREF_MATCHED, state()).apply(); // The lists changed, not what they say of us.
            }
            return null;
        });
    }

    /**
     * Deletes objects no retained restore point names. {@code newest}: what the newest one names;
     * the others are only read when something isn't in it. If any of them cannot be read, nothing
     * is deleted at all.
     */
    private void collectGarbage(ObjectIndex index, Set<String> newest, List<Snapshot.Summary> retained) {
        long now = System.currentTimeMillis();
        Set<String> orphans = ConcurrentHashMap.newKeySet();
        for (ObjectIndex.Entry entry : index.all()) {
            if (newest.contains(entry.name)) continue;
            if (entry.uploadedAt > 0 && now - entry.uploadedAt < ORPHAN_GRACE_MS) continue;
            orphans.add(entry.name);
        }
        VaultCrypto.KeyResolver resolver = VaultCrypto.localResolver(context, null);
        Set<String> kept = new HashSet<>();
        for (Snapshot.Summary summary : retained) kept.add(summary.id + ".json");
        try {
            // One listing instead of looking each up. Every file that stays counts, on the list or not:
            // another device may be about to name one it just wrote.
            List<com.google.api.services.drive.model.File> files = new ArrayList<>();
            for (com.google.api.services.drive.model.File file : store.listChildren(snapshotsId)) {
                if (!DriveStore.isRestorePoint(file.getName())) continue;
                if (kept.contains(file.getName()) || !dropAgedOut(file, now)) files.add(file);
            }
            if (!orphans.isEmpty()) {
                lanes(files, LANES, file -> orphans.removeAll(
                        Snapshot.fromJson(store.readListed(file, resolver)).mediaFileNames()));
            }
        } catch (Exception e) {
            SyncLog.failed(context, "Could not read every restore point; nothing tidied", e);
            return;
        }
        int dropped = 0;
        for (String name : orphans) {
            ObjectIndex.Entry entry = index.get(name);
            try {
                if (entry != null) store.deleteFile(entry.driveId);
                index.remove(name);
                JUST_STORED.remove(name);
                dropped++;
            } catch (Exception e) {
                SyncLog.failed(context, "Could not remove an unused object", e);
            }
        }
        if (dropped > 0) {
            try {
                index.save(store, rootId);
            } catch (Exception e) {
                SyncLog.failed(context, "Could not save the index after tidying", e);
                return;
            }
            log("Tidied " + dropped + " unused objects");
        }
        prefs().edit().putLong(PREF_LAST_TIDY, now).apply();
    }

    /** A restore point the list no longer names: deleted, unless it's too new to tell. True when it's gone. */
    private boolean dropAgedOut(com.google.api.services.drive.model.File file, long now) {
        if (file.getCreatedTime() == null || now - file.getCreatedTime().getValue() < ORPHAN_GRACE_MS) return false;
        try {
            store.deleteFile(file.getId());
            return true;
        } catch (Exception e) {
            SyncLog.failed(context, "Could not remove an old restore point", e);
            return false;
        }
    }

    // -------------------------------------------------------------- snapshot index

    private List<Snapshot.Summary> readSnapshotIndex() throws Exception {
        return summaries(store.readEncrypted(SNAPSHOT_INDEX, snapshotsId, VaultCrypto.localResolver(context, null)));
    }

    /** Newest first. */
    private static List<Snapshot.Summary> summaries(JSONObject document) {
        List<Snapshot.Summary> summaries = new ArrayList<>();
        if (document == null) return summaries;

        JSONArray array = document.optJSONArray("snapshots");
        if (array == null) return summaries;
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null || item.isNull("id")) continue;
            Snapshot.Summary summary = new Snapshot.Summary();
            summary.id = item.optString("id");
            summary.createdAt = item.optLong("createdAt", 0);
            summary.device = item.isNull("device") ? null : item.optString("device", null);
            summary.installId = item.isNull("installId") ? null : item.optString("installId", null);
            summary.itemCount = item.optInt("itemCount", 0);
            summary.totalBytes = item.optLong("totalBytes", 0);
            summary.pinned = item.optBoolean("pinned", false);
            summaries.add(summary);
        }
        summaries.sort(Comparator.comparingLong((Snapshot.Summary s) -> s.createdAt).reversed());
        return summaries;
    }

    private void writeSnapshotIndex(List<Snapshot.Summary> summaries) throws Exception {
        JSONObject document = new JSONObject();
        document.put("formatVersion", Snapshot.FORMAT_VERSION);
        JSONArray array = new JSONArray();
        for (Snapshot.Summary summary : summaries) {
            JSONObject item = new JSONObject();
            item.put("id", summary.id);
            item.put("createdAt", summary.createdAt);
            item.put("device", summary.device == null ? JSONObject.NULL : summary.device);
            item.put("installId", summary.installId == null ? JSONObject.NULL : summary.installId);
            item.put("itemCount", summary.itemCount);
            item.put("totalBytes", summary.totalBytes);
            item.put("pinned", summary.pinned);
            array.put(item);
        }
        document.put("snapshots", array);
        store.writeEncrypted(SNAPSHOT_INDEX, snapshotsId, document);
    }

    public void setPinned(String snapshotId, boolean pinned) throws Exception {
        exclusive(null, () -> {
            look();
            List<Snapshot.Summary> summaries = readSnapshotIndex();
            for (Snapshot.Summary summary : summaries) {
                if (summary.id.equals(snapshotId)) summary.pinned = pinned;
            }
            writeSnapshotIndex(summaries);
            return null;
        });
    }

    // -------------------------------------------------------------------- keyring

    /** The main vault's lock: the first thing tried on a backup's keyring. */
    private String mainLock() {
        VaultEntity main = db.vaultDao().getMainVault();
        return main == null ? null : main.getLockValue();
    }

    /**
     * Re-publishes the keyring. This is all a lock or backup-password change has to touch.
     * Skipped when the store belongs to another installation's key, which only a restore may
     * adopt.
     */
    public void republishKeyring() throws Exception {
        exclusive(null, () -> {
            look();
            JSONObject existing = store.readPlain(VaultCrypto.KEYRING_FILE, rootId);
            String theirs = VaultCrypto.keyIdOf(existing);
            if (theirs != null && !theirs.equals(VaultCrypto.getKeyId(context))) {
                log("! Drive holds another installation's key; not overwriting it");
                return null;
            }
            publishKeyring(false);
            return null;
        });
    }

    private List<VaultEntity> syncedVaults() {
        List<VaultEntity> vaults = db.vaultDao().getAllVaultsDirect();
        Set<String> local = LocalVaults.uuids(context);
        vaults.removeIf(v -> local.contains(v.getUuid()));
        return vaults;
    }

    /** Unless {@code always}, only when a lock changed or someone else wrote it: wrapping the key is slow on purpose. */
    private void publishKeyring(boolean always) throws Exception {
        List<VaultEntity> vaults = syncedVaults();
        String locks = VaultCrypto.keyringState(context, vaults);
        if (!always && hash(locks).equals(prefs().getString(PREF_KEYRING, null))) return;
        store.writePlain(VaultCrypto.KEYRING_FILE, rootId, VaultCrypto.buildKeyring(context, vaults));
        prefs().edit().putString(PREF_KEYRING, hash(locks)).apply();
    }

    /**
     * Unwraps the store's data key and adopts it locally. {@code password}: a lock or the backup
     * lock; null tries the main vault lock. A wrong one throws, saying what does open it.
     * False when the store has no keyring yet.
     */
    private boolean adoptKeyFromKeyring(String password) throws Exception {
        JSONObject keyring = store.readPlain(VaultCrypto.KEYRING_FILE, rootId);
        if (keyring == null) return false; // Pre-keyring store: payloads are legacy, handled by the resolver.

        String keyId = VaultCrypto.keyIdOf(keyring);
        if (keyId == null || keyId.equals(VaultCrypto.getKeyId(context))) return true;

        String tried = password != null ? password : mainLock();
        SecretKey dataKey;
        try {
            dataKey = VaultCrypto.unwrapDataKey(keyring, tried == null ? "" : tried);
        } catch (VaultCrypto.WrongPasswordException e) {
            throw new VaultCrypto.WrongPasswordException(VaultCrypto.describeKeyring(keyring));
        }
        VaultCrypto.adoptDataKey(context, dataKey, keyId);
        return true;
    }

    // -------------------------------------------------------------- backgrounds

    /** Wallpaper files of the vaults that sync (their folder's name says whose), in a stable order. */
    private List<File> wallpapers() {
        List<File> out = new ArrayList<>();
        Set<String> skip = new HashSet<>();
        Set<String> local = LocalVaults.uuids(context);
        for (VaultEntity v : db.vaultDao().getAllVaultsDirect()) if (local.contains(v.getUuid())) skip.add("bg_vault_" + v.getId());
        File[] dirs = context.getFilesDir().listFiles();
        if (dirs == null) return out;
        for (File dir : dirs) {
            if (!dir.isDirectory() || !dir.getName().startsWith("bg_") || skip.contains(dir.getName())) continue;
            File[] files = dir.listFiles();
            if (files != null) for (File file : files) if (file.isFile()) out.add(file);
        }
        java.util.Collections.sort(out);
        return out;
    }

    /** Wallpapers, including video ones. Uploaded once per file name, remembered here. */
    private void uploadBackgrounds(SecretKey dataKey, String keyId) throws IOException {
        List<File> files = wallpapers();
        if (files.isEmpty()) return;
        String backgroundsId = store.folder(DriveStore.FOLDER_BACKGROUNDS, rootId);
        Set<String> sent = new HashSet<>(prefs().getStringSet(PREF_WALLPAPERS, java.util.Collections.<String>emptySet()));
        for (File file : files) {
            String mark = backgroundsId + "/" + file.getParentFile().getName() + "/" + file.getName();
            if (sent.contains(mark)) continue;
            File staged = stagingFile("bg_" + file.getName());
            try {
                String remoteDirId = store.folder(file.getParentFile().getName(), backgroundsId);
                if (store.findFile(file.getName(), remoteDirId) == null) {
                    try (FileInputStream in = new FileInputStream(file);
                         FileOutputStream out = new FileOutputStream(staged)) {
                        VaultCrypto.encrypt(in, out, dataKey, keyId);
                    }
                    store.putFile(staged, file.getName(), "application/octet-stream", remoteDirId);
                }
                sent.add(mark);
                prefs().edit().putStringSet(PREF_WALLPAPERS, new HashSet<>(sent)).apply();
            } catch (DriveStore.AuthException | DriveStore.QuotaException fatal) {
                throw fatal;
            } catch (Exception e) {
                SyncLog.failed(context, "Could not upload a wallpaper", e);
            } finally {
                delete(staged);
            }
        }
    }

    // ------------------------------------------------------------------ baseline

    /** Absent on a device that has never synced; that is what triggers the choice screen. */
    private static boolean hasBaseline(Context context) {
        return new File(context.getFilesDir(), BASELINE_FILE).exists();
    }

    private void writeBaseline(Set<String> fileNames) {
        try {
            JSONObject document = new JSONObject();
            document.put("savedAt", System.currentTimeMillis());
            document.put("files", new JSONArray(new ArrayList<>(fileNames)));
            try (FileOutputStream out = new FileOutputStream(new File(context.getFilesDir(), BASELINE_FILE))) {
                out.write(document.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            Log.w(TAG, "Could not save the sync baseline", e);
        }
    }

    public static void clearBaseline(Context context) {
        File baseline = new File(context.getFilesDir(), BASELINE_FILE);
        if (baseline.exists() && !baseline.delete()) Log.w(TAG, "Could not clear the sync baseline");
        DriveStore.forgetKept(context);
        JUST_STORED.clear();
        SecurityHelper.getAppPrefs(context).edit().remove(PREF_MATCHED).remove(PREF_KEYRING).remove(PREF_WALLPAPERS)
                .remove(DriveStore.PREF_FOLDERS).apply();
    }

    // ------------------------------------------------------------------- crypto

    /** Vault file to upload payload, hashing the plaintext on the way through. */
    private String transcodeForUpload(File vaultFile, File staged, SecretKey dataKey, String keyId)
            throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new DigestInputStream(VaultCrypto.openRead(context, vaultFile), digest);
             FileOutputStream out = new FileOutputStream(staged)) {
            VaultCrypto.encrypt(in, out, dataKey, keyId);
        }
        return VaultCrypto.bytesToHex(digest.digest());
    }

    /**
     * Downloaded payload into a device-encrypted vault file. When the upload recorded a hash,
     * a mismatch aborts the write, so a corrupted object never becomes a vault file.
     */
    private void transcodeForStorage(File staged, File target, VaultCrypto.KeyResolver resolver,
                                     String expectedSha256) throws Exception {
        VaultCrypto.write(context, target, out -> {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (FileInputStream in = new FileInputStream(staged)) {
                VaultCrypto.decrypt(in, new DigestOutputStream(out, digest), resolver);
            }
            String actual = VaultCrypto.bytesToHex(digest.digest());
            if (expectedSha256 != null && !expectedSha256.equals(actual)) {
                throw new java.security.GeneralSecurityException(
                        "Downloaded " + target.getName() + " does not match its recorded hash");
            }
        });
    }

    // ------------------------------------------------------------------ plumbing

    private ObjectIndex loadIndex() throws Exception {
        return ObjectIndex.load(store, rootId, objectsId, VaultCrypto.localResolver(context, null));
    }

    private File stagingFile(String name) throws IOException {
        File dir = new File(context.getCacheDir(), "cloudstage");
        if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("Could not create staging area");
        File file = new File(dir, name);
        delete(file);
        return file;
    }

    private static void delete(File file) {
        if (file != null && file.exists() && !file.delete()) file.deleteOnExit();
    }

    public static void clearStaging(Context context) {
        if (!RUN.tryLock()) return; // Another run's files: it clears them itself.
        try {
            File[] files = new File(context.getCacheDir(), "cloudstage").listFiles();
            if (files != null) for (File file : files) delete(file);
        } finally {
            RUN.unlock();
        }
    }

    private static void stage(Progress progress, String message) {
        if (progress != null) progress.onStage(message);
    }

    private static void item(Progress progress, int done, int total, long bytesDone, long bytesTotal) {
        if (progress != null) progress.onItem(done, total, bytesDone, bytesTotal);
    }
}
