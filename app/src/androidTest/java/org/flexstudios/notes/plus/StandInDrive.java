package org.flexstudios.notes.plus;

import com.google.api.client.http.HttpTransport;
import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.http.LowLevelHttpResponse;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/** Enough of Google Drive, in memory, for {@link DriveStore}: list, create, update, download, delete. */
class StandInDrive extends HttpTransport {

    static final class Item {
        String id, name, mime, parent;
        byte[] bytes = new byte[0];
        long created;
    }

    interface Refusal {
        /** An error to answer with, or null to go on. */
        IOException refuse(int request, String method, String url);
    }

    final Map<String, Item> items = new LinkedHashMap<>();
    final AtomicInteger requests = new AtomicInteger();
    final AtomicInteger uploads = new AtomicInteger(), downloads = new AtomicInteger();
    volatile long latencyMs;
    volatile Refusal refusal;
    /** This many of the next uploads are answered "400 Bad Request". */
    final AtomicInteger badUploads = new AtomicInteger();
    private final Map<String, Item> sessions = new HashMap<>();
    private int next;

    synchronized Item named(String name) {
        for (Item i : items.values()) if (i.name.equals(name)) return i;
        return null;
    }

    synchronized List<Item> in(String folder) {
        List<Item> out = new ArrayList<>();
        for (Item i : items.values()) {
            Item p = items.get(i.parent);
            if (p != null && p.name.equals(folder)) out.add(i);
        }
        return out;
    }

    @Override
    public boolean supportsMethod(String method) {
        return true;
    }

    @Override
    protected LowLevelHttpRequest buildRequest(String method, String url) {
        return new LowLevelHttpRequest() {
            private final Map<String, String> headers = new HashMap<>();

            @Override
            public void addHeader(String name, String value) {
                headers.put(name.toLowerCase(java.util.Locale.ROOT), value);
            }

            @Override
            public LowLevelHttpResponse execute() throws IOException {
                int n = requests.incrementAndGet();
                Refusal r = refusal;
                IOException e = r == null ? null : r.refuse(n, method, url);
                if (e != null) throw e;
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                if (getStreamingContent() != null) getStreamingContent().writeTo(body);
                byte[] raw = body.toByteArray();
                if ("gzip".equals(getContentEncoding())) raw = all(new GZIPInputStream(new ByteArrayInputStream(raw)));
                try {
                    if (latencyMs > 0) Thread.sleep(latencyMs);
                    if (url.contains("/upload/") && badUploads.getAndUpdate(b -> Math.max(0, b - 1)) > 0) return error(400, "badRequest");
                    return answer(method, url, headers, getContentType(), raw);
                } catch (IOException io) {
                    throw io;
                } catch (Exception other) {
                    throw new IllegalStateException(other);
                }
            }
        };
    }

    private synchronized LowLevelHttpResponse answer(String method, String url, Map<String, String> headers,
                                                     String type, byte[] body) throws Exception {
        if ("PATCH".equals(headers.get("x-http-method-override"))) method = "PATCH";
        String path = url.replaceFirst("https?://[^/]+", "").replaceFirst("\\?.*", "");
        String query = url.contains("?") ? url.substring(url.indexOf('?') + 1) : "";
        if (path.startsWith("/session/")) {
            Item item = sessions.get(path);
            ByteArrayOutputStream grown = new ByteArrayOutputStream();
            grown.write(item.bytes);
            grown.write(body);
            item.bytes = grown.toByteArray();
            String range = headers.get("content-range");
            if (range == null || range.endsWith("/*") || !range.substring(range.indexOf('/') + 1).equals(String.valueOf(item.bytes.length))) {
                Response r = new Response(308, new byte[0]);
                r.headers.put("Range", "bytes=0-" + (item.bytes.length - 1));
                return r;
            }
            items.put(item.id, item);
            uploads.incrementAndGet();
            return json(item);
        }
        String id = path.replaceFirst(".*/files/?", "");
        if (id.isEmpty() && "GET".equals(method)) return list(URLDecoder.decode(param(query, "q"), "UTF-8"));
        if ("DELETE".equals(method)) {
            items.remove(id);
            return new Response(204, new byte[0]);
        }
        if ("GET".equals(method)) {
            Item item = items.get(id);
            if (item == null) return error(404, "notFound");
            if (!query.contains("alt=media")) return json(item);
            downloads.incrementAndGet();
            Response r = new Response(200, item.bytes);
            r.headers.put("Content-Range", "bytes 0-" + (item.bytes.length - 1) + "/" + item.bytes.length);
            return r;
        }
        Item item = id.isEmpty() ? new Item() : items.get(id);
        if (item == null) return error(404, "notFound");
        String kind = param(query, "uploadType");
        JSONObject meta = null;
        if (kind.isEmpty() || "resumable".equals(kind)) {
            if (body.length > 0) meta = new JSONObject(new String(body, StandardCharsets.UTF_8));
        } else if (type != null && type.startsWith("multipart/")) {
            String boundary = type.replaceFirst(".*boundary=\"?([^\";]+)\"?.*", "$1");
            List<byte[]> parts = parts(body, "--" + boundary);
            meta = new JSONObject(new String(parts.get(0), StandardCharsets.UTF_8));
            item.bytes = parts.get(1);
            uploads.incrementAndGet();
        } else {
            item.bytes = body;
            uploads.incrementAndGet();
        }
        if (id.isEmpty()) {
            item.id = "f" + (++next);
            item.name = meta.getString("name");
            item.mime = meta.optString("mimeType", "application/octet-stream");
            item.parent = meta.getJSONArray("parents").getString(0);
            item.created = 1_700_000_000_000L + next * 1000L;
        }
        if ("resumable".equals(kind)) {
            Item later = new Item();
            later.id = item.id;
            later.name = item.name;
            later.mime = item.mime;
            later.parent = item.parent;
            later.created = item.created;
            String session = "/session/" + item.id;
            sessions.put(session, later);
            Response r = new Response(200, new byte[0]);
            r.headers.put("Location", "https://www.googleapis.com" + session);
            return r;
        }
        items.put(item.id, item);
        return json(item);
    }

