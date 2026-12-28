package org.flexstudios.notes.plus;

import androidx.exifinterface.media.ExifInterface;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Writes the date a photo or video says it was taken into the file itself: a photo's EXIF, a video's
 * movie header. Only for items whose date was changed by hand; any other leaves the vault byte for byte
 * as it came. Only ever given a decrypted copy, never a vault file.
 */
final class MediaDate {

    /** Seconds from 1904, where MP4 counts from, to 1970. */
    private static final long MP4_EPOCH = 2_082_844_800L;

    private MediaDate() {}

    static void write(File file, boolean video, long taken) throws IOException {
        if (video) writeVideo(file, taken);
        else writePhoto(file, taken);
    }

    private static void writePhoto(File file, long taken) throws IOException {
        String date = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(new Date(taken));
        // With its time zone, or Android guesses one from the GPS time or the file's.
        String zone = new SimpleDateFormat("XXX", Locale.US).format(new Date(taken));
        if (zone.equals("Z")) zone = "+00:00";
        String[] dates = {ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED, ExifInterface.TAG_DATETIME};
        String[] zones = {ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_DIGITIZED, ExifInterface.TAG_OFFSET_TIME};
        ExifInterface exif = new ExifInterface(file);
        if (savable(file)) {
            for (String tag : dates) exif.setAttribute(tag, date);
            for (String tag : zones) exif.setAttribute(tag, zone);
            exif.saveAttributes();
            return;
        }
        // HEIC and the like can't be saved, but a date is always as long as another: written over the old one.
        boolean done = false;
        try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
            for (String tag : dates) done |= overwrite(out, exif, tag, date);
            for (String tag : zones) overwrite(out, exif, tag, zone);
        }
        if (!done) throw new IOException("This kind of photo has no date to change");
    }

    private static boolean overwrite(RandomAccessFile out, ExifInterface exif, String tag, String value) throws IOException {
        long[] range = exif.getAttributeRange(tag);
        String was = exif.getAttribute(tag);
        if (range == null || was == null || was.length() != value.length() || range[1] < value.length()) return false;
        byte[] there = new byte[value.length()];
        out.seek(range[0]);
        out.readFully(there);
        if (!was.equals(new String(there, StandardCharsets.US_ASCII))) return false; // Not where it was said to be.
        out.seek(range[0]);
        out.write(value.getBytes(StandardCharsets.US_ASCII));
        return true;
    }

    /** JPEG, PNG or WebP: what ExifInterface can save. */
    private static boolean savable(File file) throws IOException {
        byte[] b = new byte[12];
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            if (in.length() < b.length) return false;
            in.readFully(b);
        }
        String text = new String(b, StandardCharsets.ISO_8859_1);
        return (b[0] == (byte) 0xFF && b[1] == (byte) 0xD8) || text.startsWith("\u0089PNG")
                || (text.startsWith("RIFF") && text.startsWith("WEBP", 8));
    }

    /** MP4, MOV and 3GP: the creation time in moov/mvhd, a number of fixed size. */
    static void writeVideo(File file, long taken) throws IOException {
        long seconds = taken / 1000 + MP4_EPOCH;
        try (RandomAccessFile f = new RandomAccessFile(file, "rw")) {
            long at = 0, end = f.length();
            while (at + 8 <= end) {
                f.seek(at);
                long size = f.readInt() & 0xFFFFFFFFL;
                int type = f.readInt();
                long body = at + 8;
                if (size == 1) {
                    size = f.readLong();
                    body += 8;
                } else if (size == 0) {
                    size = end - at;
                }
                if (size < body - at || size > end - at) break; // Not a box: a different kind of file, or a broken one.
                if (type == 0x6D6F6F76) { // moov: what's next is inside it.
                    end = at + size;
                    at = body;
                    continue;
                }
                if (type == 0x6D766864) { // mvhd
                    f.seek(body);
                    int version = f.readByte();
                    f.seek(body + 4);
                    if (version == 1) f.writeLong(seconds);
                    else f.writeInt((int) seconds);
                    return;
                }
                at += size;
            }
        }
        throw new IOException("This kind of video has no date to change");
    }
}
