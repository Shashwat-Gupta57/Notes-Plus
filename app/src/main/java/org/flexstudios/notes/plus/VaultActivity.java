package org.flexstudios.notes.plus;

import android.content.Intent;
import android.os.Bundle;
import android.view.WindowManager;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;
import java.util.function.Consumer;

/**
 * Base for every screen inside a vault.
 *
 * Owns the three things each of them must do and previously did inconsistently: block
 * screenshots and the recents thumbnail, know which vault is open, and lock again after the
 * auto-lock delay. Only the gallery used to check the delay, so leaving the app from the
 * viewer or settings and coming back an hour later showed the vault without asking.
 */
public abstract class VaultActivity extends AppCompatActivity {

    /** "Immediately" still tolerates rotation and screen-to-screen hops. */
    private static final long MIN_LOCK_DELAY_MS = 2_000;
    /** Longest trip to a picker or share sheet that does not count as leaving the vault. */
    private static final long EXTERNAL_GRACE_MS = 10 * 60_000;

    protected int vaultId = 1;
    private boolean externalActivityExpected;
    private Runnable afterPermission;
    private final ActivityResultLauncher<String[]> mediaPermission = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(), granted -> {
                Runnable then = afterPermission;
                afterPermission = null;
                if (then != null) then.run();
            });

    /** Which hidden space this screen belongs to: "" (gallery) or {@link UnlockActivity#REALM_CHAT}. */
    protected String realm() {
        return "";
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SecurityHelper.applyScreenProtection(getWindow(), this, realm());
        vaultId = getIntent().getIntExtra(UnlockActivity.EXTRA_VAULT_ID, 1);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Re-read: the setting can change on another screen of the same space.
        SecurityHelper.applyScreenProtection(getWindow(), this, realm());
        long away = System.currentTimeMillis() - SecurityHelper.getLastActiveTime(this, realm());
        long limit = Math.max(SecurityHelper.getAutoLockDelay(this, realm()), MIN_LOCK_DELAY_MS);
        if (externalActivityExpected) limit = Math.max(limit, EXTERNAL_GRACE_MS);
        externalActivityExpected = false;

        // A clock set backwards makes "away" negative; treat that as suspicious, not recent.
        if (away > limit || away < 0) {
            relock();
            return;
        }
        SecurityHelper.updateLastActiveTime(this, realm());
    }

    @Override
    protected void onPause() {
        super.onPause();
        SecurityHelper.updateLastActiveTime(this, realm());
    }

    /**
     * Call right before handing off to another app (picker, share sheet, sign-in), so the
     * time spent there is not mistaken for the user walking away.
     */
    protected void expectExternalActivity() {
        externalActivityExpected = true;
    }

    /** Whether the phone's photos can be listed: all of them, or those the user picked for us. */
    protected boolean hasMediaAccess() {
        String[] permissions = android.os.Build.VERSION.SDK_INT >= 34
                ? new String[]{android.Manifest.permission.READ_MEDIA_IMAGES, android.Manifest.permission.READ_MEDIA_VIDEO,
                "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"}
                : android.os.Build.VERSION.SDK_INT >= 33
                ? new String[]{android.Manifest.permission.READ_MEDIA_IMAGES, android.Manifest.permission.READ_MEDIA_VIDEO}
                : new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE};
        for (String p : permissions) {
            if (ContextCompat.checkSelfPermission(this, p) == android.content.pm.PackageManager.PERMISSION_GRANTED) return true;
        }
        return false;
    }

    /** Asks to list the phone's photos, then runs {@code then}, allowed or not. */
    protected void askMediaAccess(Runnable then) {
        afterPermission = then;
        expectExternalActivity();
        mediaPermission.launch(android.os.Build.VERSION.SDK_INT >= 33
                ? new String[]{android.Manifest.permission.READ_MEDIA_IMAGES, android.Manifest.permission.READ_MEDIA_VIDEO}
                : new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE});
    }

    /** Where items leaving the vault go: {@code then} gets a folder, or null for the place each came from. */
    protected void askWhereTo(List<SecretEntity> items, Consumer<String> then) {
        if (items.isEmpty()) return;
        java.util.Set<String> from = new java.util.LinkedHashSet<>();
        boolean videosOnly = true;
        for (SecretEntity item : items) {
            from.add(VaultMedia.originalDir(item.getOriginalPath(), item.isVideo()));
            videosOnly &= item.isVideo();
        }
        String place = from.size() > 1 ? "Where they came from"
                : (items.size() == 1 ? "Where it came from (" : "Where they came from (") + nameOf(from.iterator().next()) + ")";
        if (from.size() == 1 && place.endsWith("(Restored)")) place = "The album “Restored”"; // Where it came from isn't known.
        String first = place;
        boolean videos = videosOnly;
        new MaterialAlertDialogBuilder(this)
                .setTitle(items.size() == 1 ? "Move back to" : "Move " + items.size() + " items back to")
                .setItems(new String[]{first, "An album in your gallery…"}, (d, which) -> {
                    if (which == 0) then.accept(null);
                    else if (hasMediaAccess()) askAlbum(videos, then);
                    else askMediaAccess(() -> askAlbum(videos, then));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void askAlbum(boolean videosOnly, Consumer<String> then) {
        AppDatabase.IO.execute(() -> {
            List<String> albums = VaultMedia.albumsOnDevice(this, videosOnly);
            java.util.Map<String, Integer> named = new java.util.HashMap<>();
            for (String dir : albums) named.merge(nameOf(dir), 1, Integer::sum);
            String[] labels = new String[albums.size() + 1];
            labels[0] = "+ New album";
            for (int i = 0; i < albums.size(); i++) {
                String dir = albums.get(i);
                labels[i + 1] = named.get(nameOf(dir)) > 1 ? nameOf(dir) + "  (" + dir + ")" : nameOf(dir);
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                new MaterialAlertDialogBuilder(this)
                        .setTitle(hasMediaAccess() ? "Album" : "Allow photo access to see your albums here")
                        .setItems(labels, (d, which) -> {
                            if (which > 0) then.accept(albums.get(which - 1));
                            else Prompts.text(this, "New album", null, "Album name", null, Prompts.TEXT, "Move here", name -> {
                                // A folder's name: no slashes, and no dot first, which would hide it.
                                String safe = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").replaceFirst("^[. ]+", "").trim();
                                if (!safe.isEmpty()) then.accept("Pictures/" + safe);
                            }, null);
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            });
        });
    }

    private static String nameOf(String dir) {
        return dir.substring(dir.lastIndexOf('/') + 1);
    }

    /** Drops every vault screen and returns to the notes list, which then asks for the lock. */
    protected void relock() {
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_RELOCK, true)
                .putExtra(UnlockActivity.EXTRA_REALM, realm()));
        finish();
        overridePendingTransition(0, 0);
    }
}
