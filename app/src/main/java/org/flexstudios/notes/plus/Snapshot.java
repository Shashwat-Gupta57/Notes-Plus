package org.flexstudios.notes.plus;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * One restore point: the complete description of a vault at a moment in time, referencing
 * media by object name rather than containing any bytes.
 *
 * A few thousand items is roughly a megabyte of JSON, so keeping ten restore points costs
 * about ten megabytes on top of the shared object store. That is what makes "multiple
 * backups" affordable, and it is what turns an accidental delete into something recoverable
 * rather than permanent.
 *
 * The same document is the manifest of a Drive restore point and the {@code snapshot.json}
 * inside a local .bak, and {@link #apply} is the one place either is written back into the
 * database.
 *
 * Every field is read through {@code isNull}/{@code optX}. The old manifest code used
 * {@code getString}, and because {@code JSONObject.put} silently drops a null value, a single
 * item with no resolvable {@code originalPath} threw and rolled back the entire restore.
 */
public class Snapshot {

    private static final String TAG = "Snapshot";
    public static final int FORMAT_VERSION = 3;
    /** How long a deletion is remembered: longer than restore points are kept (30 days). */
    static final long REMOVED_KEEP_MS = 60L * 24 * 60 * 60 * 1000;

    private static final String PREF_INSTALL_ID = "install_id";

    public String id;
    public long createdAt;
    /** Human label, e.g. "Google Pixel 8". Display only: two phones can share it. */
    public String device;
    /** Stable per installation; what retention groups restore points by. */
    public String installId;
    public final List<VaultRecord> vaults = new ArrayList<>();
    public final List<AlbumRecord> albums = new ArrayList<>();
    public final List<MediaRecord> media = new ArrayList<>();
    public JSONObject lockSettings = new JSONObject();
    /**
     * What was deleted, and when: item file names, and "album:" / "vault:" + uuid. Merging never
     * brings these back, and a device that still has one deletes it at its next pull.
     */
    public final Map<String, Long> removed = new HashMap<>();

    public static class VaultRecord {
        public String uuid, name, lockType, lockValue, bgType, bgValue;
        public boolean isMain;
        public int sortOrder;
        /** When this lock was set (0: before 19.9); with lock sync on, the newest wins. */
        public long lockAt;
    }

    public static class AlbumRecord {
        public String uuid, name, vaultUuid, coverFileName;
    }

    public static class MediaRecord {
        public String fileName, vaultUuid, albumUuid, originalPath, sha256;
        public boolean isVideo, isFavourite;
        public long dateTaken, dateAdded;
        /** When {@code dateTaken} was changed by hand (0: never); the newest change wins. */
        public long dateAt;
    }

    /** Lightweight row for the restore-point list, so the UI never parses a full manifest. */
    public static class Summary {
        public String id;
        public long createdAt;
        public String device;
        public String installId;
        public int itemCount;
        public long totalBytes;
        public boolean pinned;

        public String displayName() {
            return new SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault())
                    .format(new Date(createdAt));
        }
    }

    public static String newId() {
        String stamp = new SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).format(new Date());
        return stamp + "-" + Integer.toHexString((int) (Math.random() * 0xFFFF));
    }

    public String fileName() {
        return id + ".json";
    }

    /** Identity of this installation, created once. A reinstall is a new installation. */
    public static String installId(Context context) {
        SharedPreferences prefs = SecurityHelper.getAppPrefs(context);
        String id = prefs.getString(PREF_INSTALL_ID, null);
        if (id == null) {
            id = java.util.UUID.randomUUID().toString();
            prefs.edit().putString(PREF_INSTALL_ID, id).apply();
        }
        return id;
    }

    public Set<String> mediaFileNames() {
        Set<String> names = new HashSet<>();
        for (MediaRecord record : media) names.add(record.fileName);
        return names;
    }

    /**
     * Add-only: takes in everything {@code older} describes that this one doesn't, as long as
     * its bytes are stored. A backup from a device holding fewer items (a new laptop with one
     * photo) then never shrinks the backup made by the others (a phone with twenty).
     * The older one's main vault is this one's main vault: its items land there.
     */
    public void mergeFrom(Snapshot older, Set<String> stored) {
        Set<String> vaultIds = new HashSet<>(), albumIds = new HashSet<>(), files = new HashSet<>();
        String main = null;
        for (VaultRecord v : vaults) {
            vaultIds.add(v.uuid);
            if (v.isMain) main = v.uuid;
        }
        Map<String, String> sameVault = new HashMap<>();
        for (VaultRecord v : older.vaults) {
            if (v.uuid == null || vaultIds.contains(v.uuid)) continue;
            if (v.isMain && main != null) {
                sameVault.put(v.uuid, main);
                continue;
            }
            vaults.add(v);
            vaultIds.add(v.uuid);
            if (v.isMain) main = v.uuid;
        }
        for (AlbumRecord a : albums) albumIds.add(a.uuid);
        for (AlbumRecord a : older.albums) {
            if (a.uuid == null || albumIds.contains(a.uuid)) continue;
            if (sameVault.containsKey(a.vaultUuid)) a.vaultUuid = sameVault.get(a.vaultUuid);
            albums.add(a);
            albumIds.add(a.uuid);
        }
        for (MediaRecord m : media) files.add(m.fileName);
        for (MediaRecord m : older.media) {
            if (m.fileName == null || files.contains(m.fileName) || (stored != null && !stored.contains(m.fileName))) continue;
            if (sameVault.containsKey(m.vaultUuid)) m.vaultUuid = sameVault.get(m.vaultUuid);
            media.add(m);
            files.add(m.fileName);
        }
    }

    /**
     * Makes this (just captured) restore point the next one after {@code previous}: its
     * deletions plus this device's {@code marks}, less what this device {@code revived}; then
     * everything else it holds ({@link #mergeFrom}); then the locks: the backup's stay unless
     * {@code syncLocks} is on and this device's are newer. The desktop's Snapshot.settle and the
     * web's vault-sync.js do the same (SnapshotSettleTest).
     */
    public void settle(Snapshot previous, Set<String> stored, Map<String, Long> marks,
                       Set<String> revived, boolean syncLocks, long now) {
        if (previous != null) {
            for (Map.Entry<String, Long> e : previous.removed.entrySet()) mergeRemoved(e.getKey(), e.getValue());
        }
        for (Map.Entry<String, Long> e : marks.entrySet()) mergeRemoved(e.getKey(), e.getValue());
        for (String k : revived) removed.remove(k);
        for (java.util.Iterator<Long> it = removed.values().iterator(); it.hasNext(); ) {
            if (it.next() < now - REMOVED_KEEP_MS) it.remove();
        }
        if (previous != null) {
            Map<String, VaultRecord> before = new HashMap<>();
            for (VaultRecord v : previous.vaults) if (v.uuid != null) before.put(v.uuid, v);
            for (VaultRecord v : vaults) {
                VaultRecord p = before.get(v.uuid);
                if (p == null || p.lockType == null || p.lockValue == null) continue;
                if (!syncLocks || p.lockAt > v.lockAt) {
                    v.lockType = p.lockType;
                    v.lockValue = p.lockValue;
                    v.lockAt = p.lockAt;
                }
            }
            Map<String, MediaRecord> dated = new HashMap<>();
            for (MediaRecord m : previous.media) if (m.dateAt > 0) dated.put(m.fileName, m);
            for (MediaRecord m : media) {
                MediaRecord p = dated.get(m.fileName);
                if (p == null || p.dateAt <= m.dateAt) continue;
                m.dateTaken = p.dateTaken;
                m.dateAt = p.dateAt;
            }
            mergeFrom(previous, stored);
        }
        for (java.util.Iterator<MediaRecord> it = media.iterator(); it.hasNext(); ) {
            if (removed.containsKey(it.next().fileName)) it.remove();
        }
        for (java.util.Iterator<AlbumRecord> it = albums.iterator(); it.hasNext(); ) {
            if (removed.containsKey("album:" + it.next().uuid)) it.remove();
        }
        for (java.util.Iterator<VaultRecord> it = vaults.iterator(); it.hasNext(); ) {
            VaultRecord v = it.next();
            if (!v.isMain && removed.containsKey("vault:" + v.uuid)) it.remove();
        }
    }

    private void mergeRemoved(String key, Long at) {
        Long had = removed.get(key);
        if (had == null || at > had) removed.put(key, at);
    }

    /**
     * Vaults kept only on this device ({@link LocalVaults}): what this point says of {@code vaults} is
     * left out, and nothing in {@code keys} (what those vaults hold here) counts as deleted.
     */
    public void keepOut(Set<String> vaultUuids, Set<String> keys) {
        vaults.removeIf(v -> !v.isMain && vaultUuids.contains(v.uuid));
        albums.removeIf(a -> vaultUuids.contains(a.vaultUuid));
        media.removeIf(m -> vaultUuids.contains(m.vaultUuid));
        removed.keySet().removeAll(keys);
    }

    // ------------------------------------------------------------------ capture

    /**
     * Builds a snapshot describing the database as it stands right now.
     *
     * @param stored when non-null, only media whose bytes are in this set is listed. A restore
     *               point must never name an object that failed to upload; it would look
     *               complete and silently restore less.
     */
    public static Snapshot capture(Context context, AppDatabase db, Set<String> stored) {
        Snapshot snapshot = new Snapshot();
        snapshot.id = newId();
        snapshot.createdAt = System.currentTimeMillis();
        snapshot.device = Build.MANUFACTURER + " " + Build.MODEL;
        snapshot.installId = installId(context);

        for (VaultEntity vault : db.vaultDao().getAllVaultsDirect()) {
            VaultRecord record = new VaultRecord();
            record.uuid = vault.getUuid();
            record.name = vault.getName();
            record.lockType = vault.getLockType();
            record.lockValue = vault.getLockValue();
            record.isMain = vault.isMain();
            record.sortOrder = vault.getSortOrder();
            record.lockAt = vault.getLockChangedAt();
            record.bgType = vault.getBgType();
            record.bgValue = vault.getBgValue();
            snapshot.vaults.add(record);
        }

        java.util.Map<Integer, String> vaultUuidById = new java.util.HashMap<>();
        for (VaultEntity vault : db.vaultDao().getAllVaultsDirect()) {
            vaultUuidById.put(vault.getId(), vault.getUuid());
        }
        java.util.Map<Integer, String> albumUuidById = new java.util.HashMap<>();
        for (AlbumEntity album : db.albumDao().getAllAlbumsDirect()) {
            albumUuidById.put(album.getId(), album.getUuid());
            AlbumRecord record = new AlbumRecord();
            record.uuid = album.getUuid();
            record.name = album.getName();
            record.vaultUuid = vaultUuidById.get(album.getVaultId());
            record.coverFileName = album.getCoverFileName();
            snapshot.albums.add(record);
        }

        for (SecretEntity secret : db.secretDao().getAllSecretsDirect()) {
            if (secret.getFileName() == null) continue;
            if (stored != null && !stored.contains(secret.getFileName())) continue;
            MediaRecord record = new MediaRecord();
            record.fileName = secret.getFileName();
            record.vaultUuid = vaultUuidById.get(secret.getVaultId());
            record.albumUuid = secret.getAlbumId() == null
                    ? null : albumUuidById.get(secret.getAlbumId());
            record.isVideo = secret.isVideo();
            record.isFavourite = secret.isFavourite();
            record.dateTaken = secret.getDateTaken();
            record.dateAt = secret.getDateEditedAt();
            record.dateAdded = secret.getDateAdded();
            record.originalPath = secret.getOriginalPath();
            record.sha256 = secret.getContentHash();
            snapshot.media.add(record);
        }

        SharedPreferences prefs = SecurityHelper.getAppPrefs(context);
        try {
            snapshot.lockSettings.put("auto_lock_time", SecurityHelper.getAutoLockDelay(context));
            snapshot.lockSettings.put("lock_bg_type",
                    prefs.getString(SecurityHelper.KEY_LOCK_BG_TYPE, "DEFAULT"));
            snapshot.lockSettings.put("lock_bg_value",
                    orNull(prefs.getString(SecurityHelper.KEY_LOCK_BG_VALUE, null)));
            snapshot.lockSettings.put("lock_bg_blur",
                    prefs.getBoolean(SecurityHelper.KEY_LOCK_BG_BLUR, false));
            snapshot.lockSettings.put("lock_bg_dim",
                    prefs.getBoolean(SecurityHelper.KEY_LOCK_BG_DIM, false));
        } catch (Exception e) {
            Log.w(TAG, "Could not capture lock settings", e);
        }
        return snapshot;
    }

    // -------------------------------------------------------------------- apply

    /**
     * Writes this restore point's vaults, albums and media rows into the database.
     *
     * Only rows whose vault file is present are added, so call it after the media is in
     * place. Nothing local is ever deleted; {@code replaceLocal} only lets the backup's vault
     * names, locks and backgrounds overwrite the ones here.
     */
    public void apply(Context context, AppDatabase db, boolean replaceLocal) {
        apply(context, db, replaceLocal, false, java.util.Collections.<String>emptySet());
    }

    /**
     * As {@link #apply(Context, AppDatabase, boolean)}, and then: with {@code syncLocks}, a vault
     * whose lock here is older than the backup's takes the backup's (unless another vault here has
     * it); items, albums and empty vaults the backup says were deleted go from here too, except
     * what this device has {@code revived} since.
     */
    public void apply(Context context, AppDatabase db, boolean replaceLocal, boolean syncLocks, Set<String> revived) {
        File vaultDir = VaultMedia.vaultDir(context);
        db.runInTransaction(() -> {
            Map<String, Integer> vaultIdByUuid = new HashMap<>();
            for (VaultRecord record : vaults) {
                if (record.uuid == null) continue;
                VaultEntity existing = db.vaultDao().getVaultByUuid(record.uuid);
                if (existing == null && record.isMain) {
                    // A fresh install already has a main vault; adopt it rather than adding a
                    // second "main" that the unlock screen would never reach.
                    existing = db.vaultDao().getMainVault();
                    if (existing != null) {
                        existing.setUuid(record.uuid);
                        db.vaultDao().update(existing);
                    }
                }
                if (existing == null) {
                    VaultEntity vault = new VaultEntity(record.name, record.lockType,
                            record.lockValue, record.isMain, record.sortOrder);
                    vault.setUuid(record.uuid);
                    vault.setLockChangedAt(record.lockAt);
                    vault.setBgType(record.bgType == null ? "DEFAULT" : record.bgType);
                    vault.setBgValue(remapBackgroundPath(context, record.bgValue));
                    vaultIdByUuid.put(record.uuid, (int) db.vaultDao().insert(vault));
                } else {
                    if (replaceLocal) {
                        existing.setName(record.name);
                        existing.setLockType(record.lockType);
                        existing.setLockValue(record.lockValue);
                        existing.setLockChangedAt(record.lockAt);
                        existing.setSortOrder(record.sortOrder);
                        existing.setBgType(record.bgType == null ? "DEFAULT" : record.bgType);
                        existing.setBgValue(remapBackgroundPath(context, record.bgValue));
                        db.vaultDao().update(existing);
                    } else if (syncLocks && record.lockType != null && record.lockValue != null
                            && record.lockAt > existing.getLockChangedAt()
                            && !lockTaken(db, existing.getId(), record.lockType, record.lockValue)) {
                        existing.setLockType(record.lockType);
                        existing.setLockValue(record.lockValue);
                        existing.setLockChangedAt(record.lockAt);
                        db.vaultDao().update(existing);
                    }
                    vaultIdByUuid.put(record.uuid, existing.getId());
                }
            }

            Map<String, Integer> albumIdByUuid = new HashMap<>();
            for (AlbumRecord record : albums) {
                if (record.uuid == null) continue;
                Integer vaultId = vaultIdByUuid.get(record.vaultUuid);
                if (vaultId == null) continue;
                AlbumEntity existing = db.albumDao().getAlbumByUuid(record.uuid);
                if (existing == null) {
                    AlbumEntity album = new AlbumEntity(record.name, vaultId, record.coverFileName);
                    album.setUuid(record.uuid);
                    albumIdByUuid.put(record.uuid, (int) db.albumDao().insert(album));
                } else {
                    albumIdByUuid.put(record.uuid, existing.getId());
                }
            }

            VaultEntity main = db.vaultDao().getMainVault();
            int fallbackVault = main == null ? 1 : main.getId();
            for (MediaRecord record : media) {
                if (!new File(vaultDir, record.fileName).exists()) continue;
                SecretEntity here = db.secretDao().getSecretByFileName(record.fileName);
                if (here != null) {
                    if (record.dateAt > here.getDateEditedAt()) db.secretDao().setDateTaken(record.fileName, record.dateTaken, record.dateAt);
                    continue;
                }
                Integer vaultId = vaultIdByUuid.get(record.vaultUuid);
                SecretEntity secret = new SecretEntity(record.fileName, record.originalPath,
                        record.dateTaken, record.dateAdded, record.isVideo,
                        vaultId == null ? fallbackVault : vaultId);
                secret.setFavourite(record.isFavourite);
                secret.setContentHash(record.sha256);
                secret.setDateEditedAt(record.dateAt);
                secret.setAlbumId(record.albumUuid == null ? null : albumIdByUuid.get(record.albumUuid));
                db.secretDao().insert(secret);
            }
        });

        // Deleted on another device: gone here too (without a mark of its own).
        for (SecretEntity secret : db.secretDao().getAllSecretsDirect()) {
            if (removed.containsKey(secret.getFileName()) && !revived.contains(secret.getFileName())) {
                VaultMedia.erase(context, secret);
            }
        }
        for (AlbumEntity album : db.albumDao().getAllAlbumsDirect()) {
            String k = "album:" + album.getUuid();
            if (removed.containsKey(k) && !revived.contains(k)) {
                db.secretDao().unsetAlbumId(album.getId());
                db.albumDao().delete(album);
            }
        }
        for (VaultEntity vault : db.vaultDao().getAllVaultsDirect()) {
            String k = "vault:" + vault.getUuid();
            if (!vault.isMain() && removed.containsKey(k) && !revived.contains(k)
                    && db.vaultDao().getSecretCountForVault(vault.getId()) == 0) {
                db.albumDao().deleteAlbumsForVault(vault.getId());
                db.vaultDao().delete(vault);
            }
        }

        try {
            JSONObject settings = lockSettings;
            SecurityHelper.setAutoLockDelay(context, settings.optLong("auto_lock_time", 0));
            SecurityHelper.getAppPrefs(context).edit()
                    .putString(SecurityHelper.KEY_LOCK_BG_TYPE, settings.optString("lock_bg_type", "DEFAULT"))
                    .putString(SecurityHelper.KEY_LOCK_BG_VALUE, remapBackgroundPath(context,
                            settings.isNull("lock_bg_value") ? null : settings.optString("lock_bg_value", null)))
                    .putBoolean(SecurityHelper.KEY_LOCK_BG_BLUR, settings.optBoolean("lock_bg_blur", false))
                    .putBoolean(SecurityHelper.KEY_LOCK_BG_DIM, settings.optBoolean("lock_bg_dim", false))
                    .apply();
        } catch (Exception e) {
            Log.w(TAG, "Could not apply lock settings from the restore point", e);
        }
    }

    /** Another vault here already opens with this lock (two vaults never share one). */
    private static boolean lockTaken(AppDatabase db, int except, String type, String value) {
        for (VaultEntity v : db.vaultDao().getAllVaultsDirect()) {
            if (v.getId() != except && type.equals(v.getLockType()) && value.equals(v.getLockValue())) return true;
        }
        return false;
    }

    /** Background paths are absolute; re-root them under this install's files dir. */
    static String remapBackgroundPath(Context context, String storedPath) {
        if (storedPath == null) return null;
        int marker = storedPath.indexOf("/files/bg_");
        if (marker < 0) return storedPath;
        String relative = storedPath.substring(marker + "/files/".length());
        return new File(context.getFilesDir(), relative).getAbsolutePath();
    }

    // -------------------------------------------------------------------- codec

    public JSONObject toJson() throws Exception {
        JSONObject document = new JSONObject();
        document.put("formatVersion", FORMAT_VERSION);
        document.put("id", id);
        document.put("createdAt", createdAt);
        document.put("device", orNull(device));
        document.put("installId", orNull(installId));
        document.put("lockSettings", lockSettings);

        JSONArray vaultArray = new JSONArray();
        for (VaultRecord record : vaults) {
            JSONObject item = new JSONObject();
            item.put("uuid", orNull(record.uuid));
            item.put("name", orNull(record.name));
            item.put("lockType", orNull(record.lockType));
            item.put("lockValue", orNull(record.lockValue));
            item.put("isMain", record.isMain);
            item.put("sortOrder", record.sortOrder);
            item.put("bgType", orNull(record.bgType));
            item.put("bgValue", orNull(record.bgValue));
            item.put("lockAt", record.lockAt);
            vaultArray.put(item);
        }
        document.put("vaults", vaultArray);

        JSONArray albumArray = new JSONArray();
        for (AlbumRecord record : albums) {
            JSONObject item = new JSONObject();
            item.put("uuid", orNull(record.uuid));
            item.put("name", orNull(record.name));
            item.put("vaultUuid", orNull(record.vaultUuid));
            item.put("coverFileName", orNull(record.coverFileName));
            albumArray.put(item);
        }
        document.put("albums", albumArray);

        JSONArray mediaArray = new JSONArray();
        for (MediaRecord record : media) {
            JSONObject item = new JSONObject();
            item.put("fileName", orNull(record.fileName));
            item.put("vaultUuid", orNull(record.vaultUuid));
            item.put("albumUuid", orNull(record.albumUuid));
            item.put("isVideo", record.isVideo);
            item.put("isFavourite", record.isFavourite);
            item.put("dateTaken", record.dateTaken);
            if (record.dateAt > 0) item.put("dateAt", record.dateAt);
            item.put("dateAdded", record.dateAdded);
            item.put("originalPath", orNull(record.originalPath));
            item.put("sha256", orNull(record.sha256));
            mediaArray.put(item);
        }
        document.put("media", mediaArray);
        JSONObject removedObject = new JSONObject();
        for (Map.Entry<String, Long> e : removed.entrySet()) removedObject.put(e.getKey(), e.getValue());
        document.put("removed", removedObject);
        return document;
    }

    /**
     * Holds exactly what {@code other} does, whatever the order: another restore point would add nothing.
     * One another device made carries that device's wallpapers, lock screen and vault names, which no sync
     * brings over: those don't count then, or two devices would each save the same vault after the other.
     */
    boolean sameContentAs(Snapshot other) {
        try {
            // Through JSON first, as the other one was: it turns an empty text into none.
            if (other == null) return false;
            Snapshot mine = fromJson(toJson());
            if (java.util.Objects.equals(installId, other.installId)) return mine.lines().equals(other.lines());
            Snapshot theirs = fromJson(other.toJson());
            mine.dropOwnLooks();
            theirs.dropOwnLooks();
            return mine.lines().equals(theirs.lines());
        } catch (Exception e) {
            return false;
        }
    }

    private void dropOwnLooks() {
        lockSettings = new JSONObject();
        for (VaultRecord v : vaults) {
            v.name = v.bgType = v.bgValue = null;
            v.sortOrder = 0;
        }
        for (AlbumRecord a : albums) a.coverFileName = null; // The desktop has none.
    }

    /** Everything but which restore point this is, one sorted line per record. */
    List<String> lines() throws Exception {
        JSONObject document = toJson();
        List<String> lines = new ArrayList<>();
        for (String part : new String[] {"vaults", "albums", "media"}) {
            JSONArray array = document.getJSONArray(part);
            for (int i = 0; i < array.length(); i++) lines.add(part + array.getJSONObject(i));
        }
        for (Map.Entry<String, Long> e : removed.entrySet()) lines.add("removed" + e.getKey() + "=" + e.getValue());
        for (java.util.Iterator<String> it = lockSettings.keys(); it.hasNext(); ) {
            String key = it.next();
            lines.add("lock" + key + "=" + lockSettings.opt(key));
        }
        java.util.Collections.sort(lines);
        return lines;
    }

    public static Snapshot fromJson(JSONObject document) {
        Snapshot snapshot = new Snapshot();
        snapshot.id = document.optString("id", newId());
        snapshot.createdAt = document.optLong("createdAt", System.currentTimeMillis());
        snapshot.device = str(document, "device");
        snapshot.installId = str(document, "installId");
        snapshot.lockSettings = document.optJSONObject("lockSettings");
        if (snapshot.lockSettings == null) snapshot.lockSettings = new JSONObject();

        JSONArray vaultArray = document.optJSONArray("vaults");
        if (vaultArray != null) {
            for (int i = 0; i < vaultArray.length(); i++) {
                JSONObject item = vaultArray.optJSONObject(i);
                if (item == null) continue;
                VaultRecord record = new VaultRecord();
                record.uuid = str(item, "uuid");
                record.name = str(item, "name");
                record.lockType = str(item, "lockType");
                record.lockValue = str(item, "lockValue");
                record.isMain = item.optBoolean("isMain", false);
                record.sortOrder = item.optInt("sortOrder", i);
                record.bgType = str(item, "bgType");
                record.bgValue = str(item, "bgValue");
                record.lockAt = item.optLong("lockAt", 0);
                snapshot.vaults.add(record);
            }
        }

        JSONArray albumArray = document.optJSONArray("albums");
        if (albumArray != null) {
            for (int i = 0; i < albumArray.length(); i++) {
                JSONObject item = albumArray.optJSONObject(i);
                if (item == null) continue;
                AlbumRecord record = new AlbumRecord();
                record.uuid = str(item, "uuid");
                record.name = str(item, "name");
                record.vaultUuid = str(item, "vaultUuid");
                record.coverFileName = str(item, "coverFileName");
                snapshot.albums.add(record);
            }
        }

        JSONArray mediaArray = document.optJSONArray("media");
        if (mediaArray != null) {
            int skipped = 0;
            for (int i = 0; i < mediaArray.length(); i++) {
                JSONObject item = mediaArray.optJSONObject(i);
                // One malformed row is skipped and counted. It must never abort the restore.
                if (item == null || str(item, "fileName") == null) {
                    skipped++;
                    continue;
                }
                MediaRecord record = new MediaRecord();
                record.fileName = str(item, "fileName");
                record.vaultUuid = str(item, "vaultUuid");
                record.albumUuid = str(item, "albumUuid");
                record.isVideo = item.optBoolean("isVideo", false);
                record.isFavourite = item.optBoolean("isFavourite", false);
                record.dateTaken = item.optLong("dateTaken", 0);
                record.dateAt = item.optLong("dateAt", 0);
                record.dateAdded = item.optLong("dateAdded", 0);
                record.originalPath = str(item, "originalPath");
                record.sha256 = str(item, "sha256");
                snapshot.media.add(record);
            }
            if (skipped > 0) Log.w(TAG, "Skipped " + skipped + " unreadable manifest entries");
        }
        JSONObject removedObject = document.optJSONObject("removed");
        if (removedObject != null) {
            for (java.util.Iterator<String> it = removedObject.keys(); it.hasNext(); ) {
                String k = it.next();
                long at = removedObject.optLong(k, 0);
                if (at > 0) snapshot.removed.put(k, at);
            }
        }
        return snapshot;
    }

    /** {@code null} rather than the literal string "null", which optString would return. */
    private static String str(JSONObject object, String key) {
        if (object == null || object.isNull(key)) return null;
        String value = object.optString(key, null);
        return (value == null || value.isEmpty()) ? null : value;
    }

    /** JSONObject.put drops a Java null outright; JSONObject.NULL round-trips. */
    private static Object orNull(String value) {
        return value == null ? JSONObject.NULL : value;
    }
}