    private LowLevelHttpResponse list(String q) throws Exception {
        List<String> names = new ArrayList<>(), parents = new ArrayList<>();
        for (Matcher m = Pattern.compile("name = '([^']*)'").matcher(q); m.find(); ) names.add(m.group(1));
        for (Matcher m = Pattern.compile("'([^']*)' in parents").matcher(q); m.find(); ) parents.add(m.group(1));
        JSONArray files = new JSONArray();
        for (Item i : items.values()) {
            if (searchLags && i.name.endsWith("index.json") && searched.containsKey(i.id)) {
                files.put(searched.get(i.id)); // As the search last had it.
                continue;
            }
            if ((names.isEmpty() || names.contains(i.name)) && (parents.isEmpty() || parents.contains(i.parent))) files.put(describe(i));
        }
        return new Response(200, new JSONObject().put("files", files).toString().getBytes(StandardCharsets.UTF_8));
    }

    /** Drive's search goes on answering with what it had when this was set. */
    private boolean searchLags;
    private final Map<String, JSONObject> searched = new HashMap<>();

    synchronized void searchLags() throws Exception {
        for (Item i : items.values()) searched.put(i.id, describe(i));
        searchLags = true;
    }

    private static JSONObject describe(Item i) throws Exception {
        JSONObject o = new JSONObject().put("id", i.id).put("name", i.name).put("mimeType", i.mime)
                .put("parents", new JSONArray().put(i.parent)).put("size", String.valueOf(i.bytes.length))
                .put("createdTime", new com.google.api.client.util.DateTime(i.created).toString());
        if (!i.mime.endsWith(".folder")) {
            o.put("md5Checksum", VaultCrypto.bytesToHex(MessageDigest.getInstance("MD5").digest(i.bytes)));
        }
        return o;
    }

    private static Response json(Item i) throws Exception {
        return new Response(200, describe(i).toString().getBytes(StandardCharsets.UTF_8));
    }

    static Response error(int status, String reason) {
        return new Response(status, ("{\"error\":{\"code\":" + status + ",\"message\":\"x\",\"errors\":[{\"reason\":\""
                + reason + "\"}]}}").getBytes(StandardCharsets.UTF_8));
    }

    private static String param(String query, String name) {
        for (String p : query.split("&")) if (p.startsWith(name + "=")) return p.substring(name.length() + 1);
        return "";
    }

    private static List<byte[]> parts(byte[] body, String boundary) {
        // ISO-8859-1 keeps every byte, so text searching is safe on binary parts.
        String text = new String(body, StandardCharsets.ISO_8859_1);
        List<byte[]> out = new ArrayList<>();
        String[] pieces = text.split(Pattern.quote(boundary), -1);
        for (String piece : Arrays.copyOfRange(pieces, 1, pieces.length - 1)) {
            String content = piece.substring(piece.indexOf("\r\n\r\n") + 4);
            out.add(content.substring(0, content.length() - 2).getBytes(StandardCharsets.ISO_8859_1));
        }
        return out;
    }

    private static byte[] all(InputStream in) throws IOException {
        return VaultCrypto.readAll(in);
    }

    static final class Response extends LowLevelHttpResponse {
        final int status;
        final byte[] body;
        final Map<String, String> headers = new LinkedHashMap<>();

        Response(int status, byte[] body) {
            this.status = status;
            this.body = body;
            headers.put("Content-Type", "application/json; charset=UTF-8");
            headers.put("Content-Length", String.valueOf(body.length));
        }

        @Override public InputStream getContent() { return new ByteArrayInputStream(body); }
        @Override public String getContentEncoding() { return null; }
        @Override public long getContentLength() { return body.length; }
        @Override public String getContentType() { return "application/json; charset=UTF-8"; }
        @Override public String getStatusLine() { return "HTTP/1.1 " + status; }
        @Override public int getStatusCode() { return status; }
        @Override public String getReasonPhrase() { return ""; }
        @Override public int getHeaderCount() { return headers.size(); }
        @Override public String getHeaderName(int i) { return new ArrayList<>(headers.keySet()).get(i); }
        @Override public String getHeaderValue(int i) { return new ArrayList<>(headers.values()).get(i); }
    }
}
