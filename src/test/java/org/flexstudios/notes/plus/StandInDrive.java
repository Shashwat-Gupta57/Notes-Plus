package org.flexstudios.notes.plus;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Enough of Google Drive, in memory, for {@link CloudBackup}: list, create, update, download, delete. */
final class StandInDrive {

    static final class Item {
        String id, name, mime, parent;
        byte[] bytes = new byte[0];
        long created;
    }

    final Map<String, Item> items = java.util.Collections.synchronizedMap(new LinkedHashMap<>());
    private final Map<String, Item> pending = new ConcurrentHashMap<>();
    final AtomicInteger requests = new AtomicInteger();
    /** This many of the next item uploads get this answer. */
    final AtomicInteger refuse = new AtomicInteger();
    volatile int refuseWith = 400;
    volatile long latencyMs;
    private final AtomicInteger next = new AtomicInteger();
    final HttpServer server;
    final String host;

    StandInDrive() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        host = "http://127.0.0.1:" + server.getAddress().getPort();
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/", x -> {
            try {
                answer(x);
            } catch (Exception e) {
                e.printStackTrace();
                send(x, 500, "{}");
            }
        });
        server.start();
    }

    Item named(String name) {
        synchronized (items) {
            for (Item i : items.values()) if (i.name.equals(name)) return i;
        }
        return null;
    }

    List<Item> in(String folder) {
        List<Item> out = new ArrayList<>();
        synchronized (items) {
            for (Item i : items.values()) if (items.get(i.parent) != null && items.get(i.parent).name.equals(folder)) out.add(i);
        }
        return out;
    }

    private void answer(HttpExchange x) throws Exception {
        byte[] body = x.getRequestBody().readAllBytes();
        requests.incrementAndGet();
        if (latencyMs > 0) Thread.sleep(latencyMs);
        String path = x.getRequestURI().getPath(), method = x.getRequestMethod();
        String query = x.getRequestURI().getRawQuery() == null ? "" : URLDecoder.decode(x.getRequestURI().getRawQuery(), StandardCharsets.UTF_8);
        if (path.startsWith("/session/")) {
            Item item = pending.remove(path.substring(9));
            item.bytes = body;
            items.put(item.id, item);
            send(x, 200, describe(item).toString());
            return;
        }
        String id = path.replaceFirst(".*/files/?", "");
        if (method.equals("DELETE")) {
            items.remove(id);
            x.sendResponseHeaders(204, -1);
            x.close();
            return;
        }
        if (method.equals("GET") && id.isEmpty()) {
            send(x, 200, list(query));
            return;
        }
        if (method.equals("GET")) {
            Item item = items.get(id);
            if (item == null) send(x, 404, "{}");
            else if (!query.contains("alt=media")) send(x, 200, describe(item).toString());
            else {
                x.sendResponseHeaders(200, item.bytes.length == 0 ? -1 : item.bytes.length);
                if (item.bytes.length > 0) x.getResponseBody().write(item.bytes);
                x.close();
            }
            return;
        }
        Item item = new Item();
        if (!id.isEmpty()) {
            Item old = items.get(id);
            item.id = id;
            item.name = old.name;
            item.mime = old.mime;
            item.parent = old.parent;
            item.created = old.created;
        }
        JSONObject meta = null;
        String type = String.valueOf(x.getRequestHeaders().getFirst("Content-Type"));
        if (type.startsWith("multipart/")) {
            String text = new String(body, StandardCharsets.ISO_8859_1), edge = "--" + type.replaceFirst(".*boundary=", "");
            String[] parts = text.split(Pattern.quote(edge));
            meta = new JSONObject(new String(content(parts[1]), StandardCharsets.UTF_8));
            item.bytes = content(parts[2]);
        } else if (query.contains("uploadType=media")) {
            item.bytes = body;
        } else {
            meta = new JSONObject(new String(body, StandardCharsets.UTF_8));
        }
        if (id.isEmpty()) {
            item.id = "f" + next.incrementAndGet();
            item.name = meta.getString("name");
            item.mime = meta.optString("mimeType", "application/octet-stream");
            item.parent = meta.getJSONArray("parents").getString(0);
            item.created = 1_700_000_000_000L + next.get() * 1000L;
        }
        if (item.name.startsWith("IMG_") && refuse.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            send(x, refuseWith, "{\"error\":{\"errors\":[{\"reason\":\"x\"}]}}");
            return;
        }
        if (query.contains("uploadType=resumable")) {
            pending.put(item.id, item);
            x.getResponseHeaders().add("Location", host + "/session/" + item.id);
        } else {
            items.put(item.id, item);
        }
        send(x, 200, describe(item).toString());
    }

    private static byte[] content(String part) {
        String s = part.substring(part.indexOf("\r\n\r\n") + 4);
        return s.substring(0, s.length() - 2).getBytes(StandardCharsets.ISO_8859_1);
    }

    /** "(a in parents and (names)) or (b in parents and (names))", or one such group. */
    private String list(String query) throws Exception {
        List<Item> all;
        synchronized (items) {
            all = new ArrayList<>(items.values());
        }
        JSONArray files = new JSONArray();
        String q = query.replaceFirst("(?s).*&q=", "").replaceFirst("(?s)^q=", "");
        List<String> parents = all(q, "'([^']*)' in parents"), names = all(q, "name = '([^']*)'");
        boolean folders = q.contains("mimeType = ");
        all.sort((a, b) -> Long.compare(b.created, a.created));
        for (Item i : all) {
            if (searched.containsKey(i.id) && (names.isEmpty() || names.contains(i.name))) {
                files.put(searched.get(i.id)); // As the search last had it.
                continue;
            }
            if ((names.isEmpty() || names.contains(i.name)) && (parents.isEmpty() || parents.contains(i.parent))
                    && (!folders || i.mime.endsWith(".folder"))) files.put(describe(i));
        }
        return new JSONObject().put("files", files).toString();
    }

    private static List<String> all(String text, String pattern) {
        List<String> out = new ArrayList<>();
        for (Matcher m = Pattern.compile(pattern).matcher(text); m.find(); ) out.add(m.group(1));
        return out;
    }

    private final Map<String, JSONObject> searched = new ConcurrentHashMap<>();

    /** Drive's search goes on answering with what {@code name} was when this was set. */
    void searchLags(String name) throws Exception {
        searched.put(named(name).id, describe(named(name)));
    }

    private static JSONObject describe(Item i) throws Exception {
        JSONObject o = new JSONObject().put("id", i.id).put("name", i.name).put("mimeType", i.mime).put("parents", new JSONArray().put(i.parent))
                .put("size", String.valueOf(i.bytes.length)).put("createdTime", java.time.Instant.ofEpochMilli(i.created).toString());
        if (!i.mime.endsWith(".folder")) o.put("md5Checksum", HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(i.bytes)));
        return o;
    }

    private static void send(HttpExchange x, int status, String text) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(text.getBytes(StandardCharsets.UTF_8));
        x.sendResponseHeaders(status, out.size());
        x.getResponseBody().write(out.toByteArray());
        x.close();
    }
}
