package org.flexstudios.notes.plus;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

/**
 * What the Editor has open, kept in {@code editor/<id>.json} so a file or unsaved words are back at the next
 * start, as in Notepad. Only this computer has them; a file itself is written only by Save.
 */
final class EditorDrafts {

    private EditorDrafts() {}

    /** {@code text}: the unsaved words, null when the file has them all. {@code base}: the hash of the file they were typed on. */
    record Draft(String id, long at, String path, String text, String base, int caret) {}

    /** One thread, so an older write never lands on a newer one. */
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "editor-drafts");
        t.setDaemon(true);
        return t;
    });

    private static Path file(String id) {
        return Storage.root().resolve("editor").resolve(id + ".json");
    }

    /** Written soon; the answer is whether it was. */
    static Future<Boolean> keep(Draft d) {
        return IO.submit(() -> {
            try {
                Path f = file(d.id), tmp = f.resolveSibling(d.id + ".tmp");
                Files.createDirectories(f.getParent());
                Files.writeString(tmp, new JSONObject().put("at", d.at).put("path", d.path).put("text", d.text)
                        .put("base", d.base).put("caret", d.caret).toString(), StandardCharsets.UTF_8);
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                return true;
            } catch (Exception e) {
                System.getLogger("EditorDrafts").log(System.Logger.Level.WARNING, "Couldn't keep the Editor's text", e);
                return false;
            }
        });
    }

    static Future<Boolean> drop(String id) {
        return IO.submit(() -> {
            try {
                return Files.deleteIfExists(file(id));
            } catch (Exception e) {
                return false;
            }
        });
    }

    /** Everything kept, oldest first. One that can't be read is left where it is. */
    static List<Draft> all() {
        List<Draft> out = new ArrayList<>();
        Path dir = Storage.root().resolve("editor");
        if (!Files.isDirectory(dir)) return out;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.toString().endsWith(".json")).toList()) {
                try {
                    JSONObject o = new JSONObject(Files.readString(f, StandardCharsets.UTF_8));
                    String name = f.getFileName().toString();
                    out.add(new Draft(name.substring(0, name.length() - 5), o.optLong("at"), o.optString("path", null),
                            o.optString("text", null), o.optString("base", null), o.optInt("caret")));
                } catch (Exception e) {
                    System.getLogger("EditorDrafts").log(System.Logger.Level.WARNING, "Couldn't read " + f, e);
                }
            }
        } catch (Exception e) {
            System.getLogger("EditorDrafts").log(System.Logger.Level.WARNING, "Couldn't list the Editor's texts", e);
        }
        out.sort(Comparator.comparingLong(Draft::at));
        return out;
    }
}
