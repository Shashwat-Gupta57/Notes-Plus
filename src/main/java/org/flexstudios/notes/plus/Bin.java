package org.flexstudios.notes.plus;

import org.json.JSONObject;

import java.io.IOException;

/**
 * Where deleted notes go: off everywhere but the bin, and deleted forever once they've been there the
 * chosen time. A note in it carries {@code trashed} (when), which syncs with the note like
 * {@code hidden}; how long they're kept is one setting for the account, at {@code users/{uid}/bin} =
 * {days, at} (the newest {@code at} wins), kept here too. Hidden notes' bin is inside the hidden view.
 * The same on the phone and the web (bin.js).
 */
final class Bin {

    private Bin() {}

    private static final String PREF_DAYS = "bin_days", PREF_AT = "bin_at";
    /** Days a deleted note stays; 0: no bin, deleting is final. */
    static final int[] DAYS = {0, 14, 30, 90, 180};
    static final String[] LABELS = {"Don't keep them (no bin)", "2 weeks", "30 days", "90 days", "6 months"};
    private static final int DEFAULT = 30;
    private static final long DAY = 24 * 60 * 60 * 1000L;

    /** Whether a note in the bin since {@code trashed} has been there its {@code days}. */
    static boolean expired(long trashed, int days, long now) {
        return trashed > 0 && now - trashed >= days * DAY;
    }

    /** Days it has left there, at least 1 until it goes. */
    static int left(long trashed, int days, long now) {
        return (int) Math.max(1, Math.ceil((trashed + days * DAY - now) / (double) DAY));
    }

    /** A group note is left and a received one removed, as before: only my own notes go to the bin. */
    static boolean takes(NoteEntity n) {
        return n.getGroupId() == null && !n.isReceived();
    }

    static String describe(int days) {
        for (int i = 0; i < DAYS.length; i++) if (DAYS[i] == days) return LABELS[i];
        return days + " days";
    }

    static int days() {
        return Prefs.get(PREF_DAYS) == null ? DEFAULT : (int) Prefs.getLong(PREF_DAYS);
    }

    static boolean on() {
        return days() > 0;
    }

    /** How long they're kept, here and on the account's other devices. Off the FX thread, like the rest. */
    static void setDays(NoteStore s, int days) {
        Prefs.put(PREF_DAYS, days);
        Prefs.put(PREF_AT, System.currentTimeMillis());
        try {
            push();
        } catch (IOException offline) {
            // Sent with the next sync.
        }
        sweep(s);
    }

    /** Into the bin. */
    static void put(NoteStore s, int id) {
        s.setTrashed(id, System.currentTimeMillis());
        NoteSync.schedule();
    }

    static void restore(NoteStore s, int id) {
        s.setTrashed(id, 0);
        NoteSync.schedule();
    }

    /** Deleted forever, with its files. */
    static void remove(NoteStore s, int id) {
        s.setDeleted(id, true);
        s.forget(id);
    }

    /** Whatever has been there its time goes for good. */
    static void sweep(NoteStore s) {
        int days = days();
        long now = System.currentTimeMillis();
        for (NoteEntity n : s.binned()) if (expired(n.getTrashed(), days, now)) remove(s, n.getId());
    }

    /** Signed in, only a sync sweeps: after the account's own setting, which may keep them longer, is known. */
    static void sweepAtStart(NoteStore s) {
        if (Account.uid() == null) sweep(s);
    }

    /** The account's setting, then the sweep. Blocking. */
    static void sync(String uid) throws IOException {
        JSONObject r = Firebase.getObject("users/" + uid + "/bin");
        long mine = Prefs.getLong(PREF_AT), theirs = r == null ? 0 : r.optLong("at");
        if (r != null && r.has("days") && theirs > mine) {
            Prefs.put(PREF_DAYS, r.getInt("days"));
            Prefs.put(PREF_AT, theirs);
        } else if (mine > theirs) {
            push();
        }
        sweep(NoteStore.get());
    }

    private static void push() throws IOException {
        String uid = Account.uid();
        long at = Prefs.getLong(PREF_AT);
        if (uid == null || at == 0) return;
        Firebase.put("users/" + uid + "/bin", new JSONObject().put("days", days()).put("at", at));
    }
}
