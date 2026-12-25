package org.flexstudios.notes.plus;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/**
 * What the vault's Drive sync did, how long it took and why it stopped: the phone's SyncLog. Read and
 * copied from the vault's settings. It never holds an item's name, a lock, an account or an address.
 */
final class SyncLog {

    private static final int MAX = 256 * 1024;

    private SyncLog() {}

    private static Path file() {
        return VaultCrypto.dir().resolve("sync.log");
    }

    static synchronized void line(String text) {
        String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()) + "  " + clean(text) + "\n";
        try {
            Path f = file();
            if (Files.exists(f) && Files.size(f) > MAX) {
                byte[] all = Files.readAllBytes(f);
                Files.write(f, Arrays.copyOfRange(all, all.length / 2, all.length));
            }
            Files.writeString(f, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception e) {
            System.getLogger("SyncLog").log(System.Logger.Level.INFO, "Couldn't write the sync log", e);
        }
    }

    static void failed(String what, Throwable e) {
        StringBuilder out = new StringBuilder("! ").append(what).append(": ");
        int depth = 0;
        for (Throwable t = e; t != null && depth < 4; t = t.getCause(), depth++) {
            out.append(depth > 0 ? " <- " : "").append(t.getClass().getSimpleName());
            if (t.getMessage() != null) out.append(" \"").append(t.getMessage()).append('"');
        }
        for (StackTraceElement at : e.getStackTrace()) {
            if (!at.getClassName().startsWith("org.flexstudios.")) continue;
            out.append(" at ").append(at.getFileName()).append(':').append(at.getLineNumber());
            break;
        }
        line(out.toString());
    }

    static String clean(String text) {
        return text.replaceAll("(?:IMG|VID)_[0-9A-Za-z_]+", "(item)")
                .replaceAll("[\\w.+-]+@[\\w-]+\\.[\\w.]+", "(account)")
                .replaceAll("https?://\\S+", "(address)").replace('\n', ' ');
    }

    /** Newest last; empty when nothing has been logged. */
    static synchronized String read() {
        try {
            return Files.readString(file(), StandardCharsets.UTF_8);
        } catch (Exception nothingYet) {
            return "";
        }
    }
}
