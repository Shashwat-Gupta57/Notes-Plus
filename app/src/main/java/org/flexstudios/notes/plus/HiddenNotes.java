package org.flexstudios.notes.plus;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Nullable;

import com.google.android.gms.tasks.Tasks;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseReference;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Hiding a note on every device of the account. My own notes carry it themselves ({@code hidden}, with
 * the note); group notes and notes sent to me are other people's too, so theirs is kept apart, at
 * {@code users/{uid}/hiddenShared/{uuid}} = true, which only I can read.
 *
 * What was hidden or unhidden here and hasn't reached the account yet is remembered (pending): only
 * that ever changes the account's answer, so an edit made on a device that hadn't heard a note is
 * hidden never brings it back into view. The same on the desktop and the web (sync.js).
 */
final class HiddenNotes {

    private HiddenNotes() {}

    private static final String PENDING = "hidden_pending", SEEDED = "hidden_seeded_";
    /** The account's hidden group and received notes, as last read: one arriving new starts hidden. */
    private static volatile Set<String> online = new HashSet<>();

    /**
     * Whether a note is hidden, given this device's copy, the account's, and what was chosen here since
     * (null: nothing). {@code catchUp}: the copy may come from a version that didn't know of hiding, so
     * hidden on either side is hidden.
     */
    static boolean resolve(boolean local, boolean remote, @Nullable Boolean pending, boolean catchUp) {
        if (pending != null) return pending;
        return catchUp ? local || remote : remote;
    }

    /** Hides or unhides a note, here at once and elsewhere with the sync it queues. Background thread. */
    static void set(Context c, NoteEntity note, boolean hidden) {
        choose(c, note.getUuid(), hidden);
        AppDatabase.getInstance(c).noteDao().setHidden(note.getId(), hidden);
        ChecklistWidget.refresh(c);
        NoteSync.schedule(c);
    }

    private static SharedPreferences prefs(Context c) {
        return SecurityHelper.getAppPrefs(c);
    }

    private static JSONObject read(Context c) {
        try {
            return new JSONObject(prefs(c).getString(PENDING, "{}"));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    /** Remembers a choice made here until the account has it. */
    static synchronized void choose(Context c, @Nullable String uuid, boolean hidden) {
        if (uuid == null) return;
        JSONObject p = read(c);
        try {
            p.put(uuid, hidden);
        } catch (JSONException ignored) {
            // A plain boolean always fits.
        }
        prefs(c).edit().putString(PENDING, p.toString()).apply();
    }

    @Nullable
    static synchronized Boolean pending(Context c, String uuid) {
        JSONObject p = read(c);
        return p.has(uuid) ? (Boolean) p.optBoolean(uuid) : null;
    }

    /** The account has it, unless it was changed again meanwhile. */
    static synchronized void sent(Context c, String uuid, boolean hidden) {
        JSONObject p = read(c);
        if (!p.has(uuid) || p.optBoolean(uuid) != hidden) return;
        p.remove(uuid);
        prefs(c).edit().putString(PENDING, p.toString()).apply();
    }

    static boolean online(String uuid) {
        return online.contains(uuid);
    }

    static void leave(Context c, String uid) {
        prefs(c).edit().remove(PENDING).remove(SEEDED + uid).apply();
        online = new HashSet<>();
    }

    /** Group and received notes: what was chosen here goes up, the rest comes down. Blocking. */
    static void sync(Context c, String uid) throws Exception {
        NoteDao dao = AppDatabase.getInstance(c).noteDao();
        List<NoteEntity> shared = new ArrayList<>(dao.groupNotes(uid));
        shared.addAll(dao.receivedNotes(uid));
        if (!prefs(c).getBoolean(SEEDED + uid, false)) {
            // Hidden here before this synced: that goes up, rather than being undone.
            for (NoteEntity n : shared) if (n.isHidden() && pending(c, n.getUuid()) == null) choose(c, n.getUuid(), true);
            prefs(c).edit().putBoolean(SEEDED + uid, true).apply();
        }
        JSONObject waiting = read(c);
        for (Iterator<String> it = waiting.keys(); it.hasNext(); ) {
            String uuid = it.next();
            if (dao.getByUuid(uuid) == null) sent(c, uuid, waiting.optBoolean(uuid)); // The note is gone.
        }
        DatabaseReference node = Account.root().child("users").child(uid).child("hiddenShared");
        for (NoteEntity n : shared) {
            Boolean mine = pending(c, n.getUuid());
            if (mine == null) continue;
            Tasks.await(node.child(n.getUuid()).setValue(mine ? Boolean.TRUE : null), 30, TimeUnit.SECONDS);
            sent(c, n.getUuid(), mine);
        }
        Set<String> now = new HashSet<>();
        for (DataSnapshot s : Tasks.await(node.get(), 30, TimeUnit.SECONDS).getChildren()) now.add(s.getKey());
        online = now;
        for (NoteEntity n : shared) {
            boolean hidden = resolve(n.isHidden(), now.contains(n.getUuid()), pending(c, n.getUuid()), false);
            if (hidden != n.isHidden()) dao.setHidden(n.getId(), hidden);
        }
    }
}
