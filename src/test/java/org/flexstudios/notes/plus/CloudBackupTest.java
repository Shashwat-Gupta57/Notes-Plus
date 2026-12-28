package org.flexstudios.notes.plus;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The vault's whole Drive sync against {@link StandInDrive}: the phone's CloudSyncDeviceTest cases. */
class CloudBackupTest {

    private static final Backup.Progress QUIET = (done, total, message) -> {};

    private StandInDrive drive;
    private VaultStore.Vault main;
    private String realDrive;

    @BeforeEach
    void emptyVault() throws Exception {
        assertTrue(Storage.root().toString().contains("test-home"), "never a real vault");
        VaultStore s = VaultStore.get();
        for (VaultStore.Vault v : s.vaults()) if (v.main) main = v;
        if (main == null) {
            main = new VaultStore.Vault();
            main.name = "Main Vault";
            main.main = true;
            main.lockType = "PIN";
            main.lockHash = VaultCrypto.hashLock("PIN", "4321");
            main.id = s.insertVault(main);
            VaultCrypto.create(main.uuid, "PIN", "4321");
        }
        assertTrue(VaultCrypto.unlock(main.uuid, "PIN", "4321"));
        for (VaultStore.Secret x : s.allSecrets()) VaultMedia.erase(x);
        for (String k : VaultMarks.removedMarks().keySet()) for (int i = 0; i < 3; i++) VaultMarks.confirmed();
        CloudBackup.disconnect();
        try (OutputStream out = VaultCrypto.write(VaultCrypto.dir(), "drive.bin")) {
            out.write(new JSONObject().put("refresh", "vault").put("email", "").toString().getBytes(StandardCharsets.UTF_8));
        }
        Field access = GoogleAuth.class.getDeclaredField("ACCESS");
        access.setAccessible(true);
        @SuppressWarnings("unchecked") Map<String, String[]> tokens = (Map<String, String[]>) access.get(null);
        tokens.put("vault", new String[]{"token", String.valueOf(System.currentTimeMillis() + 3_600_000)});
        drive = new StandInDrive();
        realDrive = System.getProperty("notes.drive");
        System.setProperty("notes.drive", drive.host);
    }

    @AfterEach
    void putBack() throws Exception {
        CloudBackup.disconnect();
        drive.server.stop(0);
        if (realDrive == null) System.clearProperty("notes.drive");
        else System.setProperty("notes.drive", realDrive);
    }

    private static byte[] bytes(int seed, int size) {
        byte[] b = new byte[size];
        new Random(seed).nextBytes(b);
        return b;
    }

    private String add(int n, int size) throws Exception {
        VaultStore.Secret x = new VaultStore.Secret();
        x.fileName = "IMG_" + (1_700_000_000_000L + n) + "_0000000" + n % 10;
        x.vaultId = main.id;
        x.dateTaken = x.dateAdded = n;
        try (OutputStream out = VaultCrypto.write(VaultCrypto.mediaDir(), x.fileName)) {
            out.write(bytes(n, size));
        }
        VaultStore.get().insertSecret(x);
        return x.fileName;
    }

    private static VaultStore.Secret row(String name) {
        for (VaultStore.Secret x : VaultStore.get().allSecrets()) if (name.equals(x.fileName)) return x;
        return null;
    }

    private interface Work {
        void run() throws Exception;
    }

    private int requestsOf(Work work) throws Exception {
        int before = drive.requests.get();
        work.run();
        return drive.requests.get() - before;
    }

    private static void sync() throws Exception {
        CloudBackup.pullThenPush(null, QUIET);
    }

    /** How a new start, or a day later, sees it: nothing looked at yet. */
    private int fresh() throws Exception {
        return requestsOf(CloudBackupTest::sync);
    }

    @Test
    void aChangedDateReachesOtherDevicesAndStays() throws Exception {
        String name = add(1, 1000);
        VaultStore.get().setDateTaken(name, 999, 5); // As the phone's backup says.
        sync();
        VaultStore.get().setDateTaken(name, 1, 0);
        sync();
        assertEquals(999, row(name).dateTaken);
        VaultMedia.erase(row(name));
        sync();
        assertEquals(List.of(999L, 5L), List.of(row(name).dateTaken, row(name).dateEditedAt));
        assertEquals(3, fresh(), "and then nothing more to do");
    }

