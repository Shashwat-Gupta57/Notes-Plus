package org.flexstudios.notes.plus;

import android.Manifest;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import androidx.exifinterface.media.ExifInterface;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** What the phone's gallery makes of items that leave the vault: their date, their album, their bytes. Emulator only. */
@RunWith(AndroidJUnit4.class)
public class MediaDateDeviceTest {

    private Context context;
    private AppDatabase db;
    private long own, changed;
    private final List<Uri> made = new ArrayList<>();
    private int n;

    @Before
    public void setUp() throws Exception {
        org.junit.Assume.assumeTrue("Emulator only", android.os.Build.HARDWARE.contains("ranchu") && android.os.Build.VERSION.SDK_INT >= 29);
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        db = AppDatabase.getInstance(context);
        if (db.vaultDao().getMainVault() == null) db.vaultDao().insert(new VaultEntity("Main Vault", "PIN", "4321", true, 0));
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        own = f.parse("2019-03-04 05:06:07").getTime();
        changed = f.parse("2015-08-09 10:11:07").getTime();
    }

    @After
    public void tidy() {
        for (Uri uri : made) context.getContentResolver().delete(uri, null, null);
    }

    private static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        for (int k; (k = in.read(b)) > 0; ) out.write(b, 0, k);
        in.close();
        return out.toByteArray();
    }

    private static byte[] asset(String name) throws IOException {
        return read(InstrumentationRegistry.getInstrumentation().getContext().getAssets().open(name));
    }

    private SecretEntity inVault(String asset, String from, long taken, long editedAt) throws Exception {
        boolean video = asset.endsWith(".mp4");
        String name = (video ? "VID_" : "IMG_") + System.currentTimeMillis() + "_test" + (1000 + n++);
        byte[] content = asset(asset);
        VaultCrypto.write(context, new File(VaultMedia.vaultDir(context), name), out -> out.write(content));
        SecretEntity e = new SecretEntity(name, from, taken, System.currentTimeMillis(), video, db.vaultDao().getMainVault().getId());
        e.setDateEditedAt(editedAt);
        db.secretDao().insert(e);
        return db.secretDao().getSecretByFileName(name);
    }

    /** One restored item, as the phone's gallery has it. */
    private final class Out {
        long taken, modified;
        String dir, path;
        byte[] bytes;
    }

    private Out moveBack(SecretEntity e, String dir) throws Exception {
        VaultMedia.restoreToDevice(context, e, dir);
        assertEquals("gone from the vault", null, db.secretDao().getSecretByFileName(e.getFileName()));
        Uri all = e.isVideo() ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        try (Cursor c = context.getContentResolver().query(all, new String[]{"_id", "datetaken", "date_modified", "relative_path", "_data"},
                "owner_package_name=?", new String[]{context.getPackageName()}, "_id DESC")) {
            assertTrue(c.moveToFirst());
            Out out = new Out();
            Uri uri = Uri.withAppendedPath(all, c.getString(0));
            made.add(uri);
            out.taken = c.getLong(1);
            out.modified = c.getLong(2) * 1000;
            out.dir = c.getString(3);
            out.path = c.getString(4);
            out.bytes = read(context.getContentResolver().openInputStream(uri));
            return out;
        }
    }

    private String camera(String file) {
        return "/storage/emulated/0/DCIM/Camera/" + file;
    }

    @Test
    public void anUntouchedPhotoComesBackAsItWasWithItsDate() throws Exception {
        for (String asset : new String[]{"dated.jpg", "plain.jpg", "plain.png", "dated.heic", "dated.mp4"}) {
            Out out = moveBack(inVault(asset, camera("own_" + asset), own, 0), null);
            assertArrayEquals(asset, asset(asset), out.bytes);
            assertEquals(asset, "DCIM/Camera/", out.dir);
            assertEquals(asset + " file date", own, out.modified);
            android.util.Log.i("DATETEST", asset + " taken " + out.taken + " wanted " + own);
            if (asset.equals("dated.jpg") || asset.equals("dated.heic")) assertEquals(asset + " date taken", own, out.taken);
        }
    }

    @Test
    public void aChangedDateIsInsideTheFileToo() throws Exception {
        for (String asset : new String[]{"dated.jpg", "place.jpg", "plain.jpg", "plain.png", "dated.heic", "dated.mp4"}) {
            Out out = moveBack(inVault(asset, camera("new_" + asset), changed, 5), null);
            assertEquals(asset + " file date", changed, out.modified);
            assertEquals(asset + " date taken", changed, out.taken);
            if (asset.endsWith(".mp4")) continue;
            ExifInterface exif = new ExifInterface(new java.io.ByteArrayInputStream(out.bytes));
            assertEquals(asset, "2015:08:09 10:11:07", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL));
            assertNotNull(asset, android.graphics.BitmapFactory.decodeByteArray(out.bytes, 0, out.bytes.length));
            if (asset.equals("place.jpg")) {
                assertNotNull("the test's own photo has one", new ExifInterface(new java.io.ByteArrayInputStream(asset(asset))).getLatLong());
                assertNotNull("the place stays", exif.getLatLong());
                assertEquals("TestCam", exif.getAttribute(ExifInterface.TAG_MAKE));
            }
        }
    }

    @Test
    public void itGoesToTheChosenAlbum() throws Exception {
        assertEquals("Pictures/Trip to Goa/", moveBack(inVault("dated.jpg", camera("a.jpg"), own, 0), "Pictures/Trip to Goa").dir);
        assertEquals("Pictures/Trip to Goa/", moveBack(inVault("dated.mp4", camera("a.mp4"), own, 0), "Pictures/Trip to Goa").dir);
        assertTrue(VaultMedia.albumsOnDevice(context, false).contains("Pictures/Trip to Goa"));
        String whatsapp = "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/";
        assertEquals("Pictures/WhatsApp Images/", moveBack(inVault("plain.jpg", whatsapp + "IMG-20190304-WA0001.jpg", own, 0), null).dir);
        Out pc = moveBack(inVault("plain.jpg", "C:\\Users\\me\\Pictures\\from pc.jpg", own, 0), null);
        assertEquals("Pictures/Restored/", pc.dir);
        assertTrue(pc.path, pc.path.endsWith("/from pc.jpg"));
    }

    @Test
    public void aSharedCopyCarriesTheChangedDate() throws Exception {
        SecretEntity e = inVault("dated.jpg", camera("s.jpg"), changed, 5);
        File copy = VaultMedia.exportForShare(context, e);
        assertEquals("2015:08:09 10:11:07", new ExifInterface(copy).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL));
        assertTrue(copy.delete());
        VaultMedia.erase(context, e);
    }

    /** Another app's photo: its place survives the way in, and one without a date of its own takes its file's. */
    @Test
    public void nothingIsLostOnTheWayIn() throws Exception {
        android.app.UiAutomation ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        String pkg = context.getPackageName();
        for (String p : new String[]{android.os.Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_IMAGES
                : Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.ACCESS_MEDIA_LOCATION}) ui.grantRuntimePermission(pkg, p);
        File from = context.getExternalFilesDir(null);
        for (String asset : new String[]{"place.jpg", "plain.jpg"}) {
            File there = new File(from, asset);
            Files.write(there.toPath(), asset(asset));
            String to = "/sdcard/Pictures/other_" + asset;
            shell(ui, "cp " + there + " " + to);
            shell(ui, "touch -d @" + own / 1000 + " " + to);
            shell(ui, "content call --uri content://media --method scan_file --arg /storage/emulated/0/Pictures/other_" + asset);
            Uri row = null;
            try (Cursor c = context.getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, new String[]{"_id"},
                    "_display_name=?", new String[]{"other_" + asset}, null)) {
                assertTrue(asset + " was scanned", c.moveToFirst());
                row = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getString(0));
            }
            SecretEntity in = VaultMedia.importItem(context, row, db.vaultDao().getMainVault().getId(), null).entity;
            byte[] kept = VaultCrypto.readAll(context, VaultMedia.fileOf(context, in));
            assertArrayEquals(asset, asset(asset), kept);
            assertEquals(asset, own, in.getDateTaken());
            VaultMedia.erase(context, db.secretDao().getSecretByFileName(in.getFileName()));
            shell(ui, "rm " + to);
        }
    }

    private static void shell(android.app.UiAutomation ui, String command) throws IOException {
        ParcelFileDescriptor out = ui.executeShellCommand(command);
        String said = new String(read(new ParcelFileDescriptor.AutoCloseInputStream(out)));
        if (!said.isEmpty()) android.util.Log.i("DATETEST", command + ": " + said);
    }
}
