package org.flexstudios.notes.plus;

import android.content.Context;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** The vault's Drive sync, whole, against {@link StandInDrive}. Wipes the vault: emulator only. */
@RunWith(AndroidJUnit4.class)
public class CloudSyncDeviceTest {

    private Context context;
    private AppDatabase db;
    private StandInDrive drive;

    @Before
    public void emptyVault() {
        org.junit.Assume.assumeTrue("Emulator only", android.os.Build.FINGERPRINT.contains("sdk_gphone")
                || android.os.Build.HARDWARE.contains("ranchu"));
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        db = AppDatabase.getInstance(context);
        if (db.vaultDao().getMainVault() == null) db.vaultDao().insert(new VaultEntity("Main Vault", "PIN", "4321", true, 0));
        VaultEntity main = db.vaultDao().getMainVault();
        main.setLockType("PIN");
        main.setLockValue("4321");
        db.vaultDao().update(main);
        for (SecretEntity s : db.secretDao().getAllSecretsDirect()) VaultMedia.erase(context, s);
        File[] files = VaultMedia.vaultDir(context).listFiles();
        if (files != null) for (File f : files) f.delete();
        SecurityHelper.getAppPrefs(context).edit().remove("vault_marks").remove("drive_last_tidy").commit();
        CloudSync.clearBaseline(context);
        for (String dir : new String[] {"cloudstage", "clouddocs"}) new File(context.getCacheDir(), dir).delete();
        drive = new StandInDrive();
    }

    private CloudSync sync() {
        return new CloudSync(context, new DriveStore(context, drive, request -> {}, true));
    }

    private static byte[] bytes(int seed, int size) {
        byte[] b = new byte[size];
        new Random(seed).nextBytes(b);
        return b;
    }

    private String add(int n, int size) throws Exception {
        String name = "IMG_" + (1_700_000_000_000L + n) + "_0000000" + (n % 10);
        byte[] content = bytes(n, size);
        VaultCrypto.write(context, new File(VaultMedia.vaultDir(context), name), out -> out.write(content));
        db.secretDao().insert(new SecretEntity(name, null, n, n, false, db.vaultDao().getMainVault().getId()));
        return name;
    }

    /** What a phone that lost its files (not its key) looks like. */
    private void loseLocally(String name) {
        VaultMedia.erase(context, db.secretDao().getSecretByFileName(name));
    }

    private int requestsOf(Work work) throws Exception {
        int before = drive.requests.get();
        work.run();
        return drive.requests.get() - before;
    }

    private interface Work {
        void run() throws Exception;
    }

    @Test
    public void backsUpThenDoesNothingThenBringsBack() throws Exception {
        for (int i = 0; i < 12; i++) add(i, 30_000);
        String big = add(50, 11 * 1024 * 1024); // More than one chunk.
        sync().pullThenPush(null);
        assertEquals(13, drive.in("objects").size());
        assertEquals(2, drive.in("snapshots").size()); // The list and one restore point.
        assertEquals(13, CloudSync.storedNames(context).size());
        assertEquals(0, CloudSync.known(context).plan.toUpload.size());
        assertEquals(1, CloudSync.known(context).points.size());

        assertEquals("nothing changed: each list asked, no more", 3, requestsOf(() -> sync().pullThenPush(null)));
        assertEquals(6, requestsOf(() -> sync().backup(sync().plan(), CloudSync.Resolution.MERGE, null)));

        String added = add(60, 30_000);
        assertEquals(1, CloudSync.known(context).plan.toUpload.size());
        int one = requestsOf(() -> sync().pullThenPush(null));
        Log.i("SYNCTEST", "one new photo: " + one + " requests");
        assertTrue("one photo took " + one, one <= 10);
        assertEquals(3, drive.in("snapshots").size());

        loseLocally(added);
        loseLocally(big);
        sync().pullThenPush(null);
        assertArrayEquals(bytes(50, 11 * 1024 * 1024), VaultCrypto.readAll(context, new File(VaultMedia.vaultDir(context), big)));
        assertNotNull(db.secretDao().getSecretByFileName(added));
        assertEquals("bringing items back makes no restore point", 3, drive.in("snapshots").size());
    }

    @Test
    public void aChangedDateReachesOtherDevicesAndStays() throws Exception {
        String name = add(1, 1000);
        sync().pullThenPush(null);
        db.secretDao().setDateTaken(name, 999, 5);
        sync().pullThenPush(null);
        db.secretDao().setDateTaken(name, 1, 0); // As a device that hasn't heard of it.
        sync().pullThenPush(null);
        assertEquals(999, db.secretDao().getSecretByFileName(name).getDateTaken());
        loseLocally(name);
        sync().pullThenPush(null);
        assertEquals(999, db.secretDao().getSecretByFileName(name).getDateTaken());
        assertEquals(5, db.secretDao().getSecretByFileName(name).getDateEditedAt());
        assertEquals("and then nothing more to do", 3, requestsOf(() -> sync().pullThenPush(null)));
    }

