package org.flexstudios.notes.plus;

import com.google.api.services.drive.model.File;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class CloudSyncTest {

    private static final List<String> PATH = Arrays.asList("Notes-plus", "Backup");

    private static File folder(String id, String name, String parent) {
        return new File().setId(id).setName(name).setMimeType("application/vnd.google-apps.folder")
                .setParents(Collections.singletonList(parent));
    }

    private static List<File> backup() {
        return new ArrayList<>(Arrays.asList(folder("n", "Notes-plus", "drive"), folder("b", "Backup", "n"),
                folder("o", "objects", "b"), folder("s", "snapshots", "b"), folder("x", "objects", "elsewhere")));
    }

    @Test
    public void oneListingFindsEveryFolder() {
        Map<String, String> ids = DriveStore.folders(backup(), PATH);
        assertEquals("n", ids.get("root/Notes-plus"));
        assertEquals("b", ids.get("n/Backup"));
        assertEquals("o", ids.get("b/objects"));
        assertEquals("s", ids.get("b/snapshots"));
        assertFalse(ids.containsKey("b/backgrounds"));
    }

    @Test
    public void ofTwoFoldersTheNewestAndAMissingOneIsNeverGuessed() {
        List<File> missing = backup();
        missing.remove(3);
        assertTrue(DriveStore.folders(missing, PATH).isEmpty());
        List<File> twice = backup();
        twice.add(0, folder("o2", "objects", "b")); // The listing is newest first.
        assertEquals("o2", DriveStore.folders(twice, PATH).get("b/objects"));
        twice.add(folder("n2", "Notes-plus", "elsewhere"));
        assertTrue("which of two first folders is in My Drive isn't known here", DriveStore.folders(twice, PATH).isEmpty());
        assertTrue(DriveStore.folders(Collections.<File>emptyList(), PATH).isEmpty());
    }

    @Test
    public void lanesDoEachItemOnce() throws Exception {
        List<Integer> items = new ArrayList<>();
        for (int i = 0; i < 200; i++) items.add(i);
        Set<Integer> seen = ConcurrentHashMap.newKeySet();
        AtomicInteger runs = new AtomicInteger();
        CloudSync.lanes(items, 3, i -> {
            seen.add(i);
            runs.incrementAndGet();
        });
        assertEquals(200, seen.size());
        assertEquals(200, runs.get());
    }

    @Test
    public void lanesStopAtAFailureAndThrowIt() throws Exception {
        List<Integer> items = new ArrayList<>();
        for (int i = 0; i < 1000; i++) items.add(i);
        AtomicInteger runs = new AtomicInteger();
        IOException offline = new IOException("offline");
        try {
            CloudSync.lanes(items, 3, i -> {
                runs.incrementAndGet();
                if (i == 5) throw offline;
                Thread.sleep(1);
            });
            fail();
        } catch (IOException e) {
            assertSame(offline, e);
        }
        assertTrue(runs.get() < 100);
    }

    private static Snapshot snap(String json) throws Exception {
        return Snapshot.fromJson(new JSONObject(json));
    }

    @Test
    public void theSameContentNeedsNoNewRestorePoint() throws Exception {
        Snapshot a = snap("{\"id\":\"1\",\"createdAt\":1,\"device\":\"Phone\",\"media\":[{\"fileName\":\"A\"},{\"fileName\":\"B\"}]}");
        Snapshot b = snap("{\"id\":\"2\",\"createdAt\":2,\"device\":\"PC\",\"media\":[{\"fileName\":\"B\"},{\"fileName\":\"A\"}]}");
        a.media.get(0).originalPath = ""; // Reads back as none.
        assertTrue(a.sameContentAs(b));
        assertFalse(a.sameContentAs(null));
        b.media.get(0).isFavourite = true;
        assertFalse(a.sameContentAs(b));
        assertFalse(a.sameContentAs(snap("{\"media\":[{\"fileName\":\"A\"}]}")));
        // Another device's looks don't make it another backup; its own do.
        Snapshot phone = snap("{\"installId\":\"p\",\"vaults\":[{\"uuid\":\"m\",\"name\":\"Mine\",\"bgValue\":\"/a\"}],\"lockSettings\":{\"x\":1},\"media\":[{\"fileName\":\"A\"}]}");
        Snapshot pc = snap("{\"installId\":\"c\",\"vaults\":[{\"uuid\":\"m\",\"name\":\"Main\",\"bgValue\":\"C:\\\\b\"}],\"lockSettings\":{},\"media\":[{\"fileName\":\"A\"}]}");
        assertTrue(phone.sameContentAs(pc));
        pc.installId = "p";
        assertFalse(phone.sameContentAs(pc));
        Snapshot c = snap("{\"media\":[{\"fileName\":\"A\"},{\"fileName\":\"B\"}],\"removed\":{\"C\":5}}");
        assertFalse(a.sameContentAs(c));
    }

    @Test
    public void theIndexIsOnlyWrittenWhenItDiffers() throws Exception {
        ObjectIndex index = new ObjectIndex();
        index.put(new ObjectIndex.Entry("A", "1", 5, null, 0));
        assertTrue(index.isChanged());
        ObjectIndex read = ObjectIndex.fromJson(index.toJson());
        assertFalse(read.isChanged());
        read.addMissing(index);
        assertFalse(read.isChanged());
        index.put(new ObjectIndex.Entry("B", "2", 5, null, 0));
        read.addMissing(index);
        assertTrue(read.isChanged() && read.contains("B"));
    }

    private static List<Snapshot.Summary> points(int n) {
        List<Snapshot.Summary> out = new ArrayList<>();
        java.util.Calendar at = new java.util.GregorianCalendar(2026, java.util.Calendar.DECEMBER, 25, 12, 0);
        for (int i = 0; i < n; i++) {
            Snapshot.Summary s = new Snapshot.Summary();
            s.id = String.valueOf(i);
            s.createdAt = at.getTimeInMillis();
            out.add(s);
            at.add(java.util.Calendar.DAY_OF_YEAR, -10);
        }
        return out;
    }

    @Test
    public void threeRestorePointsThenMonths() {
        List<Snapshot.Summary> points = points(9); // 25, 15, 5 Dec; 25, 15, 5 Nov; 26, 16, 6 Oct
        assertEquals(3, RestorePoints.latest(points).size());
        Map<String, List<Snapshot.Summary>> older = RestorePoints.older(points);
        assertEquals(2, older.size());
        int all = 0;
        for (List<Snapshot.Summary> month : older.values()) all += month.size();
        assertEquals(6, all);
        // One more than three isn't worth hiding.
        assertEquals(4, RestorePoints.latest(points(4)).size());
        assertTrue(RestorePoints.older(points(4)).isEmpty());
        assertTrue(RestorePoints.older(points(0)).isEmpty());
    }

    @Test
    public void theLogNamesNothing() {
        String line = SyncLog.clean("GET https://www.googleapis.com/drive/v3/files?q=x for IMG_1700000000000_ab12cd34.jpg by me.too@gmail.com");
        assertFalse(line.contains("1700000000000") || line.contains("gmail") || line.contains("googleapis"));
    }
}
