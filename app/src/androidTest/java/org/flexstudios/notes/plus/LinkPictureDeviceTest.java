package org.flexstudios.notes.plus;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.util.Base64;

import androidx.exifinterface.media.ExifInterface;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** The copy of a picture that goes with a share link. */
@RunWith(AndroidJUnit4.class)
public class LinkPictureDeviceTest {

    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    private File picture(String name, int w, int h, int colour, Bitmap.CompressFormat format) throws Exception {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        b.eraseColor(colour);
        File f = new File(context.getCacheDir(), name);
        try (FileOutputStream out = new FileOutputStream(f)) {
            b.compress(format, 90, out);
        }
        return f;
    }

    private static byte[] bytes(String uri) {
        assertTrue(uri.startsWith("data:image/jpeg;base64,") && uri.length() <= 700_000);
        return Base64.decode(uri.substring(uri.indexOf(',') + 1), Base64.DEFAULT);
    }

    @Test
    public void aCameraPhotoIsSmallUprightAndSaysNothingElse() throws Exception {
        File photo = picture("camera.jpg", 4000, 3000, Color.BLUE, Bitmap.CompressFormat.JPEG);
        ExifInterface exif = new ExifInterface(photo);
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(ExifInterface.ORIENTATION_ROTATE_90));
        exif.setLatLong(12.5, 77.25);
        exif.saveAttributes();
        byte[] jpeg = bytes(ShareLinks.small(context, photo));
        Bitmap b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        assertEquals(1280, b.getHeight());
        assertEquals(960, b.getWidth());
        assertNull(new ExifInterface(new ByteArrayInputStream(jpeg)).getLatLong());
        assertTrue(photo.delete());
    }

    @Test
    public void aSmallClearOneStaysItsSizeOnWhite() throws Exception {
        File clear = picture("clear.png", 300, 200, Color.TRANSPARENT, Bitmap.CompressFormat.PNG);
        byte[] jpeg = bytes(ShareLinks.small(context, clear));
        Bitmap b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        assertEquals(300, b.getWidth());
        assertTrue(Color.red(b.getPixel(150, 100)) > 250);
        assertTrue(clear.delete());
        File words = new File(context.getCacheDir(), "words.jpg");
        Files.write(words.toPath(), "not a picture".getBytes());
        assertNull(ShareLinks.small(context, words));
        assertTrue(words.delete());
    }
}