    @Test
    public void aDeletionReachesTheBackupAndIsNotUndone() throws Exception {
        add(1, 1000);
        String gone = add(2, 1000);
        sync().pullThenPush(null);
        VaultMedia.remove(context, db.secretDao().getSecretByFileName(gone));
        sync().pullThenPush(null);
        assertNull(db.secretDao().getSecretByFileName(gone));
        assertFalse(new File(VaultMedia.vaultDir(context), gone).exists());
        for (int i = 0; i < 4; i++) sync().pullThenPush(null);
        assertTrue(VaultMarks.removedMarks(context).isEmpty());
        assertEquals(3, requestsOf(() -> sync().pullThenPush(null)));
        assertNull(db.secretDao().getSecretByFileName(gone));
        assertEquals("an older restore point still names it", 2, drive.in("objects").size());
    }

    @Test
    public void refusedAccessIsSaidAtOnce() throws Exception {
        add(1, 1000);
        drive.refusal = (n, method, url) -> new com.google.api.client.googleapis.extensions.android.gms.auth.GoogleAuthIOException(
                new com.google.android.gms.auth.GoogleAuthException("BadAuthentication")) {};
        long started = System.currentTimeMillis();
        try {
            sync().pullThenPush(null);
            fail();
        } catch (DriveStore.AuthException expected) {
            assertTrue(System.currentTimeMillis() - started < 2000);
        }
        assertEquals(1, drive.requests.get());
    }

    @Test
    public void aStopMidwayLosesNothing() throws Exception {
        for (int i = 0; i < 20; i++) add(i, 5000);
        CloudSync.Progress stopAfterSix = new CloudSync.Progress() {
            volatile int done;

            @Override public void onStage(String message) {}

            @Override public void onItem(int now, int total, long bytesDone, long bytesTotal) {
                done = now;
            }

            @Override public boolean isStopped() {
                return done >= 6;
            }
        };
        try {
            sync().pullThenPush(stopAfterSix);
            fail();
        } catch (java.io.InterruptedIOException expected) {
            // Stopped.
        }
        int stored = CloudSync.storedNames(context).size();
        assertTrue("kept " + stored, stored >= 6 && stored < 20);
        int before = drive.uploads.get();
        sync().pullThenPush(null);
        Set<String> names = new HashSet<>();
        for (StandInDrive.Item i : drive.in("objects")) assertTrue("twice: " + i.name, names.add(i.name));
        assertEquals(20, names.size());
        assertTrue(drive.uploads.get() - before <= 20 - stored + 5);
    }

    @Test
    public void whatAnotherDeviceStoredStays() throws Exception {
        String mine = add(1, 1000), theirs = add(2, 1000);
        sync().pullThenPush(null);
        // The other phone's view: it only ever had its own item, and backs up a third.
        loseLocally(mine);
        add(3, 1000);
        sync().backup(sync().plan(), CloudSync.Resolution.MERGE, null);
        List<Snapshot.Summary> points = sync().listRestorePoints();
        assertEquals(3, points.get(0).itemCount);
        sync().restore(points.get(0).id, false, "4321", null);
        assertNotNull(db.secretDao().getSecretByFileName(mine));
        assertNotNull(db.secretDao().getSecretByFileName(theirs));
    }

    @Test
    public void oneRefusedItemDoesNotStopTheRest() throws Exception {
        sync().pullThenPush(null); // The keyring is up; the next upload is an item.
        for (int i = 0; i < 6; i++) add(i, 1000);
        drive.badUploads.set(1);
        CloudSync sync = sync();
        sync.pullThenPush(null);
        assertEquals(1, sync.failedItems);
        assertEquals(5, drive.in("objects").size());
        sync().pullThenPush(null);
        assertEquals(6, drive.in("objects").size());
    }

    /** The first sync after an update, over a month of restore points: nobody waits for those to be read. */
    @Test
    public void tidyingIsLeftForLater() throws Exception {
        for (int i = 0; i < 5; i++) add(i, 1000);
        sync().pullThenPush(null);
        String gone = add(9, 1000);
        sync().pullThenPush(null);
        String folder = drive.named("snapshots").id;
        StandInDrive.Item newest = null, aged = null;
        for (StandInDrive.Item i : drive.in("snapshots")) if (i.name.contains("T")) newest = i;
        for (int i = 0; i < 30; i++) { // On Drive, but on no list: aged out.
            aged = new StandInDrive.Item();
            aged.id = "old" + i;
            aged.name = "20250101T0000" + (10 + i) + "Z-1.json";
            aged.mime = newest.mime;
            aged.parent = folder;
            aged.bytes = newest.bytes;
            aged.created = 1_700_000_000_000L;
            drive.items.put(aged.id, aged);
        }
        VaultMedia.remove(context, db.secretDao().getSecretByFileName(gone));
        DriveStore.forgetKept(context);
        SecurityHelper.getAppPrefs(context).edit().remove("drive_matched").remove("drive_keyring").commit();

        CloudSync first = sync();
        int asked = requestsOf(() -> first.pullThenPush(null));
        Log.i("SYNCTEST", "first after an update: " + asked + " requests (" + first.laps() + ")");
        assertTrue("took " + asked, asked <= 14);
        assertTrue(CloudSync.tidyIsDue(context));

        sync().tidy();
        assertNull("aged out and on no list", drive.named(aged.name));
        assertNotNull("an object a kept restore point names stays", drive.named(gone));
        assertFalse(CloudSync.tidyIsDue(context));
        for (int i = 0; i < 3; i++) sync().pullThenPush(null);
        assertEquals(3, requestsOf(() -> sync().pullThenPush(null)));
        sync().tidy();
        assertEquals("tidying isn't a change", 3, requestsOf(() -> sync().pullThenPush(null)));
    }