    @Test
    void backsUpThenDoesNothingThenBringsBack() throws Exception {
        for (int i = 0; i < 12; i++) add(i, 20_000);
        String big = add(50, 9 * 1024 * 1024);
        sync();
        assertEquals(13, drive.in("objects").size());
        assertEquals(2, drive.in("snapshots").size());
        CloudBackup.Known k = CloudBackup.known(VaultStore.get());
        assertEquals(List.of(13, 0, 1), List.of(k.items(), k.waiting(), k.points().size()));
        assertEquals(13, CloudBackup.storedNames().size());
        assertNull(CloudBackup.problem());
        assertEquals(3, fresh(), "nothing changed");

        VaultMedia.remove(row("IMG_1700000000003_00000003"));
        sync();
        k = CloudBackup.known(VaultStore.get());
        assertEquals(List.of(12, 1), List.of(k.items(), k.older()), "what the vaults hold, and what is only kept");
        assertTrue(k.bytes() > 9_000_000 && k.olderBytes() < 30_000);
        for (int i = 0; i < 3; i++) sync();

        String added = add(60, 20_000);
        assertEquals(1, CloudBackup.known(VaultStore.get()).waiting());
        int one = fresh();
        assertTrue(one <= 9, "one photo took " + one);

        for (String name : List.of(added, big)) VaultMedia.erase(row(name));
        sync();
        try (var in = VaultCrypto.read(VaultCrypto.mediaDir().resolve(big))) {
            assertArrayEquals(bytes(50, 9 * 1024 * 1024), in.readAllBytes());
        }
        assertNotNull(row(added));
        assertEquals(4, drive.in("snapshots").size(), "bringing items back makes no restore point");
        String log = SyncLog.read();
        assertTrue(log.contains("Uploaded 13 items") && log.contains(" requests: ") && !log.contains("IMG_"), log);
    }

    @Test
    void aDeletionSticksAndTidyingWaits() throws Exception {
        add(1, 1000);
        String gone = add(2, 1000);
        sync();
        StandInDrive.Item newest = null, aged = null;
        for (StandInDrive.Item i : drive.in("snapshots")) if (i.name.contains("T")) newest = i;
        for (int i = 0; i < 30; i++) {
            aged = new StandInDrive.Item();
            aged.id = "old" + i;
            aged.name = "20250101T0000" + (10 + i) + "Z-1.json";
            aged.mime = newest.mime;
            aged.parent = newest.parent;
            aged.bytes = newest.bytes;
            aged.created = 1_600_000_000_000L;
            drive.items.put(aged.id, aged);
        }
        VaultMedia.remove(row(gone));
        int asked = fresh();
        assertTrue(asked <= 11, "took " + asked);
        for (int i = 0; i < 4; i++) sync();
        assertNull(row(gone));
        assertEquals(3, fresh());
        CloudBackup.tidy();
        assertNull(drive.named(aged.name), "aged out and on no list");
        assertNotNull(drive.named(gone), "an object a kept restore point names stays");
        assertEquals(3, fresh(), "tidying isn't a change");
    }

    @Test
    void aStopMidwayLosesNothingAndNothingGoesUpTwice() throws Exception {
        for (int i = 0; i < 20; i++) add(i, 5000);
        boolean[] stop = {false};
        assertThrows(java.util.concurrent.CancellationException.class, () -> CloudBackup.backup(null, new Backup.Progress() {
            @Override
            public void update(long done, long total, String message) {
                if (done > 30_000) stop[0] = true;
            }

            @Override
            public boolean stopped() {
                return stop[0];
            }
        }));
        int stored = CloudBackup.storedNames().size();
        assertTrue(stored >= 5 && stored < 20, "kept " + stored);
        sync();
        Set<String> names = new HashSet<>();
        for (StandInDrive.Item i : drive.in("objects")) assertTrue(names.add(i.name), "twice: " + i.name);
        assertEquals(20, names.size());
    }

    @Test
    void oneRefusedItemDoesNotStopTheRestAndIsSaid() throws Exception {
        sync();
        for (int i = 0; i < 6; i++) add(i, 1000);
        drive.refuse.set(1);
        assertThrows(IOException.class, CloudBackupTest::sync);
        assertEquals(5, drive.in("objects").size());
        assertTrue(CloudBackup.problem().startsWith("1 item couldn't be uploaded"));
        assertFalse(CloudBackup.needsReconnecting());
        sync();
        assertEquals(6, drive.in("objects").size());
        assertNull(CloudBackup.problem());
    }

    @Test
    void googlesOwnTroubleIsTriedAgainAndRefusedAccessIsSaidAtOnce() throws Exception {
        sync();
        add(1, 1000);
        drive.refuseWith = 503;
        drive.refuse.set(1);
        sync();
        assertEquals(1, drive.in("objects").size());
        add(2, 1000);
        drive.refuseWith = 401;
        drive.refuse.set(1);
        assertThrows(Drive.AuthException.class, CloudBackupTest::sync);
        assertTrue(CloudBackup.needsReconnecting());
    }

