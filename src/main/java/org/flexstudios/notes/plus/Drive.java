package org.flexstudios.notes.plus;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * The user's own Google Drive, for note attachments: the phone's DriveStore, over Drive's
 * REST api() with the {@code drive.file} scope (the app sees only the files it made, on the
 * phone or here, since both are the same Google Cloud project).
 *
 * Layout matches the phone: {@code Notes-plus/Attachments/<note uuid>/<file name>}.
 */
final class Drive {

    static final String APP_FOLDER = "Notes-plus";
    static final String ATTACHMENTS = "Attachments";
    private static final String FOLDER_MIME = "application/vnd.google-apps.folder";
    /** {@code -Dnotes.drive=http://127.0.0.1:port}: a stand-in for Google (tests). */
    private static String api() {
        return System.getProperty("notes.drive", "https://www.googleapis.com") + "/drive/v3/files";
    }

    private static String upload() {
        return System.getProperty("notes.drive", "https://www.googleapis.com") + "/upload/drive/v3/files";
    }

    /** Requests made, for the vault's sync log. */
    final java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();

    /** Drive refused for good: the connection needs redoing. */
    static final class AuthException extends IOException {
        AuthException(String m) {
            super(m);
        }
    }

    /** Drive answered, and refused this one request: the next file may be fine. */
    static final class RefusedException extends IOException {
        RefusedException(String m) {
            super(m);
        }
    }

    /** The Drive is full. */
    static final class QuotaException extends IOException {
        QuotaException(String m) {
            super(m);
        }
    }

    private final String refreshToken;
    private final Map<String, String> folders = new java.util.concurrent.ConcurrentHashMap<>();

    Drive(String refreshToken) {
        this.refreshToken = refreshToken;
    }

    private String token() throws IOException {
        try {
            return GoogleAuth.accessToken(refreshToken);
        } catch (Firebase.Error e) {
            if (!"GOOGLE_RECONNECT".equals(e.code)) throw e; // Google's own trouble, not the connection's.
            throw new AuthException("Google Drive needs reconnecting");
        }
    }

    // ================================================================ folders

