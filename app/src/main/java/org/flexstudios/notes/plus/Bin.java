package org.flexstudios.notes.plus;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.android.gms.tasks.Tasks;
import com.google.firebase.database.DataSnapshot;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Where deleted notes go: off everywhere but the bin, and deleted forever once they've been there the
 * chosen time. A note in it carries {@code trashed} (when), which syncs with the note like
 * {@code hidden}; how long they're kept is one setting for the account, at {@code users/{uid}/bin} =
 * {days, at} (the newest {@code at} wins), kept here too. Hidden notes' bin is inside the hidden view.
 * The same on the desktop and the web (bin.js).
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

    private static SharedPreferences prefs(Context c) {
        return SecurityHelper.getAppPrefs(c);
    }

    static int days(Context c) {
        return prefs(c).getInt(PREF_DAYS, DEFAULT);
    }

    static boolean on(Context c) {
        return days(c) > 0;
    }

    /** How long they're kept, here and on the account's other devices. Background thread. */
    static void setDays(Context c, int days) {
        prefs(c).edit().putInt(PREF_DAYS, days).putLong(PREF_AT, System.currentTimeMillis()).apply();
        push(c);
        sweep(c);
    }

    /** Into the bin. Background thread, like the rest. */
    static void put(Context c, NoteEntity n) {
        AppDatabase.getInstance(c).noteDao().setTrashed(n.getId(), System.currentTimeMillis());
        changed(c);
    }

    static void restore(Context c, NoteEntity n) {
        AppDatabase.getInstance(c).noteDao().setTrashed(n.getId(), 0);
        changed(c);
    }

    /** Deleted forever, with its files. */
    static void remove(Context c, NoteEntity n) {
        AppDatabase.getInstance(c).noteDao().setDeleted(n.getId(), true);
        NoteSync.forget(c, n);
    }

    private static void changed(Context c) {
        ChecklistWidget.refresh(c); // Reminders too.
        NoteSync.schedule(c);
    }

    /** Whatever has been there its time goes for good. */
    static void sweep(Context c) {
        int days = days(c);
        long now = System.currentTimeMillis();
        for (NoteEntity n : AppDatabase.getInstance(c).noteDao().binned()) if (expired(n.getTrashed(), days, now)) remove(c, n);
    }

    /** Signed in, only a sync sweeps: after the account's own setting, which may keep them longer, is known. */
    static void sweepAtStart(Context c) {
        if (Account.uid() == null) sweep(c);
    }

    /** The account's setting, then the sweep. Blocking. */
    static void sync(Context c, String uid) throws Exception {
        DataSnapshot s = Tasks.await(Account.root().child("users").child(uid).child("bin").get(), 30, TimeUnit.SECONDS);
        Object days = s.child("days").getValue(), at = s.child("at").getValue();
        long mine = prefs(c).getLong(PREF_AT, 0), theirs = at instanceof Number ? ((Number) at).longValue() : 0;
        if (days instanceof Number && theirs > mine) {
            prefs(c).edit().putInt(PREF_DAYS, ((Number) days).intValue()).putLong(PREF_AT, theirs).apply();
        } else if (mine > theirs) {
            push(c);
        }
        sweep(c);
    }

    private static void push(Context c) {
        String uid = Account.uid();
        long at = prefs(c).getLong(PREF_AT, 0);
        if (uid == null || at == 0) return;
        Map<String, Object> v = new HashMap<>();
        v.put("days", days(c));
        v.put("at", at);
        Account.root().child("users").child(uid).child("bin").setValue(v);
    }
}