    @Test
    void twoFoldersOfOneNameCostNothingAndHideNothing() throws Exception {
        add(1, 1000);
        sync();
        StandInDrive.Item twin = new StandInDrive.Item();
        twin.id = "twin";
        twin.name = "Notes-plus";
        twin.mime = drive.named("Backup").mime;
        twin.parent = "somewhere";
        drive.items.put(twin.id, twin);
        sync();
        assertEquals(3, fresh());
        // Another device writes the list: seen, though nothing changed here.
        StandInDrive.Item list = drive.named("index.json");
        list.bytes = "{\"snapshots\":[]}".getBytes(StandardCharsets.UTF_8);
        assertTrue(fresh() > 3);
    }

    @Test
    void whatAnotherDeviceStoredStays() throws Exception {
        String mine = add(1, 1000), theirs = add(2, 1000);
        sync();
        VaultMedia.erase(row(mine)); // Lost here, not deleted.
        add(3, 1000);
        CloudBackup.backup(null, QUIET);
        List<CloudBackup.Summary> points = CloudBackup.restorePoints(null, QUIET);
        assertEquals(3, points.get(0).itemCount);
        CloudBackup.restore(points.get(0).id, false, QUIET);
        assertNotNull(row(mine));
        assertNotNull(row(theirs));
    }

    @Test
    void anotherDevicesBackupIsSeenAtOnceAndNeverWrittenOver() throws Exception {
        add(1, 1000);
        sync();
        drive.searchLags("index.json");
        Prefs.put("vault_drive_folders", null); // The day's search is due.
        StandInDrive.Item list = drive.named("index.json");
        byte[] mine = list.bytes;
        list.bytes = "{\"snapshots\":[{\"id\":\"20260101T000000Z-1\",\"createdAt\":5,\"itemCount\":7,\"pinned\":true}]}".getBytes(StandardCharsets.UTF_8);
        List<CloudBackup.Summary> points = CloudBackup.restorePoints(null, QUIET);
        assertEquals("20260101T000000Z-1", points.get(0).id, "the list itself is asked, not the search");
        list.bytes = mine;
        sync();

        // This computer is mid-backup when another device publishes.
        add(2, 1000);
        boolean[] done = {false};
        CloudBackup.backup(null, (d, t, message) -> {
            if (!"Finishing".equals(message) || done[0]) return;
            done[0] = true;
            list.bytes = "{\"snapshots\":[{\"id\":\"20260102T000000Z-2\",\"createdAt\":6,\"itemCount\":8,\"pinned\":true}]}".getBytes(StandardCharsets.UTF_8);
        });
        assertTrue(done[0]);
        assertNull(Prefs.get("vault_drive_matched"), "so the next sync doesn't stop at \"nothing changed\"");
        points = CloudBackup.restorePoints(null, QUIET);
        assertTrue(points.size() == 2 && points.get(1).id.equals("20260102T000000Z-2"), "theirs is still on the list");
    }

    private static JSONObject folder(String id, String name, String parent) {
        return new JSONObject().put("id", id).put("name", name).put("mimeType", "application/vnd.google-apps.folder")
                .put("parents", new JSONArray().put(parent));
    }

    @Test
    void ofTwoFoldersTheNewestAndAMissingOneIsNeverGuessed() {
        List<JSONObject> all = new java.util.ArrayList<>(List.of(folder("n", "Notes-plus", "drive"), folder("a", "Saved-Notes", "n"),
                folder("c", "Cloud", "a"), folder("r", "Remote", "c"), folder("b", "Backup", "r"), folder("s", "snapshots", "b"),
                folder("x", "objects", "elsewhere")));
        assertTrue(CloudBackup.folders(all).isEmpty());
        all.add(folder("o", "objects", "b"));
        assertEquals(Map.of("", "b", "objects", "o", "snapshots", "s"), CloudBackup.folders(all));
        all.add(0, folder("o2", "objects", "b")); // The listing is newest first.
        assertEquals("o2", CloudBackup.folders(all).get("objects"));
        all.add(folder("n2", "Notes-plus", "elsewhere"));
        assertTrue(CloudBackup.folders(all).isEmpty());
    }

    @Test
    void anotherDevicesLooksAreNoReasonForAnotherRestorePoint() {
        Snapshot pc = Snapshot.fromJson(new JSONObject("{\"installId\":\"c\",\"vaults\":[{\"uuid\":\"m\",\"name\":\"Main\",\"bgValue\":\"b\"}],\"media\":[{\"fileName\":\"A\"}]}"));
        Snapshot phone = Snapshot.fromJson(new JSONObject("{\"installId\":\"p\",\"vaults\":[{\"uuid\":\"m\",\"name\":\"Mine\",\"bgValue\":\"a\"}],\"lockSettings\":{\"x\":1},\"media\":[{\"fileName\":\"A\"}]}"));
        assertTrue(pc.sameContentAs(phone));
        phone.installId = "c";
        assertFalse(pc.sameContentAs(phone));
        phone.installId = "p";
        phone.media.clear();
        assertFalse(pc.sameContentAs(phone));
        assertFalse(pc.sameContentAs(null));
    }
}
