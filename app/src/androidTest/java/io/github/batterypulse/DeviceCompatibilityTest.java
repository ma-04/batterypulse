package io.github.batterypulse;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

import io.github.batterypulse.collector.DumpPermissionCollector;
import io.github.batterypulse.collector.RawCapture;
import io.github.batterypulse.collector.ShizukuCollector;
import io.github.batterypulse.parser.BatteryStatsParser;
import io.github.batterypulse.report.ReportRenderer;
import io.github.batterypulse.storage.SnapshotStore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class DeviceCompatibilityTest {

    private static final String TAG = "BatteryPulseCompatTest";

    @Test
    public void testDeviceEnvironmentAndCollectors() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();

        // Give ShizukuProvider a brief moment to receive the binder asynchronously
        java.util.concurrent.CountDownLatch shizukuLatch = new java.util.concurrent.CountDownLatch(1);
        rikka.shizuku.Shizuku.OnBinderReceivedListener listener = shizukuLatch::countDown;
        rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(listener);
        try {
            shizukuLatch.await(2, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            rikka.shizuku.Shizuku.removeBinderReceivedListener(listener);
        }

        boolean hasDump = DumpPermissionCollector.hasDumpPermission(ctx);
        boolean shizukuRunning = ShizukuCollector.isShizukuRunning();
        boolean shizukuPerm = ShizukuCollector.hasPermission();

        Log.i(TAG, "DEVICE=" + Build.MANUFACTURER + " " + Build.MODEL
                + " SDK=" + Build.VERSION.SDK_INT + " RELEASE=" + Build.VERSION.RELEASE);
        Log.i(TAG, "COLLECTORS hasDump=" + hasDump
                + " shizukuRunning=" + shizukuRunning
                + " shizukuPerm=" + shizukuPerm);

        assertTrue("Expected DUMP permission granted for compatibility test", hasDump);

        RawCapture raw = DumpPermissionCollector.capture(ctx);
        Log.i(TAG, "CAPTURE source=" + raw.source
                + " bsLen=" + raw.batterystats.length()
                + " histLen=" + raw.history.length()
                + " sdhmsLen=" + raw.sdhmsRecent.length()
                + " batLen=" + raw.batteryInfo.length());

        assertTrue("batterystats dump should be non-empty", raw.batterystats.length() > 1000);

        String subtitle = BatteryStatsParser.extractDeviceSubtitle(ctx, raw.batteryInfo);
        JSONObject snap = BatteryStatsParser.parse(ctx, raw);
        Log.i(TAG, "SUBTITLE=" + subtitle);
        Log.i(TAG, "PARSED id=" + snap.optString("id")
                + " on_battery_h=" + snap.optDouble("on_battery_h")
                + " discharge_mah=" + snap.optInt("discharge_mah")
                + " off_ma=" + snap.optDouble("off_ma")
                + " top_apps=" + snap.optJSONArray("top_apps").length()
                + " top_wls=" + snap.optJSONArray("top_wls").length()
                + " top_wakes=" + snap.optJSONArray("top_wakes").length());

        assertNotNull(snap.optString("id"));
        assertTrue(snap.optString("id").startsWith("snapshot-"));

        JSONArray arr = new JSONArray();
        arr.put(snap);
        String html = ReportRenderer.renderHtml(ctx, arr, subtitle);
        Log.i(TAG, "RENDERED htmlLen=" + html.length());
        assertTrue(html.length() > 5000);
        assertFalse(html.contains("__DATA_JSON__"));
        assertFalse(html.contains("__DEVICE_META__"));
        assertFalse(html.contains("__CSP_NONCE__"));
        assertTrue(html.contains("Content-Security-Policy"));
        assertTrue(html.contains(snap.optString("id")));

        // Verify SnapshotStore JSON round-trip against an isolated temp file (never mutates production store)
        File tempStoreFile = new File(ctx.getCacheDir(), "compat-test-store.json");
        File tempBackupFile = new File(tempStoreFile.getPath() + ".bak");
        //noinspection ResultOfMethodCallIgnored
        tempStoreFile.delete();
        //noinspection ResultOfMethodCallIgnored
        tempBackupFile.delete();

        SnapshotStore store = new SnapshotStore(tempStoreFile);
        try {
            store.upsert(snap);
            JSONArray loaded = store.loadAll();
            assertEquals(1, loaded.length());
            assertTrue(store.deleteById(snap.getString("id")));
            assertEquals(0, store.loadAll().length());
            store.upsert(snap);
            store.clearAll();
            assertEquals(0, store.loadAll().length());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tempStoreFile.delete();
            //noinspection ResultOfMethodCallIgnored
            tempBackupFile.delete();
        }
    }
}
