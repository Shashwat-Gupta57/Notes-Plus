package org.flexstudios.notes.plus;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * "Notes+ vault" where files are: right-click a photo or video, or Send to for several at once (Windows runs a
 * right-click command once per file, Send to once for all). In Linux file managers it's a script (Files, Nemo) or
 * a service menu (Dolphin). They start Notes+ with {@link #FLAG} and the files; {@link NotesApp#shareToVault} asks
 * for the lock, then {@link GalleryView} for the album, as the phone's ShareToVaultActivity does.
 *
 * It's put there for this user by the app itself, not Setup, so the ZIP and the AppImage have it too.
 */
final class VaultShare {

    private VaultShare() {}

    static final String FLAG = "--vault";
    /** Off is "false"; what was put in the menus, and for which program, is in the other. */
    private static final String PREF = "share_menu", PREF_DONE = "share_menu_done";
    private static final String NAME = "Notes+ vault";
    private static final long WAIT_MS = 5 * 60_000;

    // ------------------------------------------------------------- the files

    private static List<File> waiting = List.of();
    private static long since;

    /** Kept until a vault opens (not for long: a lock screen left is a change of mind). */
    static void hold(List<Path> files) {
        waiting = files.stream().map(Path::toFile).toList();
        since = System.currentTimeMillis();
    }

    /** What's waiting to go in, once. */
    static List<File> take() {
        List<File> out = System.currentTimeMillis() - since < WAIT_MS ? waiting : List.of();
        waiting = List.of();
        return out;
    }

    /** The photos and videos among {@code paths}. */
    static List<Path> media(List<Path> paths) {
        return paths.stream().filter(p -> VaultMedia.isMedia(p.toString()) && Files.isRegularFile(p)).distinct().toList();
    }

    // -------------------------------------------------------------- the menus

    static boolean offered() {
        return !"false".equals(Prefs.get(PREF));
    }

    static void offer(boolean on) {
        Prefs.put(PREF, String.valueOf(on));
        updateLater();
    }

    /** Whether this copy of Notes+ can be put in a menu (not one run from an IDE). */
    static boolean possible() {
        return program() != null;
    }

    static void updateLater() {
        Thread t = new Thread(() -> {
            try {
                update();
            } catch (Exception e) {
                System.getLogger("VaultShare").log(System.Logger.Level.WARNING, "The right-click menu wasn't changed", e);
            }
        }, "np-share-menu");
        t.setDaemon(true);
        t.start();
    }

    /** Puts it in the menus, or takes it out; nothing to do when that's how it is already. */
    private static synchronized void update() throws Exception {
        String program = program();
        if (program == null || !Vault.isSetupDone()) return;
        boolean on = offered();
        String done = on + "|" + program;
        Path sendTo = Updates.LINUX ? null : sendTo();
        // An uninstall takes it out behind our back.
        if (done.equals(Prefs.get(PREF_DONE)) && (!on || sendTo == null || Files.exists(sendTo))) return;
        if (Updates.LINUX) linux(on, program, Path.of(System.getProperty("user.home")));
        else if (on) windows(program);
        else removeFromWindows();
        Prefs.put(PREF_DONE, done);
    }

    private static String program() {
        if (Updates.LINUX) {
            String appImage = System.getenv("APPIMAGE");
            if (appImage != null && !appImage.isBlank()) return appImage;
            String self = ProcessHandle.current().info().command().orElse("");
            return self.endsWith("/bin/Notes+") ? self : null;
        }
        Path image = Setup.selfImage();
        return image == null ? null : image.resolve(Setup.APP_EXE).toString();
    }

    private static final String[] KINDS = {"image", "video"};

    private static String verb(String root, String kind) {
        return root + "\\Software\\Classes\\SystemFileAssociations\\" + kind + "\\shell\\NotesPlusVault";
    }

    private static Path sendTo() {
        String data = System.getenv("APPDATA");
        return data == null ? null : Path.of(data, "Microsoft", "Windows", "SendTo", NAME + ".lnk");
    }

    /** The right-click entry's registry file. */
    static String registry(String program) {
        StringBuilder r = new StringBuilder();
        for (String kind : KINDS) {
            Setup.key(r, verb("HKEY_CURRENT_USER", kind));
            r.append("@=").append(Setup.quote(NAME)).append("\r\n");
            Setup.str(r, "Icon", program + ",0");
            Setup.str(r, "MultiSelectModel", "Single"); // Several: Send to.
            Setup.key(r, verb("HKEY_CURRENT_USER", kind) + "\\command");
            r.append("@=").append(Setup.quote("\"" + program + "\" " + FLAG + " \"%1\"")).append("\r\n");
        }
        return r.toString();
    }

    private static void windows(String program) throws Exception {
        Setup.importRegistry(registry(program));
        Path link = sendTo();
        if (link != null) Setup.shortcut(link, Path.of(program).getParent(), true, FLAG);
    }

    /** Also run by the uninstaller. */
    static void removeFromWindows() throws Exception {
        for (String kind : KINDS) Setup.run("reg", "delete", verb("HKCU", kind), "/f");
        Path link = sendTo();
        if (link != null) Files.deleteIfExists(link);
    }

    /** For the file managers this home has used (or that are installed). */
    static void linux(boolean on, String program, Path home) throws IOException {
        Path share = home.resolve(".local/share");
        String script = "#!/bin/sh\nexec '" + program.replace("'", "'\\''") + "' " + FLAG + " \"$@\"\n";
        String service = "[Desktop Entry]\nType=Service\nServiceTypes=KonqPopupMenu/Plugin\nX-KDE-ServiceTypes=KonqPopupMenu/Plugin\n"
                + "MimeType=image/*;video/*;\nActions=vault;\n\n[Desktop Action vault]\nName=" + NAME + "\nIcon=notes-plus\n"
                + "Exec=\"" + program + "\" " + FLAG + " %F\n";
        write(on, share.resolve("nautilus/scripts/" + NAME), script, share.resolve("nautilus"), "nautilus");
        write(on, share.resolve("nemo/scripts/" + NAME), script, share.resolve("nemo"), "nemo");
        write(on, share.resolve("kio/servicemenus/notes-plus-vault.desktop"), service, share.resolve("dolphin"), "dolphin");
    }

    private static void write(boolean on, Path file, String text, Path used, String manager) throws IOException {
        if (!on) {
            Files.deleteIfExists(file);
            return;
        }
        if (!Files.isDirectory(used) && !Files.exists(Path.of("/usr/bin", manager))) return;
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
        if (!file.toFile().setExecutable(true, true)) throw new IOException("Couldn't make " + file + " runnable");
    }
}
