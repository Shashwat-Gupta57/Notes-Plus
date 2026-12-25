package org.flexstudios.notes.plus;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** When Notes+ has something left to send after its last window closes. */
class BackgroundTest {

    private static Snapshot vault(String id, String media) {
        return Snapshot.fromJson(new JSONObject("{\"id\":\"" + id + "\",\"createdAt\":" + id
                + ",\"vaults\":[{\"uuid\":\"m\",\"isMain\":true}],\"media\":[" + media + "]}"));
    }

    @Test
    void theSameVaultNeedsNoOtherBackup() throws Exception {
        String one = "{\"fileName\":\"IMG_1\",\"vaultUuid\":\"m\"}";
        assertEquals(CloudBackup.state(vault("1", one)), CloudBackup.state(vault("2", one)));
        assertNotEquals(CloudBackup.state(vault("1", one)), CloudBackup.state(vault("1", "")));
        assertNotEquals(CloudBackup.state(vault("1", one)),
                CloudBackup.state(vault("1", one.replace("}", ",\"isFavourite\":true}"))));
    }

    @Test
    void hiddenChoicesWaitUntilTheAccountHasThem() {
        HiddenNotes.choose("bg-test", true);
        assertEquals(true, HiddenNotes.waiting().contains("bg-test"));
        HiddenNotes.sent("bg-test", true);
        assertEquals(false, HiddenNotes.waiting().contains("bg-test"));
    }
}
