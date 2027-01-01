package io.github.batterypulse.storage;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SnapshotStoreTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void upsert_preservesAndSanitizesNewDiagnosticArrays() throws Exception {
        File f = new File(tmp.newFolder(), "snapshots.json");
        SnapshotStore store = new SnapshotStore(f);

        JSONObject snap = new JSONObject();
        snap.put("id", "snapshot-2027-01-01_1028");
        snap.put("label", "Jan 1 10:28");
        snap.put("top_off_apps", new JSONArray()
                .put(new JSONObject().put("uid", "1000").put("mah", 138.4))
                .put("bad-string-entry"));
        snap.put("top_wakeupap", new JSONArray()
                .put(new JSONObject().put("uid", "u0a281").put("off", 305))
                .put(42));
        snap.put("mcast_holders", new JSONArray()
                .put(new JSONObject().put("uid", "u0a281").put("min", 91.0)));
        snap.put("ble_holders", new JSONArray()
                .put(new JSONObject().put("uid", "5025").put("bg_min", 711.7)));

        store.upsert(snap);
        JSONArray loaded = store.loadAll();
        assertEquals(1, loaded.length());
        JSONObject out = loaded.getJSONObject(0);
        assertEquals(1, out.getJSONArray("top_off_apps").length());
        assertEquals("1000", out.getJSONArray("top_off_apps").getJSONObject(0).getString("uid"));
        assertEquals(1, out.getJSONArray("top_wakeupap").length());
        assertEquals(305, out.getJSONArray("top_wakeupap").getJSONObject(0).getInt("off"));
        assertEquals(1, out.getJSONArray("mcast_holders").length());
        assertEquals(1, out.getJSONArray("ble_holders").length());
    }

    @Test
    public void upsert_legacySnapshotWithoutNewArraysDoesNotFabricateEmptyFields() throws Exception {
        File f = new File(tmp.newFolder(), "snapshots.json");
        SnapshotStore store = new SnapshotStore(f);

        JSONObject legacy = new JSONObject();
        legacy.put("id", "snapshot-2026-10-18_0947");
        legacy.put("label", "Oct 18 09:47");
        legacy.put("hourly", new JSONArray());
        legacy.put("top_apps", new JSONArray());

        store.upsert(legacy);
        JSONArray loaded = store.loadAll();
        assertEquals(1, loaded.length());
        JSONObject out = loaded.getJSONObject(0);
        // Legacy snapshots must not gain fake empty diagnostic arrays so UI can distinguish "not captured" from "0"
        assertFalse(out.has("top_off_apps"));
        assertFalse(out.has("top_wakeupap"));
        assertFalse(out.has("mcast_holders"));
        assertFalse(out.has("ble_holders"));
        assertTrue(out.has("top_apps"));
    }
}
