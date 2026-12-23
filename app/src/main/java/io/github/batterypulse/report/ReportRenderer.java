package io.github.batterypulse.report;

import android.content.Context;

import org.json.JSONArray;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.Locale;

import io.github.batterypulse.storage.SnapshotStore;

public class ReportRenderer {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public static String renderHtml(Context context, JSONArray snapshots, String deviceSubtitle) throws IOException {
        String template;
        try (InputStream in = context.getAssets().open("report_template.html")) {
            template = SnapshotStore.readStream(in);
        }
        byte[] nonceBytes = new byte[16];
        SECURE_RANDOM.nextBytes(nonceBytes);
        String cspNonce = Base64.getEncoder().encodeToString(nonceBytes);

        String nowStr = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date());
        String safeSub = escapeHtml(deviceSubtitle != null ? deviceSubtitle : "Android Device");
        JSONArray data = snapshots != null ? snapshots : new JSONArray();
        String safeJson = scriptSafe(data.toString());
        String safeIcons = scriptSafe(AppIcons.forSnapshots(context, data).toString());
        return template
                .replace("__CSP_NONCE__", cspNonce)
                .replace("__DEVICE_META__", safeSub)
                .replace("__GENERATED_AT__", nowStr)
                .replace("__ICONS_JSON__", safeIcons)
                .replace("__DATA_JSON__", safeJson);
    }

    private static String scriptSafe(String json) {
        return json
                .replace("<", "\\u003c")
                .replace(">", "\\u003e")
                .replace("&", "\\u0026")
                .replace("\u2028", "\\u2028")
                .replace("\u2029", "\\u2029");
    }

    public static File writeExportHtml(Context context, String html) throws IOException {
        File dir = new File(context.getCacheDir(), "exports");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        File[] existing = dir.listFiles();
        if (existing != null) {
            for (File f : existing) {
                if (f.isFile() && f.getName().endsWith(".html")) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
        String ts = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date());
        File out = new File(dir, "batterypulse-report-" + ts + ".html");
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(html.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        }
        return out;
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
