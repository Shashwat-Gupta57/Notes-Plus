package org.flexstudios.notes.plus;

import android.Manifest;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.IntentCompat;

import java.util.ArrayList;
import java.util.List;

/**
 * "Notes+ vault" in the share menu: photos and videos from another app, on their way to the vault
 * whose lock is entered next ({@link UnlockActivity}), where {@link SecretGalleryActivity} asks for
 * the album and takes them in. Open to every app, so it takes nothing but media that isn't our own.
 */
public class ShareToVaultActivity extends AppCompatActivity {

    /** ArrayList<Uri>: what was shared, carried through the lock screen to the gallery. */
    static final String EXTRA_SHARED = "shared_items";
    private static final int PERMISSION = 1;

    private ArrayList<Uri> items;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!SecurityHelper.isSetupDone(this)) {
            Toast.makeText(this, "Set a lock in Notes+ first, then share again", Toast.LENGTH_LONG).show();
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
            return;
        }
        items = media(getIntent());
        if (items.isEmpty()) {
            Toast.makeText(this, "Only photos and videos can go in the vault", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        // Some galleries share through a provider of their own. The original can then only be found, to
        // offer removing it, by looking for it among the phone's photos.
        String[] wanted = missingPermissions();
        if (wanted.length == 0) unlock();
        else if (savedInstanceState == null) requestPermissions(wanted, PERMISSION);
    }

    @Override
    public void onRequestPermissionsResult(int code, @NonNull String[] permissions, @NonNull int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (!isFinishing()) unlock(); // Refused: they're saved all the same, the originals just stay.
    }

    private String[] missingPermissions() {
        boolean outside = false;
        for (Uri uri : items) outside |= !MediaStore.AUTHORITY.equals(uri.getAuthority());
        List<String> out = new ArrayList<>();
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            out.add(Manifest.permission.WRITE_EXTERNAL_STORAGE); // Removing anything needs it there.
        } else if (outside && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            out.add(Manifest.permission.READ_EXTERNAL_STORAGE);
        } else if (outside) {
            out.add(Manifest.permission.READ_MEDIA_IMAGES);
            out.add(Manifest.permission.READ_MEDIA_VIDEO);
        }
        if (VaultMedia.askForLocation(this)) out.add(Manifest.permission.ACCESS_MEDIA_LOCATION);
        out.removeIf(p -> checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED);
        return out.toArray(new String[0]);
    }

    private ArrayList<Uri> media(Intent intent) {
        List<Uri> shared = new ArrayList<>();
        if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
            List<Uri> all = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri.class);
            if (all != null) shared.addAll(all);
        } else if (Intent.ACTION_SEND.equals(intent.getAction())) {
            shared.add(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri.class));
        }
        ArrayList<Uri> out = new ArrayList<>();
        for (Uri uri : shared) {
            // A path, or one of our own files, would be read with our rights instead of the sender's.
            if (uri == null || !"content".equals(uri.getScheme()) || uri.getAuthority() == null
                    || uri.getAuthority().startsWith(getPackageName()) || out.contains(uri)) continue;
            String type = null;
            try {
                type = getContentResolver().getType(uri);
            } catch (Exception e) {
                AppLog.w("ShareToVault", "No type for a shared item", e);
            }
            if (type == null) type = intent.getType();
            if (type != null && (type.startsWith("image/") || type.startsWith("video/"))) out.add(uri);
        }
        return out;
    }

    private void unlock() {
        try {
            startActivity(forward(new Intent(this, UnlockActivity.class), items));
        } catch (SecurityException e) {
            AppLog.w("ShareToVault", "The sender gave no right to read what it shared", e);
            Toast.makeText(this, "That app didn't let Notes+ open those. Try sharing them from your gallery", Toast.LENGTH_LONG).show();
        }
        finish();
    }

    /** Puts {@code items} on {@code to}, with the right to read them, which each screen passes to the next. */
    static Intent forward(Intent to, ArrayList<Uri> items) {
        ClipData clip = ClipData.newRawUri(null, items.get(0));
        for (int i = 1; i < items.size(); i++) clip.addItem(new ClipData.Item(items.get(i)));
        to.setClipData(clip);
        return to.putParcelableArrayListExtra(EXTRA_SHARED, items).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    static ArrayList<Uri> shared(Intent intent) {
        return IntentCompat.getParcelableArrayListExtra(intent, EXTRA_SHARED, Uri.class);
    }

    // ------------------------------------------------------------- the setting

    /** Whether other apps list "Notes+ vault" when sharing. */
    static boolean offered(Context context) {
        return context.getPackageManager().getComponentEnabledSetting(new ComponentName(context, ShareToVaultActivity.class))
                != PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
    }

    static void offer(Context context, boolean on) {
        context.getPackageManager().setComponentEnabledSetting(new ComponentName(context, ShareToVaultActivity.class),
                on ? PackageManager.COMPONENT_ENABLED_STATE_DEFAULT : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP);
    }
}
