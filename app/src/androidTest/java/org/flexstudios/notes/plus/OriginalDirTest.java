package org.flexstudios.notes.plus;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** Where a photo or video goes back to when it leaves the vault. */
public class OriginalDirTest {

    private static void goes(String to, String from, boolean video) {
        assertEquals(from, to, VaultMedia.originalDir(from, video));
    }

    @Test
    public void backToItsOwnFolderOrTheNearestAllowed() {
        goes("DCIM/Camera", "/storage/emulated/0/DCIM/Camera/a.jpg", false);
        goes("DCIM/Camera", "/storage/1A2B-3C4D/DCIM/Camera/a.jpg", false); // A memory card.
        goes("Pictures/Screenshots", "/storage/emulated/0/Pictures/Screenshots/a.png", false);
        goes("Pictures/Restored", "Pictures/Restored/a.jpg", false);
        goes("Movies/Trip", "/storage/emulated/0/Movies/Trip/a.mp4", true);
        goes("Pictures/Trip", "/storage/emulated/0/Movies/Trip/a.jpg", false);
        goes("Pictures/Download", "/storage/emulated/0/Download/a.jpg", false);
        goes("Pictures/Restored", "/storage/emulated/0/Android/media/x/.Statuses/a.jpg", false);
        goes("Pictures/Restored", "/storage/emulated/0/a.jpg", false);
        goes("Pictures/Restored", "/home/me/Photos/a.jpg", false);
        goes("Pictures/Restored", "C:\\Users\\me\\a.jpg", false);
        goes("Movies/Restored", null, true);
    }
}
