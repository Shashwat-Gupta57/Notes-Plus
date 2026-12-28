package org.flexstudios.notes.plus;

import android.content.Context;
import android.util.Log;

import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.gms.auth.api.signin.GoogleSignInClient;
import com.google.android.gms.auth.api.signin.GoogleSignInOptions;
import com.google.android.gms.common.api.Scope;
import com.google.api.client.googleapis.extensions.android.gms.auth.GoogleAccountCredential;
import com.google.api.client.googleapis.extensions.android.gms.auth.GoogleAuthIOException;
import com.google.api.client.googleapis.extensions.android.gms.auth.UserRecoverableAuthIOException;
import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.googleapis.media.MediaHttpDownloader;
import com.google.api.client.googleapis.media.MediaHttpUploader;
import com.google.api.client.http.FileContent;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.services.drive.Drive;
import com.google.api.services.drive.DriveScopes;
import com.google.api.services.drive.model.FileList;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thin, safe layer over the Drive API. Everything above it deals in names, not file ids.
 *
 * Replaces the ad-hoc helpers in the old GoogleDriveManager, which had three structural
 * problems this class exists to remove:
 *
 * <ul>
 *   <li>{@code findFileId} <em>deleted</em> duplicate results as a side effect of a lookup, so
 *       two concurrent syncs could destroy each other's uploads. Reads here never mutate;
 *       duplicate cleanup is an explicit call.</li>
 *   <li>{@code findFileGlobally} ignored its parent argument and searched the whole Drive by
 *       bare name. Every lookup here is parent-scoped.</li>
 *   <li>Query literals were concatenated straight into the query string, so an apostrophe in
 *       a vault or album name broke or altered it. Everything goes through {@link #escape}.</li>
 * </ul>
 *
 * Folder ids are resolved once per instance and cached, replacing the old per-item
 * {@code getOrCreateFolder} calls inside download loops.
 *
 * Also carries the small JSON documents (index, restore points, keyring). All of them go up
 * encrypted with the vault data key except the keyring, which has to be readable before any
 * key is known. The old code uploaded {@code settings.json} in the clear with every vault's
 * lock value inside it.
 */
public class DriveStore {

    private static final String TAG = "DriveStore";

    /** Kept as-is so backups written by 7.50 and earlier stay reachable. */
    public static final String BACKUP_PATH = "Notes-plus/Saved-Notes/Cloud/Remote/Backup";

    public static final String FOLDER_OBJECTS = "objects";
    public static final String FOLDER_SNAPSHOTS = "snapshots";
    public static final String FOLDER_BACKGROUNDS = "backgrounds";

    private static final String MIME_FOLDER = "application/vnd.google-apps.folder";
    private static final int MAX_ATTEMPTS = 5;
    /** One request that takes longer than this is named in the sync log. */
    private static final long SLOW_MS = 4_000;
    private static final long INITIAL_BACKOFF_MS = 1000;

    /** Credentials are gone or revoked. Never worth retrying; the user must reconnect. */
    public static class AuthException extends IOException {
        /** Google's own screen for giving access back, when it offers one. */
        public final android.content.Intent fix;

        public AuthException(String message) { this(message, null, null); }

        AuthException(String message, Throwable cause, android.content.Intent fix) {
            super(message, cause);
            this.fix = fix;
        }
    }

    /** The Drive account is out of space. Retrying cannot help. */
    public static class QuotaException extends IOException {
        public QuotaException(String message) { super(message); }
    }

    private static final String MIME_JSON = "application/json";
    private static final String MIME_BINARY = "application/octet-stream";

    private final Context context;
    private final Drive drive;
    /** parentId + '/' + name -> folder id. Populated lazily, valid for one sync run. */
    private final Map<String, String> folderCache = new ConcurrentHashMap<>();
    /** parentId + '/' + name -> what {@link #look} (or a write since) saw there, with its checksum. */
    private final Map<String, com.google.api.services.drive.model.File> known = new ConcurrentHashMap<>();
    /** Drive requests made, for the sync log. */
    final AtomicInteger requests = new AtomicInteger();
    /** The same, by what they were for. */
    private final Map<String, Integer> kinds = new ConcurrentHashMap<>();

    /** "28 requests: 20 listing, 5 uploading". */
    String asked() {
        StringBuilder out = new StringBuilder(requests.get() + (requests.get() == 1 ? " request" : " requests"));
        String gap = ": ";
        for (Map.Entry<String, Integer> kind : new java.util.TreeMap<>(kinds).entrySet()) {
            out.append(gap).append(kind.getValue()).append(' ').append(kind.getKey());
            gap = ", ";
        }
        return out.toString();
    }
    /** Only the vault's own sync writes to {@link SyncLog}. */
    private final boolean logged;

    /** How far one transfer is; throwing from it stops the transfer. */
    interface Bytes {
        void at(long done) throws IOException;
    }

    /** One request up to this size; larger files go in resumable chunks. */
    private static final long DIRECT_UPLOAD = 4L * 1024 * 1024;

    public DriveStore(Context context, GoogleSignInAccount account) {
        this(context, credential(context).setSelectedAccount(account.getAccount()), true);
    }

    /** For the notes app's attachments, whose Google account is independent of the vault's. */
    public DriveStore(Context context, String accountEmail) {
        this(context, credential(context).setSelectedAccountName(accountEmail), false);
    }

    private static GoogleAccountCredential credential(Context context) {
        return GoogleAccountCredential.usingOAuth2(context, Collections.singleton(DriveScopes.DRIVE_FILE));
    }

    private DriveStore(Context context, GoogleAccountCredential credential, boolean logged) {
        this(context, new NetHttpTransport(), credential, logged);
    }

    /** {@code transport} is the network; the device tests put a stand-in Drive behind it. */
    DriveStore(Context context, HttpTransport transport, com.google.api.client.http.HttpRequestInitializer credential,
               boolean logged) {
        this.context = context.getApplicationContext();
        this.logged = logged;
        JsonFactory jsonFactory = GsonFactory.getDefaultInstance();
        this.drive = new Drive.Builder(transport, jsonFactory, credential)
                .setApplicationName("Notes+").build();
    }

    public static GoogleSignInClient signInClient(Context context) {
        GoogleSignInOptions options = new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestEmail()
                .requestScopes(new Scope(DriveScopes.DRIVE_FILE))
                .build();
        return GoogleSignIn.getClient(context, options);
    }

    // --------------------------------------------------------------- one look

    /**
     * Finds the backup: its folders, and the lists of {@code inRoot} and {@code inSnapshots} with their
     * checksums, so an unchanged one is read from this phone ({@link #readEncrypted}). Where they are is
     * looked up once a day, in one request; what they are now is asked of each list itself, at once,
     * because Drive's search can still answer with a list's old checksum a minute after another device
     * wrote it. False when a search can't tell which folders are ours (one is missing, or there are two of
     * the first): the caller resolves them step by step and says which with {@link #pin}.
     */
    public boolean look(List<String> inRoot, List<String> inSnapshots) throws IOException {
        folderCache.clear();
        known.clear();
        if (lookAtPinned(inRoot, inSnapshots)) return true;
        List<String> path = java.util.Arrays.asList(BACKUP_PATH.split("/"));
        List<String> names = new ArrayList<>(path);
        Collections.addAll(names, FOLDER_OBJECTS, FOLDER_SNAPSHOTS, FOLDER_BACKGROUNDS);
        names.addAll(inRoot);
        names.addAll(inSnapshots);
        List<com.google.api.services.drive.model.File> found = newestFirst(list("trashed = false and (" + named(names) + ")",
                "id, name, mimeType, parents, createdTime, md5Checksum"));
        folderCache.putAll(folders(found, path));
        String root = folderCache.get(ROOT);
        if (root == null) return false;
        String objects = folderCache.get(root + "/" + FOLDER_OBJECTS), snapshots = folderCache.get(root + "/" + FOLDER_SNAPSHOTS);
        for (com.google.api.services.drive.model.File file : found) {
            if (MIME_FOLDER.equals(file.getMimeType()) || file.getParents() == null) continue;
            String parent = inSnapshots.contains(file.getName()) ? snapshots : root;
            if (file.getParents().contains(parent)) known.putIfAbsent(parent + "/" + file.getName(), file); // The newest of a name wins.
        }
        savePin(root, objects, snapshots, folderCache.get(root + "/" + FOLDER_BACKGROUNDS));
        lookAtPinned(inRoot, inSnapshots);
        return true;
    }

    /** Each list, asked by its id. False when they aren't all known, or one is gone: then they're searched for. */
    private boolean lookAtPinned(List<String> inRoot, List<String> inSnapshots) throws IOException {
        JSONObject pin = pinned();
        long age = System.currentTimeMillis() - pin.optLong("at");
        JSONObject lists = pin.optJSONObject("lists");
        if (age < 0 || age > 24 * 60 * 60 * 1000L || lists == null) return false; // Another device may use newer folders by now.
        List<String> names = new ArrayList<>(inRoot);
        names.addAll(inSnapshots);
        for (String name : names) if (!lists.has(name)) return false;
        String root = pin.optString("root"), snapshots = pin.optString("snapshots");
        Map<String, com.google.api.services.drive.model.File> now = new ConcurrentHashMap<>();
        try {
            CloudSync.lanes(names, names.size(), name -> {
                com.google.api.services.drive.model.File file = get(lists.optString(name));
                if (file != null) now.put((inSnapshots.contains(name) ? snapshots : root) + "/" + name, file);
            });
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
        if (now.size() < names.size()) return false;
        known.clear();
        known.putAll(now);
        folderCache.put(ROOT, root);
        folderCache.put(root + "/" + FOLDER_OBJECTS, pin.optString("objects"));
        folderCache.put(root + "/" + FOLDER_SNAPSHOTS, snapshots);
        if (pin.has("backgrounds")) folderCache.put(root + "/" + FOLDER_BACKGROUNDS, pin.optString("backgrounds"));
        return true;
    }

    /** A file as it is this moment, or null when it's gone (or in the bin, with its folder). */
    private com.google.api.services.drive.model.File get(String id) throws IOException {
        try {
            com.google.api.services.drive.model.File file = call("checking",
                    () -> drive.files().get(id).setFields("id, name, md5Checksum, trashed").execute());
            return Boolean.TRUE.equals(file.getTrashed()) ? null : file;
        } catch (GoogleJsonResponseException e) {
            if (e.getStatusCode() == 404) return null;
            throw e;
        }
    }

    /** Another device wrote this list since it was last looked at. What is known of it is then what it is now. */
    boolean changedMeanwhile(String name, String parentId) throws IOException {
        com.google.api.services.drive.model.File before = known.get(parentId + "/" + name);
        com.google.api.services.drive.model.File now = before == null ? null : get(before.getId());
        if (now == null || now.getMd5Checksum() == null || now.getMd5Checksum().equals(before.getMd5Checksum())) return false;
        known.put(parentId + "/" + name, now);
        return true;
    }

    /** These are the backup's folders, found step by step: what {@link #look} should start from. */
    void pin(String root, String objects, String snapshots, List<String> inRoot, List<String> inSnapshots) throws IOException {
        for (String name : inRoot) remember(name, root);
        for (String name : inSnapshots) remember(name, snapshots);
        savePin(root, objects, snapshots, null);
    }

    private void remember(String name, String parent) throws IOException {
        com.google.api.services.drive.model.File file = find(name, parent);
        if (file != null) known.put(parent + "/" + name, file);
    }

    private void savePin(String root, String objects, String snapshots, String backgrounds) {
        try {
            JSONObject lists = new JSONObject();
            for (Map.Entry<String, com.google.api.services.drive.model.File> e : known.entrySet()) {
                lists.put(e.getKey().substring(e.getKey().lastIndexOf('/') + 1), e.getValue().getId());
            }
            savePin(new JSONObject().put("root", root).put("objects", objects).put("snapshots", snapshots)
                    .putOpt("backgrounds", backgrounds).put("lists", lists).put("at", System.currentTimeMillis()));
        } catch (org.json.JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private void savePin(JSONObject pin) {
        SecurityHelper.getAppPrefs(context).edit().putString(PREF_FOLDERS, pin.toString()).apply();
    }

    private JSONObject pinned() {
        try {
            return new JSONObject(SecurityHelper.getAppPrefs(context).getString(PREF_FOLDERS, "{}"));
        } catch (org.json.JSONException e) {
            return new JSONObject();
        }
    }

    static final String PREF_FOLDERS = "drive_folders";

    private static String named(List<String> names) {
        StringBuilder out = new StringBuilder();
        for (String name : names) out.append(out.length() == 0 ? "" : " or ").append("name = '").append(escape(name)).append('\'');
        return out.toString();
    }

    private static final String ROOT = "";

    /**
     * The backup's folder ids out of one listing (newest first), as {@link #folder} caches them, and the
     * backup folder itself under {@link #ROOT}. Of two with one name, the newest, as {@link #findFile}
     * takes; but two of the path's first can't be told apart here (one may not be in My Drive), so that
     * is empty, as it is when any is missing.
     */
    static Map<String, String> folders(List<com.google.api.services.drive.model.File> found, List<String> path) {
        Map<String, String> ids = new HashMap<>();
        String parent = null;
        for (String part : path) {
            String id = folderIn(found, part, parent);
            if (id == null) return Collections.emptyMap();
            ids.put((parent == null ? "root" : parent) + "/" + part, id);
            parent = id;
        }
        for (String name : new String[] {FOLDER_OBJECTS, FOLDER_SNAPSHOTS}) {
            String id = folderIn(found, name, parent);
            if (id == null) return Collections.emptyMap();
            ids.put(parent + "/" + name, id);
        }
        String backgrounds = folderIn(found, FOLDER_BACKGROUNDS, parent);
        if (backgrounds != null) ids.put(parent + "/" + FOLDER_BACKGROUNDS, backgrounds);
        ids.put(ROOT, parent);
        return ids;
    }

    private static String folderIn(List<com.google.api.services.drive.model.File> found, String name, String parent) {
        String id = null;
        for (com.google.api.services.drive.model.File file : found) {
            if (!MIME_FOLDER.equals(file.getMimeType()) || !name.equals(file.getName())) continue;
            if (parent != null) {
                if (file.getParents() != null && file.getParents().contains(parent)) return file.getId();
                continue;
            }
            if (id != null) return null;
            id = file.getId();
        }
        return id;
    }

    /** The checksum Drive gave for a document at the last look or write; "" when it isn't known. */
    String checksum(String name, String parentId) {
        com.google.api.services.drive.model.File file = known.get(parentId + "/" + name);
        return file == null || file.getMd5Checksum() == null ? "" : file.getMd5Checksum();
    }

    // ------------------------------------------------------------------ folders

    /** Resolves the backup root, creating the folder chain if this is a first run. */
    public String rootFolder() throws IOException {
        if (folderCache.containsKey(ROOT)) return folderCache.get(ROOT);
        String parentId = "root";
        for (String part : BACKUP_PATH.split("/")) {
            parentId = folder(part, parentId);
        }
        return parentId;
    }

    /** Folder id for {@code name} under {@code parentId}, created on first use and cached. */
    public String folder(String name, String parentId) throws IOException {
        String cacheKey = parentId + "/" + name;
        String cached = folderCache.get(cacheKey);
        if (cached != null) return cached;

        String existing = findFile(name, parentId);
        if (existing == null) {
            com.google.api.services.drive.model.File metadata =
                    new com.google.api.services.drive.model.File()
                            .setName(name)
                            .setMimeType(MIME_FOLDER)
                            .setParents(Collections.singletonList(parentId));
            existing = call("making a folder", () -> drive.files().create(metadata).setFields("id").execute().getId());
        }
        folderCache.put(cacheKey, existing);
        return existing;
    }

    /** Drops cached folder ids. Call when a restore may have replaced the remote layout. */
    public void resetFolderCache() {
        folderCache.clear();
    }

    // -------------------------------------------------------------------- reads

    /**
     * Newest file with this exact name under this exact parent, or null.
     *
     * Deliberately non-destructive: duplicates are reported by {@link #findDuplicates} and
     * removed only by an explicit {@link #deleteFile} from the reconcile step.
     */
    public String findFile(String name, String parentId) throws IOException {
        com.google.api.services.drive.model.File file = find(name, parentId);
        return file == null ? null : file.getId();
    }

    private com.google.api.services.drive.model.File find(String name, String parentId) throws IOException {
        com.google.api.services.drive.model.File seen = known.get(parentId + "/" + name);
        if (seen != null) return seen;
        List<com.google.api.services.drive.model.File> matches = findAll(name, parentId);
        return matches.isEmpty() ? null : matches.get(0);
    }

    /** All same-named entries under a parent, newest first. */
    public List<com.google.api.services.drive.model.File> findAll(String name, String parentId)
            throws IOException {
        String query = "name = '" + escape(name) + "' and '" + escape(parentId)
                + "' in parents and trashed = false";
        return newestFirst(list(query, "id, name, size, createdTime, md5Checksum"));
    }

    private static List<com.google.api.services.drive.model.File> newestFirst(
            List<com.google.api.services.drive.model.File> files) {
        if (files.size() > 1) {
            files.sort((a, b) -> {
                String left = a.getCreatedTime() == null ? "" : a.getCreatedTime().toString();
                String right = b.getCreatedTime() == null ? "" : b.getCreatedTime().toString();
                return right.compareTo(left);
            });
        }
        return files;
    }

    /** Stale same-named copies under a parent, i.e. everything but the newest. */
    public List<String> findDuplicates(String name, String parentId) throws IOException {
        List<com.google.api.services.drive.model.File> matches = findAll(name, parentId);
        List<String> stale = new ArrayList<>();
        for (int i = 1; i < matches.size(); i++) stale.add(matches.get(i).getId());
        return stale;
    }

    /** Every child of a folder. Pages through the whole result set. */
    public List<com.google.api.services.drive.model.File> listChildren(String parentId)
            throws IOException {
        return list("'" + escape(parentId) + "' in parents and trashed = false", "id, name, size, createdTime");
    }

    public List<com.google.api.services.drive.model.File> list(String query, String fields)
            throws IOException {
        List<com.google.api.services.drive.model.File> all = new ArrayList<>();
        String pageToken = null;
        do {
            final String token = pageToken;
            FileList result = call("listing", () -> drive.files().list()
                    .setQ(query)
                    .setSpaces("drive")
                    .setPageSize(1000)
                    .setOrderBy("createdTime desc")
                    .setFields("nextPageToken, files(" + fields + ")")
                    .setPageToken(token)
                    .execute());
            if (result.getFiles() != null) all.addAll(result.getFiles());
            pageToken = result.getNextPageToken();
        } while (pageToken != null);
        return all;
    }

    // ------------------------------------------------------------------- writes

    /**
     * Creates or replaces {@code name} under {@code parentId}.
     *
     * Unconditional by design. The old code skipped the upload when the remote size matched
     * the local length, which silently dropped any change that preserved length; callers here
     * decide what to skip using the store index, which carries a content hash.
     */
    public String putFile(File local, String name, String mimeType, String parentId)
            throws IOException {
        return putFile(local, name, mimeType, parentId, null);
    }

    /** {@code fresh}: nothing of this name can be there, so it isn't looked for. */
    String putFile(File local, String name, String mimeType, String parentId, boolean fresh, Bytes progress) throws IOException {
        return put(local, name, mimeType, parentId, fresh ? null : findFile(name, parentId), progress).getId();
    }

    String putFile(File local, String name, String mimeType, String parentId, Bytes progress) throws IOException {
        return put(local, name, mimeType, parentId, findFile(name, parentId), progress).getId();
    }

    private com.google.api.services.drive.model.File put(File local, String name, String mimeType, String parentId,
                                                         String existingId, Bytes progress) throws IOException {
        FileContent content = new FileContent(mimeType, local);
        com.google.api.services.drive.model.File stored;
        if (existingId != null) {
            stored = call("updating", () -> {
                Drive.Files.Update update = drive.files().update(existingId, null, content);
                pace(update.getMediaHttpUploader(), local, progress);
                return update.setFields("id, md5Checksum").execute();
            });
        } else {
            com.google.api.services.drive.model.File metadata =
                    new com.google.api.services.drive.model.File()
                            .setName(name)
                            .setParents(Collections.singletonList(parentId));
            stored = call("uploading", () -> {
                Drive.Files.Create create = drive.files().create(metadata, content);
                pace(create.getMediaHttpUploader(), local, progress);
                return create.setFields("id, md5Checksum").execute();
            });
        }
        return stored;
    }

    private static void pace(MediaHttpUploader uploader, File local, Bytes progress) {
        uploader.setDirectUploadEnabled(local.length() <= DIRECT_UPLOAD);
        if (progress != null) uploader.setProgressListener(u -> progress.at(u.getNumBytesUploaded()));
    }

    public void downloadFile(String fileId, File target) throws IOException {
        downloadFile(fileId, target, null);
    }

    void downloadFile(String fileId, File target, Bytes progress) throws IOException {
        call("downloading", () -> {
            // Opened per attempt: a retry after half a file starts it again, never adds to it.
            try (FileOutputStream out = new FileOutputStream(target)) {
                Drive.Files.Get get = drive.files().get(fileId);
                MediaHttpDownloader downloader = get.getMediaHttpDownloader();
                if (progress != null) downloader.setProgressListener(d -> progress.at(d.getNumBytesDownloaded()));
                get.executeMediaAndDownloadTo(out);
            }
            return null;
        });
    }

    /**
     * Opens a file to anyone who has its link (reader only). Chat files are encrypted before
     * upload, so the link alone shows nothing.
     */
    public void shareWithLink(String fileId) throws IOException {
        com.google.api.services.drive.model.Permission anyone = new com.google.api.services.drive.model.Permission()
                .setType("anyone").setRole("reader");
        call("sharing", () -> drive.permissions().create(fileId, anyone).setFields("id").execute());
    }

    public void deleteFile(String fileId) throws IOException {
        known.values().removeIf(file -> fileId.equals(file.getId()));
        try {
            call("deleting", () -> {
                drive.files().delete(fileId).execute();
                return null;
            });
        } catch (GoogleJsonResponseException e) {
            // Already gone is the state we wanted.
            if (e.getStatusCode() != 404) throw e;
        }
    }

    // ---------------------------------------------------------------- documents

    /** Documents as Drive holds them (still encrypted), so an unchanged one isn't downloaded again. */
    private static File keptDir(Context context) {
        return new File(context.getFilesDir(), "cloud_docs");
    }

    /** Another account, or none: what was kept is no longer about this backup. */
    static void forgetKept(Context context) {
        File[] files = keptDir(context).listFiles();
        if (files != null) for (File file : files) delete(file);
    }

    /** Only this restore point is kept beside the lists; older ones are read once and dropped. */
    private void keep(String name, byte[] raw) {
        File dir = keptDir(context);
        if (!dir.mkdirs() && !dir.isDirectory()) return;
        File temp = new File(dir, name + ".part");
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(raw);
        } catch (IOException e) {
            delete(temp);
            return;
        }
        if (!temp.renameTo(new File(dir, name))) delete(temp);
        if (!isRestorePoint(name)) return;
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) if (isRestorePoint(f.getName()) && !f.getName().equals(name)) delete(f);
    }

    /** {@link Snapshot#newId}: 20261222T140200Z-1a2b.json. */
    static boolean isRestorePoint(String name) {
        return name.matches("\\d{8}T.*\\.json");
    }

    private static byte[] kept(Context context, String name) {
        try (FileInputStream in = new FileInputStream(new File(keptDir(context), name))) {
            return VaultCrypto.readAll(in);
        } catch (IOException none) {
            return null;
        }
    }

    /** Changes whenever {@link #keptDocument} would answer something else; 0 when there is none. */
    static long keptStamp(Context context, String name) {
        File file = new File(keptDir(context), name);
        return file.lastModified() * 31 + file.length();
    }

    /** The copy this phone kept of a document, opened with its own key; null when it has none. Asks Drive nothing. */
    static JSONObject keptDocument(Context context, String name) {
        byte[] raw = kept(context, name);
        try {
            return raw == null ? null : open(name, raw, VaultCrypto.localResolver(context, null));
        } catch (Exception unreadable) {
            return null;
        }
    }

    /** Uploads a JSON document encrypted with the vault data key. */
    public void writeEncrypted(String name, String parentId, JSONObject document) throws Exception {
        byte[] plaintext = document.toString().getBytes(StandardCharsets.UTF_8);
        File temp = scratch(name);
        try {
            try (ByteArrayInputStream in = new ByteArrayInputStream(plaintext);
                 FileOutputStream out = new FileOutputStream(temp)) {
                VaultCrypto.encrypt(in, out, VaultCrypto.getOrCreateDataKey(context),
                        VaultCrypto.getKeyId(context));
            }
            putDocument(temp, name, MIME_BINARY, parentId);
        } finally {
            delete(temp);
        }
    }

    private void putDocument(File temp, String name, String mimeType, String parentId) throws Exception {
        // A restore point's name is new and random: nothing to look for.
        String existing = isRestorePoint(name) ? null : findFile(name, parentId);
        com.google.api.services.drive.model.File stored = put(temp, name, mimeType, parentId, existing, null);
        known.put(parentId + "/" + name, stored);
        JSONObject pin = pinned(), lists = pin.optJSONObject("lists");
        if (lists != null && !isRestorePoint(name) && !stored.getId().equals(lists.optString(name))) { // Its first time.
            lists.put(name, stored.getId());
            savePin(pin);
        }
        try (FileInputStream in = new FileInputStream(temp)) {
            keep(name, VaultCrypto.readAll(in));
        }
    }

    /**
     * Reads and decrypts a JSON document (from this phone's copy when Drive's is the same);
     * null when it does not exist.
     *
     * A network failure is thrown as an IOException so callers can tell "not there" from
     * "couldn't ask". A genuinely plain JSON document (a pre-7.50 {@code settings.json}) is
     * returned as-is.
     */
    public JSONObject readEncrypted(String name, String parentId, VaultCrypto.KeyResolver resolver)
            throws Exception {
        byte[] raw = download(name, parentId, true);
        return raw == null ? null : open(name, raw, resolver);
    }

    /** Brings {@code name} here if this phone's copy isn't Drive's, so reading it next asks nothing. */
    void fetch(String name, String parentId) throws IOException {
        if (!checksum(name, parentId).isEmpty()) download(name, parentId, true);
    }

    /** As {@link #readEncrypted}, for a file already found in a listing. */
    JSONObject readListed(com.google.api.services.drive.model.File file, VaultCrypto.KeyResolver resolver) throws Exception {
        return open(file.getName(), fetchRaw(file.getId(), file.getName()), resolver);
    }

    /** As {@link #readEncrypted}, for one of many: nothing is kept on this phone. */
    JSONObject readOnce(String name, String parentId, VaultCrypto.KeyResolver resolver) throws Exception {
        byte[] raw = download(name, parentId, false);
        return raw == null ? null : open(name, raw, resolver);
    }

    private static JSONObject open(String name, byte[] raw, VaultCrypto.KeyResolver resolver) throws Exception {
        JSONObject plain = tryParsePlainJson(raw);
        if (plain != null) return plain;
        ByteArrayOutputStream decrypted = new ByteArrayOutputStream();
        try {
            VaultCrypto.decrypt(new ByteArrayInputStream(raw), decrypted, resolver);
        } catch (IOException corrupt) {
            // The bytes are already local, so this is damage, not the network.
            throw new java.security.GeneralSecurityException("Unreadable document " + name, corrupt);
        }
        return new JSONObject(new String(decrypted.toByteArray(), StandardCharsets.UTF_8));
    }

    /** The keyring, which must be readable before any key is available. */
    public void writePlain(String name, String parentId, JSONObject document) throws Exception {
        File temp = scratch(name);
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(document.toString().getBytes(StandardCharsets.UTF_8));
            }
            putDocument(temp, name, MIME_JSON, parentId);
        } finally {
            delete(temp);
        }
    }

    public JSONObject readPlain(String name, String parentId) throws Exception {
        byte[] raw = download(name, parentId, true);
        return raw == null ? null : new JSONObject(new String(raw, StandardCharsets.UTF_8));
    }

    /** Drops this phone's copy of a document; false when there was none. */
    boolean forgetKept(String name) {
        return new File(keptDir(context), name).delete();
    }

    private byte[] download(String name, String parentId, boolean keep) throws IOException {
        byte[] written = isRestorePoint(name) ? kept(context, name) : null;
        if (written != null) return written; // Written once, never changed.
        com.google.api.services.drive.model.File remote = find(name, parentId);
        if (remote == null) return null;
        String checksum = remote.getMd5Checksum();
        byte[] raw = kept(context, name);
        if (raw != null && checksum != null && checksum.equals(md5(raw))) return raw;
        raw = fetchRaw(remote.getId(), name);
        if (keep) keep(name, raw);
        return raw;
    }

    private byte[] fetchRaw(String fileId, String name) throws IOException {
        File temp = scratch(name);
        try {
            downloadFile(fileId, temp);
            try (FileInputStream in = new FileInputStream(temp)) {
                return VaultCrypto.readAll(in);
            }
        } finally {
            delete(temp);
        }
    }

    private static String md5(byte[] raw) {
        try {
            return VaultCrypto.bytesToHex(java.security.MessageDigest.getInstance("MD5").digest(raw));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /**
     * An encrypted payload starts with the "NP" magic or with random salt; a pre-7.50 plain
     * document starts with '{'.
     */
    private static JSONObject tryParsePlainJson(byte[] raw) {
        int i = 0;
        while (i < raw.length && Character.isWhitespace((char) raw[i])) i++;
        if (i >= raw.length || raw[i] != '{') return null;
        try {
            return new JSONObject(new String(raw, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    private File scratch(String name) throws IOException {
        File dir = new File(context.getCacheDir(), "clouddocs");
        if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("Could not create scratch directory");
        File temp = new File(dir, name);
        delete(temp);
        return temp;
    }

    private static void delete(File file) {
        if (file != null && file.exists() && !file.delete()) file.deleteOnExit();
    }

    // ------------------------------------------------------------------ plumbing

    /**
     * Escapes a Drive query string literal.
     *
     * Vault names, album names and directory names read back out of a cloud manifest all end
     * up here, and any of them may contain an apostrophe.
     */
    public static String escape(String literal) {
        if (literal == null) return "";
        return literal.replace("\\", "\\\\").replace("'", "\\'");
    }

    /**
     * Runs a Drive call with exponential backoff on rate limits and server errors.
     *
     * Previously a single 429 aborted the entire sync and WorkManager restarted it from the
     * beginning. Auth and quota failures are rethrown as typed exceptions so the worker can
     * tell the user something useful instead of retrying forever.
     */
    private <T> T call(String what, Callable<T> operation) throws IOException {
        IOException last = null;
        long backoff = INITIAL_BACKOFF_MS;

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                requests.incrementAndGet();
                kinds.merge(what, 1, Integer::sum);
                long asked = System.currentTimeMillis();
                T answer = operation.call();
                if (logged && System.currentTimeMillis() - asked > SLOW_MS) {
                    SyncLog.line(context, "One request (" + what + ") took " + CloudSync.seconds(asked));
                }
                return answer;
            } catch (GoogleAuthIOException e) {
                // Google refused this phone's access (revoked, or a changed password). It looks like
                // any other IOException, and used to be retried in silence, forever.
                throw new AuthException("Google Drive needs reconnecting.", e,
                        e instanceof UserRecoverableAuthIOException ? ((UserRecoverableAuthIOException) e).getIntent() : null);
            } catch (GoogleJsonResponseException e) {
                int status = e.getStatusCode();
                String reason = reasonOf(e);

                if (status == 401 || "authError".equals(reason) || "insufficientPermissions".equals(reason)) {
                    throw new AuthException("Google Drive needs reconnecting.", e, null);
                }
                if ("storageQuotaExceeded".equals(reason)) {
                    throw new QuotaException("Google Drive is full. Free up space and we'll finish.");
                }
                boolean transientFailure = status == 429 || status >= 500
                        || "rateLimitExceeded".equals(reason)
                        || "userRateLimitExceeded".equals(reason);
                if (!transientFailure) throw e;

                last = e;
            } catch (IOException e) {
                // Stopped by us, not by the network (a timeout is a subclass of the same).
                if (e instanceof java.io.InterruptedIOException && !(e instanceof java.net.SocketTimeoutException)) throw e;
                last = e; // Network blip; worth another attempt.
                if (e instanceof java.net.UnknownHostException && attempt >= 2) throw e; // Offline.
            } catch (Exception e) {
                throw new IOException(e);
            }

            if (attempt < MAX_ATTEMPTS) {
                if (logged) SyncLog.failed(context, "Request failed, trying again in " + backoff / 1000 + " s", last);
                else Log.w(TAG, "Drive call failed, retrying in " + backoff + "ms", last);
                try {
                    Thread.sleep(backoff);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Sync interrupted", interrupted);
                }
                backoff *= 2;
            }
        }
        throw last != null ? last : new IOException("Drive call failed");
    }

    static String reasonOf(GoogleJsonResponseException e) {
        if (e.getDetails() == null || e.getDetails().getErrors() == null
                || e.getDetails().getErrors().isEmpty()) {
            return "";
        }
        String reason = e.getDetails().getErrors().get(0).getReason();
        return reason == null ? "" : reason;
    }
}
