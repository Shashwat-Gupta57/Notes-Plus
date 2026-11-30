package org.flexstudios.notes.plus;

import android.content.Context;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Vaults kept only on this phone: left out of the Drive backup, and of what a sync brings here
 * (never the main vault). This phone's own choice, by vault uuid. The same rules on the desktop and
 * the web ({@link Snapshot#keepOut}).
 */
final class LocalVaults {

    private static final String PREF = "vault_local_only";

    private LocalVaults() {}

    static Set<String> uuids(Context context) {
        return new HashSet<>(SecurityHelper.getAppPrefs(context).getStringSet(PREF, Collections.<String>emptySet()));
    }

    static boolean contains(Context context, String uuid) {
        return uuid != null && uuids(context).contains(uuid);
    }

    /** What those vaults hold here, as deletions are keyed: never deleted by a sync. Background thread. */
    static Set<String> keys(Context context) {
        Set<String> keys = new HashSet<>();
        for (String uuid : uuids(context)) {
            VaultEntity v = AppDatabase.getInstance(context).vaultDao().getVaultByUuid(uuid);
            if (v != null) keys.addAll(keysOf(context, v));
        }
        return keys;
    }

    private static Set<String> keysOf(Context context, VaultEntity v) {
        AppDatabase db = AppDatabase.getInstance(context);
        Set<String> keys = new HashSet<>();
        keys.add("vault:" + v.getUuid());
        for (AlbumEntity a : db.albumDao().getAlbumsForVaultDirect(v.getId())) keys.add("album:" + a.getUuid());
        for (SecretEntity s : db.secretDao().getSecretsForVaultDirect(v.getId())) keys.add(s.getFileName());
        return keys;
    }

    /**
     * Kept only here ({@code elsewhere}: and removed from the backup and the other devices at their
     * next sync), or synced again, with everything it holds. Background thread.
     */
    static void set(Context context, VaultEntity v, boolean only, boolean elsewhere) {
        if (v.isMain() || v.getUuid() == null) return;
        Set<String> all = uuids(context);
        if (only) all.add(v.getUuid());
        else all.remove(v.getUuid());
        SecurityHelper.getAppPrefs(context).edit().putStringSet(PREF, all).commit();
        if (only && !elsewhere) return;
        for (String key : keysOf(context, v)) {
            if (only) VaultMarks.removed(context, key);
            else VaultMarks.revived(context, key);
        }
    }
}
