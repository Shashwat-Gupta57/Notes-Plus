package org.flexstudios.notes.plus;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Vaults kept only on this computer: left out of the Drive backup, and of what a sync brings here
 * (never the main vault). This computer's own choice, by vault uuid. The phone's LocalVaults.
 */
final class LocalVaults {

    private static final String PREF = "vault_local_only";

    private LocalVaults() {}

    static Set<String> uuids() {
        String v = Prefs.get(PREF);
        return v == null || v.isEmpty() ? new HashSet<>() : new HashSet<>(Arrays.asList(v.split(",")));
    }

    static boolean contains(String uuid) {
        return uuid != null && uuids().contains(uuid);
    }

    /** What those vaults hold here, as deletions are keyed: never deleted by a sync. */
    static Set<String> keys(VaultStore s) {
        Set<String> local = uuids(), keys = new HashSet<>();
        for (VaultStore.Vault v : s.vaults()) if (local.contains(v.uuid)) keys.addAll(keysOf(s, v));
        return keys;
    }

    private static Set<String> keysOf(VaultStore s, VaultStore.Vault v) {
        Set<String> keys = new HashSet<>();
        keys.add("vault:" + v.uuid);
        for (VaultStore.Album a : s.allAlbums()) if (a.vaultId == v.id) keys.add("album:" + a.uuid);
        for (VaultStore.Secret x : s.secretsFor(v.id)) keys.add(x.fileName);
        return keys;
    }

    /**
     * Kept only here ({@code elsewhere}: and removed from the backup and the other devices at their
     * next sync), or synced again, with everything it holds. Off the FX thread.
     */
    static void set(VaultStore s, VaultStore.Vault v, boolean only, boolean elsewhere) {
        if (v.main || v.uuid == null) return;
        Set<String> all = uuids();
        if (only) all.add(v.uuid);
        else all.remove(v.uuid);
        Prefs.put(PREF, all.isEmpty() ? null : String.join(",", all));
        if (only && !elsewhere) return;
        for (String key : keysOf(s, v)) {
            if (only) VaultMarks.removed(key);
            else VaultMarks.revived(key);
        }
    }
}
