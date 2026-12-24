package org.flexstudios.notes.plus;

import com.sun.net.httpserver.HttpServer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Notes' pictures to and from a stand-in Drive: what one bad file, a lost connection or an open note does. */
class NoteFilesTest {

    private static HttpServer server;
    /** Names whose upload (or ids whose download) is answered with this status. */
    private static final Map<String, Integer> REFUSE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final List<String> UPLOADED = new ArrayList<>();

    private final String uid = "u" + UUID.randomUUID();
    private Drive drive;

    @BeforeEach
    void setUp() throws Exception {
        assertTrue(Storage.root().toString().contains("test-home"), "never real notes");
        if (server == null) {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            String host = "http://127.0.0.1:" + server.getAddress().getPort();
            server.createContext("/", x -> {
                String path = x.getRequestURI().getPath();
                String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                int status = 200;
                String answer = "{}";
                if (path.startsWith("/upload/")) {
                    String name = new JSONObject(body).getString("name");
                    status = REFUSE.getOrDefault(name, 200);
                    x.getResponseHeaders().add("Location", host + "/session/" + name);
                } else if (path.startsWith("/session/")) {
                    String name = path.substring("/session/".length());
                    UPLOADED.add(name);
                    answer = new JSONObject().put("id", "id-" + name).toString();
                } else if ("alt=media".equals(x.getRequestURI().getQuery())) {
                    status = REFUSE.getOrDefault(path.substring(path.lastIndexOf('/') + 1), 200);
                    answer = "picture";
                } else if (x.getRequestMethod().equals("GET")) {
                    answer = new JSONObject().put("files", new JSONArray()).toString();
                } else if (x.getRequestMethod().equals("POST")) {
                    answer = "{\"id\":\"folder\"}";
                }
                byte[] out = answer.getBytes(StandardCharsets.UTF_8);
                x.sendResponseHeaders(status, out.length);
                x.getResponseBody().write(out);
                x.close();
            });
            server.start();
            System.setProperty("notes.drive", host);
        }
        Field access = GoogleAuth.class.getDeclaredField("ACCESS");
        access.setAccessible(true);
        @SuppressWarnings("unchecked") Map<String, String[]> tokens = (Map<String, String[]>) access.get(null);
        tokens.put("test", new String[]{"token", String.valueOf(System.currentTimeMillis() + 3_600_000)});
        drive = new Drive("test");
        REFUSE.clear();
        UPLOADED.clear();
    }

    @AfterEach
    void tearDown() {
        for (NoteEntity n : NoteStore.get().notesOf(uid)) {
            NoteSync.OPEN.remove(n.getId());
            NoteData.deleteFiles(n.getId());
            NoteStore.get().purge(n.getId());
        }
    }

    private int note(String media, String... pictures) throws Exception {
        NoteEntity n = new NoteEntity("Day", "", 1);
        n.setUuid(UUID.randomUUID().toString());
        n.setAccount(uid);
        n.setData(new JSONObject().put("media", new JSONArray(pictures)).toString());
        n.setMedia(media);
        return NoteStore.get().insert(n);
    }

    private void file(int id, String name) throws Exception {
        Path dir = Storage.notesDir().resolve(String.valueOf(id));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(name), "picture");
    }

    private static JSONObject manifest(int id) {
        String m = NoteStore.get().byId(id).getMedia();
        return m == null ? new JSONObject() : new JSONObject(m);
    }

    private void run(String method) throws Exception {
        Method m = NoteSync.class.getDeclaredMethod(method, String.class, Drive.class);
        m.setAccessible(true);
        try {
            m.invoke(null, uid, drive);
        } catch (InvocationTargetException e) {
            throw (Exception) e.getCause();
        }
    }

    @Test
    void anOpenNotesPicturesGoUpAndNothingIsTidiedUnderIt() throws Exception {
        int id = note("{\"IMG_old.png\":{\"driveId\":\"old\"}}", "IMG_a.png");
        file(id, "IMG_a.png");
        NoteSync.OPEN.add(id);
        assertTrue(NoteSync.filesWaiting(NoteStore.get().byId(id)));
        Prefs.put("notes_drive_error", "Google Drive needs reconnecting");
        run("uploadAttachments");
        assertEquals(java.util.Set.of("IMG_a.png", "IMG_old.png"), manifest(id).keySet());
        assertTrue(NoteStore.get().byId(id).isDirty(), "the account has to hear about it");
        assertFalse(NoteSync.filesWaiting(NoteStore.get().byId(id)));
        assertNull(NoteSync.driveError(), "it works again");
        NoteSync.OPEN.remove(id);
        run("uploadAttachments");
        assertEquals(java.util.Set.of("IMG_a.png"), manifest(id).keySet());
        assertEquals(List.of("IMG_a.png"), UPLOADED, "never twice");
    }

    @Test
    void oneRefusedPictureDoesNotHoldBackOtherNotes() throws Exception {
        int bad = note(null, "IMG_bad.png"), good = note(null, "IMG_good.png");
        file(bad, "IMG_bad.png");
        file(good, "IMG_good.png");
        REFUSE.put("IMG_bad.png", 400);
        run("uploadAttachments");
        assertTrue(manifest(bad).isEmpty());
        assertTrue(manifest(good).has("IMG_good.png"));
    }

    @Test
    void aLostConnectionStopsButWhatWentUpIsRemembered() throws Exception {
        int first = note(null, "IMG_1.png"), second = note(null, "IMG_2.png");
        file(first, "IMG_1.png");
        file(second, "IMG_2.png");
        REFUSE.put("IMG_2.png", 401);
        assertThrows(Drive.AuthException.class, () -> run("uploadAttachments"));
        assertTrue(manifest(first).has("IMG_1.png"));
        assertTrue(manifest(second).isEmpty());
    }

    @Test
    void anOpenNoteGetsItsPicturesAndAMissingOneDoesNotStopTheRest() throws Exception {
        try {
            javafx.application.Platform.startup(() -> {});
        } catch (IllegalStateException e) {
            // Started already.
        } catch (RuntimeException | Error e) {
            assumeTrue(false, "no screen here");
        }
        int id = note("{\"IMG_a.png\":{\"driveId\":\"a\"},\"IMG_b.png\":{\"driveId\":\"gone\"},\"IMG_c.png\":{\"driveId\":\"c\"}}",
                "IMG_a.png", "IMG_b.png", "IMG_c.png");
        NoteSync.OPEN.add(id);
        REFUSE.put("gone", 404);
        run("downloadAttachments");
        Path dir = Storage.notesDir().resolve(String.valueOf(id));
        assertTrue(Files.exists(dir.resolve("IMG_a.png")));
        assertFalse(Files.exists(dir.resolve("IMG_b.png")));
        assertTrue(Files.exists(dir.resolve("IMG_c.png")));
    }
}