    /** Two folders of one name on the path: found once the long way, then as quick as ever, and never blind to a change. */
    @Test
    public void twoFoldersOfOneNameCostNothing() throws Exception {
        add(1, 1000);
        sync().pullThenPush(null);
        StandInDrive.Item twin = new StandInDrive.Item();
        twin.id = "twin";
        twin.name = "Notes-plus";
        twin.mime = drive.named("Backup").mime;
        twin.parent = "somewhere";
        drive.items.put(twin.id, twin);
        sync().pullThenPush(null);
        assertEquals(3, requestsOf(() -> sync().pullThenPush(null)));
        add(2, 1000);
        int one = requestsOf(() -> sync().pullThenPush(null));
        assertTrue("one photo took " + one, one <= 10);
        // Another device writes the list: seen, though nothing changed here.
        StandInDrive.Item list = drive.named("index.json");
        list.bytes = java.util.Arrays.copyOf(list.bytes, list.bytes.length);
        DriveStore other = new DriveStore(context, drive, request -> {}, true);
        other.look(Arrays.asList("objects_index.json"), Arrays.asList("index.json"));
        other.writeEncrypted("index.json", list.parent, new org.json.JSONObject().put("snapshots", new org.json.JSONArray()));
        assertTrue(requestsOf(() -> sync().pullThenPush(null)) > 3);
    }

    /** Drive's search can lag behind what another device wrote; and two devices can back up at once. */
    @Test
    public void anotherDevicesBackupIsSeenAtOnceAndNeverWrittenOver() throws Exception {
        add(1, 1000);
        sync().pullThenPush(null);
        drive.searchLags();
        SecurityHelper.getAppPrefs(context).edit().remove("drive_folders").commit(); // The day's search is due.
        StandInDrive.Item list = drive.named("index.json");
        DriveStore other = new DriveStore(context, drive, request -> {}, true);
        org.json.JSONObject theirs = new org.json.JSONObject().put("id", "20260101T000000Z-1").put("createdAt", 5L).put("itemCount", 7).put("pinned", true);
        org.json.JSONArray both = other.readEncrypted("index.json", list.parent, VaultCrypto.localResolver(context, null)).getJSONArray("snapshots").put(theirs);
        other.writeEncrypted("index.json", list.parent, new org.json.JSONObject().put("snapshots", both));
        assertEquals("the list itself is asked, not the search", 2, sync().listRestorePoints().size());

        // This phone is mid-backup when the other publishes.
        add(2, 1000);
        boolean[] done = {false};
        sync().backup(sync().plan(), CloudSync.Resolution.MERGE, new CloudSync.Progress() {
            @Override public void onStage(String message) {
                if (!"Finishing".equals(message) || done[0]) return;
                done[0] = true;
                try {
                    both.put(new org.json.JSONObject().put("id", "20260102T000000Z-2").put("createdAt", 6L).put("itemCount", 8).put("pinned", true));
                    other.writeEncrypted("index.json", list.parent, new org.json.JSONObject().put("snapshots", both));
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }

            @Override public void onItem(int now, int total, long bytesDone, long bytesTotal) {}
        });
        assertTrue(done[0]);
        assertFalse("so the next sync doesn't stop at \"nothing changed\"", SecurityHelper.getAppPrefs(context).contains("drive_matched"));
        java.util.Set<String> ids = new HashSet<>();
        for (Snapshot.Summary p : sync().listRestorePoints()) ids.add(p.id);
        assertTrue("theirs is still on the list", ids.contains("20260102T000000Z-2") && ids.size() == 4);
    }

    /** With the delay a phone's connection has: figures for the log, no assertion on the clock. */
    @Test
    public void timings() throws Exception {
        for (int i = 0; i < 12; i++) add(i, 20_000);
        drive.latencyMs = 700;
        for (String what : Arrays.asList("first 12", "nothing new", "nothing new", "one new")) {
            if (what.equals("one new")) add(100, 20_000);
            long t = System.currentTimeMillis();
            CloudSync sync = sync();
            int n = requestsOf(() -> sync.pullThenPush(null));
            Log.i("SYNCTEST", what + ": " + n + " requests, " + (System.currentTimeMillis() - t) + " ms (" + sync.laps() + ")");
        }
    }
}
