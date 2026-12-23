package io.github.batterypulse.report;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.Iterator;

/**
 * Launcher icons for the apps on the Usage screen, as data URIs keyed by package name. They are
 * read when the report is rendered and never stored with the snapshots.
 */
final class AppIcons {

    private static final int SIZE_PX = 84;
    private static final int MAX_ICONS = 80;

    private AppIcons() {
    }

    static JSONObject forSnapshots(Context context, JSONArray snapshots) {
        JSONObject icons = new JSONObject();
        PackageManager pm = context.getPackageManager();
        // Newest first, so the limit drops icons only older snapshots need.
        for (int i = snapshots.length() - 1; i >= 0; i--) {
            JSONObject snap = snapshots.optJSONObject(i);
            JSONObject usage = snap != null ? snap.optJSONObject("usage") : null;
            JSONObject apps = usage != null ? usage.optJSONObject("apps") : null;
            if (apps == null) continue;
            for (Iterator<String> it = apps.keys(); it.hasNext(); ) {
                if (icons.length() >= MAX_ICONS) return icons;
                JSONObject app = apps.optJSONObject(it.next());
                String pkg = app != null ? app.optString("pkg") : "";
                if (pkg.isEmpty() || icons.has(pkg)) continue;
                try {
                    icons.put(pkg, toDataUri(pm.getApplicationIcon(pkg)));
                } catch (Exception ignored) {
                    // Uninstalled or not a real package; the report draws a lettered tile instead.
                }
            }
        }
        return icons;
    }

    private static String toDataUri(Drawable icon) {
        Bitmap bmp = Bitmap.createBitmap(SIZE_PX, SIZE_PX, Bitmap.Config.ARGB_8888);
        icon.setBounds(0, 0, SIZE_PX, SIZE_PX);
        icon.draw(new Canvas(bmp));
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        bmp.recycle();
        return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
    }
}
