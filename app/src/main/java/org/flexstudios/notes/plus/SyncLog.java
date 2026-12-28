package org.flexstudios.notes.plus;

import android.content.Context;

import com.google.api.client.googleapis.json.GoogleJsonResponseException;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/**
 * What the gallery's Drive sync did and why it stopped, kept across starts (the app's own log only
 * keeps the last ten sessions). Read and sent from the gallery's settings. It never holds an item's
 * name, a lock, an account or a request's address.
 */
final class SyncLog {

    private static final int MAX = 256 * 1024;

    private SyncLog() {}

    private static File file(Context context) {
        return new File(context.getFilesDir(), "sync.log");
    }

    static synchronized void line(Context context, String text) {
        String clean = clean(text);
        AppLog.i("DriveSync", clean);
        File file = file(context);
        try {
            if (file.length() > MAX) {
                byte[] all = bytes(file);
                try (OutputStream out = new FileOutputStream(file)) {
                    out.write(Arrays.copyOfRange(all, all.length / 2, all.length));
                }
            }
            String stamp = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
            try (OutputStream out = new FileOutputStream(file, true)) {
                out.write((stamp + "  " + clean + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            android.util.Log.w("SyncLog", "Couldn't write the sync log", e);
        }
    }

    static void failed(Context context, String what, Throwable e) {
        line(context, "! " + what + ": " + describe(e));
    }

    /** The error, its causes, and where in Notes+ it came from. */
    static String describe(Throwable e) {
        StringBuilder out = new StringBuilder();
        int depth = 0;
        for (Throwable t = e; t != null && depth < 4; t = t.getCause(), depth++) {
            if (depth > 0) out.append(" <- ");
            out.append(t.getClass().getSimpleName());
            if (t instanceof GoogleJsonResponseException) {
                // Its message holds the request's address, which names items.
                GoogleJsonResponseException g = (GoogleJsonResponseException) t;
                out.append(' ').append(g.getStatusCode()).append(' ').append(DriveStore.reasonOf(g));
            } else if (t.getMessage() != null) {
                out.append(" \"").append(t.getMessage()).append('"');
            }
        }
        for (StackTraceElement at : e.getStackTrace()) {
            if (!at.getClassName().startsWith("org.flexstudios.")) continue;
            out.append(" at ").append(at.getFileName()).append(':').append(at.getLineNumber());
            break;
        }
        return out.toString();
    }

    static String clean(String text) {
        return text.replaceAll("(?:IMG|VID)_[0-9A-Za-z_]+", "(item)")
                .replaceAll("[\\w.+-]+@[\\w-]+\\.[\\w.]+", "(account)")
                .replaceAll("https?://\\S+", "(address)").replace("\n", "; ");
    }

    /** Newest last; empty when nothing has been logged. */
    static synchronized String read(Context context) {
        try {
            return new String(bytes(file(context)), StandardCharsets.UTF_8);
        } catch (Exception nothingYet) {
            return "";
        }
    }

    private static byte[] bytes(File file) throws java.io.IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            return VaultCrypto.readAll(in);
        }
    }
}
