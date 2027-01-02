package org.flexstudios.notes.plus;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** "Notes+ vault" in the right-click menus, and what it passes on. */
class VaultShareTest {

    @TempDir
    Path dir;

    @Test
    void onlyPhotosAndVideosAndOnlyOnce() throws Exception {
        Path photo = Files.writeString(dir.resolve("a b.JPG"), "x"), video = Files.writeString(dir.resolve("c.mp4"), "x");
        Path words = Files.writeString(dir.resolve("notes.txt"), "x"), folder = Files.createDirectory(dir.resolve("folder.jpg"));
        List<Path> media = VaultShare.media(List.of(photo, words, folder, video, photo, dir.resolve("gone.png")));
        assertEquals(List.of(photo, video), media);
        VaultShare.hold(media);
        assertEquals(2, VaultShare.take().size());
        assertTrue(VaultShare.take().isEmpty());
    }

    @Test
    void theRegistryRunsTheProgramWithTheFile() {
        String keys = VaultShare.registry("C:\\Program Files\\Notes+\\Notes+.exe");
        assertTrue(keys.contains("[HKEY_CURRENT_USER\\Software\\Classes\\SystemFileAssociations\\video\\shell\\NotesPlusVault\\command]"));
        assertTrue(keys.contains("@=\"\\\"C:\\\\Program Files\\\\Notes+\\\\Notes+.exe\\\" --vault \\\"%1\\\"\""));
    }

    @Test
    void linuxFileManagersInUseGetItAndLoseItAgain() throws Exception {
        Files.createDirectories(dir.resolve(".local/share/nautilus"));
        Path script = dir.resolve(".local/share/nautilus/scripts/Notes+ vault");
        VaultShare.linux(true, "/home/me/It's/Notes+", dir);
        assertTrue(Files.readString(script).contains("exec '/home/me/It'\\''s/Notes+' --vault \"$@\""));
        VaultShare.linux(false, "", dir);
        assertFalse(Files.exists(script));
    }
}
