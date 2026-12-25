package org.flexstudios.notes.plus;

import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Hiding a note on every device of the account: the phone's HiddenNotes. My own notes carry it
 * themselves ({@code hidden}, with the note); group notes and notes sent to me are other people's
 * too, so theirs is kept apart, at {@code users/{uid}/hiddenShared/{uuid}} = true, which only I can read.
 *
 * What was hidden or unhidden here and hasn't reached the account yet is remembered (pending): only
 * that ever changes the account's answer, so an edit made on a device that hadn't heard a note is
 * hidden never brings it back into view. The same on the web (sync.js).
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
    static boolean resolve(boolean local, boolean remote, Boolean pending, boolean catchUp) {
        if (pending != null) return pending;
        return catchUp ? local || remote : remote;
    }

    /** Hides or unhides a note, here at once and elsewhere with the sync it queues. Off the FX thread. */
    static void set(NoteStore store, NoteEntity note, boolean hidden) {
        choose(note.getUuid(), hidden);
        store.setHidden(note.getId(), hidden);
        NoteSync.schedule();
    }

    private static JSONObject read() {
        String s = Prefs.get(PENDING);
        try {
            return s == null ? new JSONObject() : new JSONObject(s);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    /** Remembers a choice made here until the account has it. */
    static synchronized void choose(String uuid, boolean hidden) {
        if (uuid != null) Prefs.put(PENDING, read().put(uuid, hidden).toString());
    }

    static synchronized Boolean pending(String uuid) {
        JSONObject p = read();
        return p.has(uuid) ? (Boolean) p.optBoolean(uuid) : null;
    }

    /** Choices the account hasn't heard of yet. */
    static synchronized java.util.Set<String> waiting() {
        return new HashSet<>(read().keySet());
    }

    /** The account has it, unless it was changed again meanwhile. */
    static synchronized void sent(String uuid, boolean hidden) {
        JSONObject p = read();
        if (!p.has(uuid) || p.optBoolean(uuid) != hidden) return;
        p.remove(uuid);
        Prefs.put(PENDING, p.toString());
    }

    static boolean online(String uuid) {
        return online.contains(uuid);
    }

    static void leave(String uid) {
        Prefs.put(PENDING, null);
        Prefs.put(SEEDED + uid, null);
        online = new HashSet<>();
    }

    /** Group and received notes: what was chosen here goes up, the rest comes down. Blocking. */
    static void sync(String uid) throws IOException {
        NoteStore store = NoteStore.get();
        List<NoteEntity> shared = new ArrayList<>(store.groupNotes(uid));
        shared.addAll(store.receivedNotes(uid));
        if (Prefs.get(SEEDED + uid) == null) {
            // Hidden here before this synced: that goes up, rather than being undone.
            for (NoteEntity n : shared) if (n.isHidden() && pending(n.getUuid()) == null) choose(n.getUuid(), true);
            Prefs.put(SEEDED + uid, "true");
        }
        JSONObject waiting = read();
        for (String uuid : waiting.keySet()) if (store.byUuid(uuid) == null) sent(uuid, waiting.optBoolean(uuid)); // The note is gone.
        String node = "users/" + uid + "/hiddenShared";
        for (NoteEntity n : shared) {
            Boolean mine = pending(n.getUuid());
            if (mine == null) continue;
            Firebase.put(node + "/" + n.getUuid(), mine ? Boolean.TRUE : JSONObject.NULL);
            sent(n.getUuid(), mine);
        }
        JSONObject got = Firebase.getObject(node);
        Set<String> now = got == null ? new HashSet<>() : new HashSet<>(got.keySet());
        online = now;
        for (NoteEntity n : shared) {
            boolean hidden = resolve(n.isHidden(), now.contains(n.getUuid()), pending(n.getUuid()), false);
            if (hidden != n.isHidden()) store.setHidden(n.getId(), hidden);
        }
    }
}