    /** The id of folder {@code name} in {@code parent}, made if missing. */
    String folder(String name, String parent) throws IOException {
        String key = parent + "/" + name;
        String cached = folders.get(key);
        if (cached != null) return cached;
        String id = find(name, parent, true);
        if (id == null) {
            JSONObject meta = new JSONObject().put("name", name).put("mimeType", FOLDER_MIME)
                    .put("parents", new JSONArray().put(parent));
            id = json(send(request(api() + "?fields=id").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(meta.toString())))).getString("id");
        }
        folders.put(key, id);
        return id;
    }

    /** The id of a file or folder called {@code name} in {@code parent}, or null. */
    String find(String name, String parent, boolean folder) throws IOException {
        String q = "name = '" + escape(name) + "' and '" + escape(parent) + "' in parents and trashed = false"
                + (folder ? " and mimeType = '" + FOLDER_MIME + "'" : "");
        JSONObject r = json(send(request(api() + "?fields=files(id)&spaces=drive&orderBy=createdTime%20desc&q=" + enc(q)).GET()));
        JSONArray files = r.optJSONArray("files");
        return files == null || files.isEmpty() ? null : files.getJSONObject(0).getString("id");
    }

    /** {@code Notes-plus/Attachments}. */
    String attachmentsRoot() throws IOException {
        return folder(ATTACHMENTS, folder(APP_FOLDER, "root"));
    }

    // ================================================================== files

    /** Uploads a file (resumable, so a big video survives a slow line); returns its id. */
    String putFile(Path file, String name, String mime, String parent) throws IOException {
        JSONObject meta = new JSONObject().put("name", name).put("parents", new JSONArray().put(parent));
        HttpResponse<String> start = send(request(upload() + "?uploadType=resumable&fields=id")
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("X-Upload-Content-Type", mime)
                .POST(HttpRequest.BodyPublishers.ofString(meta.toString())));
        String session = start.headers().firstValue("Location").orElseThrow(() -> new IOException("No upload session"));
        HttpResponse<String> done = send(HttpRequest.newBuilder(URI.create(session))
                .timeout(Duration.ofMinutes(30))
                .header("Content-Type", mime)
                .PUT(HttpRequest.BodyPublishers.ofFile(file)));
        return json(done).getString("id");
    }

    /**
     * Uploads a file, replacing the newest one of that name in {@code parent} if there is one
     * (the phone's DriveStore.putFile): documents keep one copy, and a retried object doesn't
     * leave a twin. Returns its id.
     */
    String putOrReplace(Path file, String name, String mime, String parent) throws IOException {
        String existing = newest(name, parent);
        if (existing == null) return putFile(file, name, mime, parent);
        HttpResponse<String> start = send(request(upload() + "/" + enc(existing) + "?uploadType=resumable&fields=id")
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("X-Upload-Content-Type", mime)
                .method("PATCH", HttpRequest.BodyPublishers.ofString("{}")));
        String session = start.headers().firstValue("Location").orElseThrow(() -> new IOException("No upload session"));
        send(HttpRequest.newBuilder(URI.create(session))
                .timeout(Duration.ofMinutes(30))
                .header("Content-Type", mime)
                .PUT(HttpRequest.BodyPublishers.ofFile(file)));
        return existing;
    }

    /** The newest file called {@code name} in {@code parent}, or null. */
    String newest(String name, String parent) throws IOException {
        String q = "name = '" + escape(name) + "' and '" + escape(parent) + "' in parents and trashed = false";
        JSONObject r = json(send(request(api() + "?fields=files(id)&spaces=drive&orderBy=createdTime%20desc&q=" + enc(q)).GET()));
        JSONArray files = r.optJSONArray("files");
        return files == null || files.isEmpty() ? null : files.getJSONObject(0).getString("id");
    }

    /** Everything in {@code parent}: {id, name, size}, every page. */
    java.util.List<JSONObject> children(String parent) throws IOException {
        return list("'" + escape(parent) + "' in parents and trashed = false", "id,name,size,createdTime");
    }

    /** A file as it is this moment, {id, name, md5Checksum}, or null when it's gone (or in the bin, with its folder). */
    JSONObject get(String id) throws IOException {
        try {
            JSONObject f = json(send(request(api() + "/" + enc(id) + "?fields=id,name,md5Checksum,trashed").GET()));
            return f.optBoolean("trashed") ? null : f;
        } catch (RefusedException e) {
            if (e.getMessage().startsWith("Drive: HTTP 404")) return null;
            throw e;
        }
    }

    /** "9 requests: 3 checking, 2 uploading", for the vault's sync log. */
    String asked() {
        StringBuilder out = new StringBuilder(requests.get() + (requests.get() == 1 ? " request" : " requests"));
        String gap = ": ";
        for (Map.Entry<String, Integer> kind : new java.util.TreeMap<>(kinds).entrySet()) {
            out.append(gap).append(kind.getValue()).append(' ').append(kind.getKey());
            gap = ", ";
        }
        return out.toString();
    }

    private final Map<String, Integer> kinds = new java.util.concurrent.ConcurrentHashMap<>();

    private void count(HttpRequest r) {
        requests.incrementAndGet();
        String url = r.uri().toString();
        kinds.merge(url.contains("/upload/") || url.contains("upload_id=") || r.method().equals("PUT") ? r.method().equals("PATCH") ? "updating" : "uploading"
                : r.method().equals("DELETE") ? "deleting" : r.method().equals("POST") ? "making a folder"
                : url.contains("alt=media") ? "downloading" : url.contains("&q=") ? "listing" : "checking", 1, Integer::sum);
    }

    /** Every file {@code query} finds, newest first. */
    java.util.List<JSONObject> list(String query, String fields) throws IOException {
        java.util.List<JSONObject> all = new java.util.ArrayList<>();
        String page = null;
        do {
            JSONObject r = json(send(request(api() + "?pageSize=1000&spaces=drive&orderBy=createdTime%20desc&fields="
                    + enc("nextPageToken,files(" + fields + ")") + "&q=" + enc(query) + (page == null ? "" : "&pageToken=" + enc(page))).GET()));
            JSONArray files = r.optJSONArray("files");
            for (int i = 0; files != null && i < files.length(); i++) all.add(files.getJSONObject(i));
            page = r.optString("nextPageToken", null);
            if (page != null && page.isEmpty()) page = null;
        } while (page != null);
        return all;
    }

    /** Where a transfer is, in bytes; throwing stops it. */
    interface Moved {
        void at(long bytes) throws IOException;
    }

    /** One request up to this size; a larger file gets an upload session of its own. */
    private static final long DIRECT = 4L * 1024 * 1024;

    /**
     * Uploads {@code file} as {@code name}, over {@code existing} when that isn't null.
     * Returns its {id, md5Checksum}.
     */
    JSONObject put(Path file, String name, String mime, String parent, String existing, Moved moved) throws IOException {
        String fields = "&fields=id,md5Checksum", at = upload() + (existing == null ? "" : "/" + enc(existing));
        JSONObject meta = existing != null ? new JSONObject() : new JSONObject().put("name", name).put("parents", new JSONArray().put(parent));
        if (Files.size(file) <= DIRECT) {
            JSONObject done;
            if (existing != null) {
                done = json(send(request(at + "?uploadType=media" + fields).header("Content-Type", mime)
                        .method("PATCH", HttpRequest.BodyPublishers.ofFile(file))));
            } else {
                String edge = "notes-plus-" + java.util.UUID.randomUUID();
                done = json(send(request(at + "?uploadType=multipart" + fields).header("Content-Type", "multipart/related; boundary=" + edge)
                        .POST(HttpRequest.BodyPublishers.concat(
                                HttpRequest.BodyPublishers.ofString("--" + edge + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n"
                                        + meta + "\r\n--" + edge + "\r\nContent-Type: " + mime + "\r\n\r\n"),
                                HttpRequest.BodyPublishers.ofFile(file), HttpRequest.BodyPublishers.ofString("\r\n--" + edge + "--\r\n")))));
            }
            if (moved != null) moved.at(Files.size(file));
            return done;
        }
        HttpResponse<String> start = send(request(at + "?uploadType=resumable" + fields)
                .header("Content-Type", "application/json; charset=UTF-8").header("X-Upload-Content-Type", mime)
                .method(existing == null ? "POST" : "PATCH", HttpRequest.BodyPublishers.ofString(meta.toString())));
        String session = start.headers().firstValue("Location").orElseThrow(() -> new IOException("No upload session"));
        HttpRequest.BodyPublisher body = moved == null ? HttpRequest.BodyPublishers.ofFile(file)
                : HttpRequest.BodyPublishers.fromPublisher(HttpRequest.BodyPublishers.ofInputStream(() -> {
                    try {
                        return counting(Files.newInputStream(file), moved);
                    } catch (IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                }), Files.size(file));
        HttpRequest.Builder sending = HttpRequest.newBuilder(URI.create(session)).timeout(Duration.ofMinutes(30))
                .header("Content-Type", mime).PUT(body);
        count(sending.build());
        HttpResponse<String> done = raw(sending); // Not tried again here: the session has had some of it.
        check(done);
        return json(done);
    }

    private static InputStream counting(InputStream in, Moved moved) {
        return new java.io.FilterInputStream(in) {
            private long bytes, told;

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                int n = super.read(b, off, len);
                if (n > 0 && (bytes += n) - told >= 256 * 1024) moved.at(told = bytes);
                return n;
            }
        };
    }

    /** Downloads a file to {@code target} (through a .part file, so a broken one never appears). */
    void download(String id, Path target) throws IOException {
        download(id, target, null);
    }

    void download(String id, Path target, Moved moved) throws IOException {
        count(request(api() + "/" + enc(id) + "?alt=media").GET().build());
        Path part = target.resolveSibling(target.getFileName() + ".part");
        try {
            HttpResponse<InputStream> r = Firebase.HTTP.send(request(api() + "/" + enc(id) + "?alt=media").GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            if (r.statusCode() / 100 != 2) {
                String body = new String(r.body().readAllBytes(), StandardCharsets.UTF_8);
                throw failure(r.statusCode(), body);
            }
            try (InputStream in = moved == null ? r.body() : counting(r.body(), moved)) {
                Files.copy(in, part, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        } finally {
            Files.deleteIfExists(part);
        }
    }

    /** Opens a file to anyone with its link: chat media, readable by the members' devices without Drive. */
    void shareWithLink(String id) throws IOException {
        JSONObject permission = new JSONObject().put("role", "reader").put("type", "anyone");
        send(request(api() + "/" + enc(id) + "/permissions").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(permission.toString())));
    }

    void delete(String id) throws IOException {
        HttpResponse<String> r = raw(request(api() + "/" + enc(id)).DELETE());
        if (r.statusCode() == 404) return;
        check(r);
    }

    // ================================================================ helpers

    private HttpRequest.Builder request(String url) throws IOException {
        return HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + token());
    }

    private HttpResponse<String> send(HttpRequest.Builder b) throws IOException {
        for (int attempt = 0; ; attempt++) {
            count(b.build());
            HttpResponse<String> r = raw(b);
            // "Too many at once" and Google's own trouble pass; anything else is an answer.
            boolean passes = r.statusCode() == 429 || r.statusCode() >= 500 || r.statusCode() == 403 && r.body().contains("ateLimitExceeded");
            if (!passes || attempt >= 3) {
                check(r);
                return r;
            }
            try {
                Thread.sleep(1000L << attempt);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted", e);
            }
        }
    }

    private static HttpResponse<String> raw(HttpRequest.Builder b) throws IOException {
        try {
            return Firebase.HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        }
    }

    private static void check(HttpResponse<String> r) throws IOException {
        if (r.statusCode() / 100 != 2) throw failure(r.statusCode(), r.body());
    }

    private static IOException failure(int status, String body) {
        String reason = "";
        try {
            JSONObject e = new JSONObject(body).optJSONObject("error");
            JSONArray errors = e == null ? null : e.optJSONArray("errors");
            reason = errors == null || errors.isEmpty() ? "" : errors.getJSONObject(0).optString("reason");
        } catch (Exception ignored) {
            // Not JSON.
        }
        if (status == 401) return new AuthException("Google Drive needs reconnecting");
        if (reason.contains("storageQuotaExceeded") || reason.contains("quotaExceeded")) return new QuotaException("Google Drive is full");
        String message = "Drive: HTTP " + status + " " + reason;
        return status == 429 || status >= 500 ? new IOException(message) : new RefusedException(message);
    }

    private static JSONObject json(HttpResponse<String> r) {
        return new JSONObject(r.body());
    }

    static String escape(String s) {
        return s.replace("\\", "\\\\").replace("'", "\\'");
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
