package io.github.batterypulse;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.concurrent.ExecutorService;

import io.github.batterypulse.collector.BatteryCollector;
import io.github.batterypulse.collector.RawCapture;
import io.github.batterypulse.collector.ShizukuCollector;
import io.github.batterypulse.parser.BatteryStatsParser;
import io.github.batterypulse.report.ReportRenderer;
import io.github.batterypulse.storage.SnapshotStore;
import rikka.shizuku.Shizuku;

public class MainActivity extends AppCompatActivity {

    private static final int REQ_SHIZUKU = 1001;
    private static final int MAX_RENDER_RETRIES = 2;
    private static final String JS_BRIDGE_NAME = "BatteryPulseBridge";
    private static final String BASE_URL = "https://batterypulse.local/";
    private static final String ADB_GRANT_CMD =
            "adb shell \"pm grant io.github.batterypulse android.permission.DUMP && pm grant io.github.batterypulse android.permission.BATTERY_STATS && pm grant io.github.batterypulse android.permission.PACKAGE_USAGE_STATS && appops set io.github.batterypulse GET_USAGE_STATS allow\"";

    private ExecutorService ioExecutor;
    private SnapshotStore store;

    private MaterialButton btnCapture;
    private TextView tvCollectorStatus;
    private TextView tvGrantAction;
    private ProgressBar progressBar;
    private WebView webView;

    private static volatile String lastDeviceSubtitle =
            Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE;
    // Static because the activity can be recreated, for example by a theme change, mid-capture.
    private static boolean capturing = false;
    private static WeakReference<MainActivity> current = new WeakReference<>(null);
    private int renderCrashCount = 0;

    private final Shizuku.OnRequestPermissionResultListener shizukuPermListener =
            (requestCode, grantResult) -> runOnUiIfAlive(() -> {
                updateCollectorStatus();
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(this, "Shizuku permission granted", Toast.LENGTH_SHORT).show();
                }
            });

    private final Shizuku.OnBinderReceivedListener binderReceivedListener =
            () -> runOnUiIfAlive(this::updateCollectorStatus);

    private final Shizuku.OnBinderDeadListener binderDeadListener =
            () -> runOnUiIfAlive(this::updateCollectorStatus);

    private final ActivityResultLauncher<String[]> importJsonLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    importJsonFromUri(uri);
                }
            });

    private final ActivityResultLauncher<String> saveHtmlLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("text/html"), uri -> {
                if (uri != null) {
                    saveFreshHtmlToUri(uri);
                }
            });

    private final ActivityResultLauncher<String> exportJsonLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"), uri -> {
                if (uri != null) {
                    Context appCtx = getApplicationContext();
                    ioExecutor.execute(() -> {
                        try {
                            String json = store.exportJsonString();
                            checkStoreWarning();
                            if (json == null || json.isEmpty()) {
                                throw new IllegalStateException("Exported JSON is empty.");
                            }
                            writeTextToUriSync(appCtx, uri, json);
                            runOnUiIfAlive(() -> Toast.makeText(this, "Exported snapshots JSON", Toast.LENGTH_SHORT).show());
                        } catch (Throwable t) {
                            showError("Export failed: " + errorMessage(t));
                        }
                    });
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);

        View rootContainer = findViewById(R.id.rootContainer);
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer, (v, windowInsets) -> {
            Insets insets = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(insets.left, insets.top, insets.right, insets.bottom);
            return windowInsets;
        });
        WindowInsetsControllerCompat insetsController =
                WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        if (insetsController != null) {
            boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
            insetsController.setAppearanceLightStatusBars(!night);
            insetsController.setAppearanceLightNavigationBars(!night);
        }

        ioExecutor = BatteryPulseApp.getIoExecutor();
        store = BatteryPulseApp.getSnapshotStore(this);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);

        btnCapture = findViewById(R.id.btnCapture);
        tvCollectorStatus = findViewById(R.id.tvCollectorStatus);
        tvGrantAction = findViewById(R.id.tvGrantAction);
        progressBar = findViewById(R.id.progressBar);
        webView = findViewById(R.id.webView);

        configureWebView(webView);

        btnCapture.setOnClickListener(v -> startCapture());
        tvGrantAction.setOnClickListener(v -> handleSetupAction());

        Shizuku.addRequestPermissionResultListener(shizukuPermListener);
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener);
        Shizuku.addBinderDeadListener(binderDeadListener);

        current = new WeakReference<>(this);
        showCapturing();
        updateCollectorStatus();
        refreshReport();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView(WebView wv) {
        wv.setBackgroundColor(getColor(R.color.page));
        WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(false);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setBlockNetworkLoads(true);
        ws.setJavaScriptCanOpenWindowsAutomatically(false);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        wv.setWebViewClient(new LockedWebViewClient());
        wv.addJavascriptInterface(new JsBridge(), JS_BRIDGE_NAME);
    }

    private void recreateWebViewAfterCrash(WebView deadView) {
        if (isFinishing() || isDestroyed()) return;
        renderCrashCount++;
        if (renderCrashCount > MAX_RENDER_RETRIES) {
            showError("WebView renderer crashed repeatedly. Close and reopen BatteryPulse.");
            return;
        }
        ViewParent parent = deadView.getParent();
        ViewGroup.LayoutParams lp = deadView.getLayoutParams();
        int index = -1;
        if (parent instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) parent;
            index = vg.indexOfChild(deadView);
            vg.removeView(deadView);
        }
        try {
            deadView.removeJavascriptInterface(JS_BRIDGE_NAME);
            deadView.stopLoading();
            deadView.destroy();
        } catch (Throwable ignored) {
        }

        WebView fresh = new WebView(this);
        fresh.setId(R.id.webView);
        if (lp != null) {
            fresh.setLayoutParams(lp);
        }
        if (parent instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) parent;
            if (index >= 0) {
                vg.addView(fresh, index);
            } else {
                vg.addView(fresh);
            }
        }
        webView = fresh;
        configureWebView(webView);
        refreshReport();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateCollectorStatus();
    }

    @Override
    protected void onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermListener);
        Shizuku.removeBinderReceivedListener(binderReceivedListener);
        Shizuku.removeBinderDeadListener(binderDeadListener);
        if (webView != null) {
            try {
                webView.removeJavascriptInterface(JS_BRIDGE_NAME);
                webView.stopLoading();
                webView.setWebViewClient(new WebViewClient());
                ViewParent parent = webView.getParent();
                if (parent instanceof ViewGroup) {
                    ((ViewGroup) parent).removeView(webView);
                }
                webView.destroy();
            } catch (Throwable ignored) {
            }
            webView = null;
        }
        super.onDestroy();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_main, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_import_json) {
            launchImportPicker();
            return true;
        } else if (id == R.id.action_share_html) {
            shareHtmlReport();
            return true;
        } else if (id == R.id.action_save_html) {
            String ts = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date());
            saveHtmlLauncher.launch("batterypulse-report-" + ts + ".html");
            return true;
        } else if (id == R.id.action_export_json) {
            String ts = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date());
            exportJsonLauncher.launch("batterypulse-snapshots-" + ts + ".json");
            return true;
        } else if (id == R.id.action_collector_info) {
            showSetupDialog();
            return true;
        } else if (id == R.id.action_clear_all) {
            confirmClearAllSnapshots();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void runOnUiIfAlive(Runnable action) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            action.run();
        });
    }

    private void loadHtmlIntoWebView(String html) {
        if (webView == null || isFinishing() || isDestroyed()) return;
        webView.loadDataWithBaseURL(BASE_URL, html, "text/html", "UTF-8", null);
    }

    private void checkStoreWarning() {
        String warning = store.consumeLastWarning();
        if (warning != null && !warning.isEmpty()) {
            runOnUiIfAlive(() -> new AlertDialog.Builder(this)
                    .setTitle("Snapshot Store Notice")
                    .setMessage(warning)
                    .setPositiveButton("OK", null)
                    .show());
        }
    }

    private void confirmClearAllSnapshots() {
        if (isFinishing() || isDestroyed()) return;
        new AlertDialog.Builder(this)
                .setTitle("Clear All Snapshots?")
                .setMessage("This will permanently remove all locally stored battery snapshots. Export JSON first if you want a backup.")
                .setPositiveButton("Clear All", (d, w) -> {
                    ioExecutor.execute(() -> {
                        try {
                            store.clearAll();
                            runOnUiIfAlive(() -> Toast.makeText(this, "All snapshots cleared", Toast.LENGTH_SHORT).show());
                            refreshReport();
                        } catch (Throwable t) {
                            showError("Clear failed: " + errorMessage(t));
                        }
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void updateCollectorStatus() {
        if (isFinishing() || isDestroyed()) return;
        BatteryCollector.Status status = BatteryCollector.checkStatus(this);
        switch (status) {
            case SHIZUKU_READY:
                tvCollectorStatus.setText("● Collector: Shizuku (read-only dumpsys)");
                tvCollectorStatus.setTextColor(getColor(R.color.status_ok));
                tvGrantAction.setText("Info");
                break;
            case DUMP_READY:
                tvCollectorStatus.setText("● Collector: ADB DUMP fallback (read-only)");
                tvCollectorStatus.setTextColor(getColor(R.color.status_ok));
                tvGrantAction.setText(ShizukuCollector.isShizukuRunning() ? "Enable Shizuku" : "Info");
                break;
            case SHIZUKU_NEEDS_PERMISSION:
                tvCollectorStatus.setText("● Shizuku running — tap Grant to authorize");
                tvCollectorStatus.setTextColor(getColor(R.color.status_warn));
                tvGrantAction.setText("Grant Shizuku");
                break;
            case SETUP_REQUIRED:
            default:
                tvCollectorStatus.setText("● Setup needed: start Shizuku or grant DUMP");
                tvCollectorStatus.setTextColor(getColor(R.color.status_bad));
                tvGrantAction.setText("Setup");
                break;
        }
    }

    private void handleSetupAction() {
        BatteryCollector.Status status = BatteryCollector.checkStatus(this);
        if (status == BatteryCollector.Status.SHIZUKU_NEEDS_PERMISSION
                || (status == BatteryCollector.Status.DUMP_READY && ShizukuCollector.isShizukuRunning())) {
            requestShizukuPermission();
        } else {
            showSetupDialog();
        }
    }

    private void requestShizukuPermission() {
        try {
            if (!Shizuku.pingBinder()) {
                showSetupDialog();
                return;
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                updateCollectorStatus();
                return;
            }
            Shizuku.requestPermission(REQ_SHIZUKU);
        } catch (Throwable t) {
            showSetupDialog();
        }
    }

    private void showSetupDialog() {
        if (isFinishing() || isDestroyed()) return;
        BatteryCollector.Status status = BatteryCollector.checkStatus(this);
        String msg = "BatteryPulse is strictly read-only, runs zero background services, and requests no network permission.\n\n"
                + "Option 1 (Recommended): Shizuku\n"
                + "• Start Shizuku and grant BatteryPulse access for full dumpsys batterystats + SDHMS parity.\n\n"
                + "Option 2 (Fallback): One-time ADB DUMP grant\n"
                + "• Survives reboots without Shizuku:\n"
                + ADB_GRANT_CMD + "\n\n"
                + "Current status: " + status.name();

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("Collector Permissions & Setup")
                .setMessage(msg)
                .setPositiveButton("Copy ADB Command", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("adb-grant", ADB_GRANT_CMD));
                        Toast.makeText(this, "Copied ADB grant command", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Close", null);

        if (ShizukuCollector.isShizukuRunning() && !ShizukuCollector.hasPermission()) {
            b.setNeutralButton("Grant Shizuku", (d, w) -> requestShizukuPermission());
        }
        b.show();
    }

    private void startCapture() {
        if (capturing || isFinishing() || isDestroyed()) return;
        BatteryCollector.Status status = BatteryCollector.checkStatus(this);
        if (status == BatteryCollector.Status.SHIZUKU_NEEDS_PERMISSION) {
            requestShizukuPermission();
            return;
        }
        if (status == BatteryCollector.Status.SETUP_REQUIRED) {
            showSetupDialog();
            return;
        }

        capturing = true;
        showCapturing();

        Context appCtx = getApplicationContext();
        ioExecutor.execute(() -> {
            try {
                RawCapture raw = BatteryCollector.capture(appCtx);
                String subtitle = BatteryStatsParser.extractDeviceSubtitle(appCtx, raw.batteryInfo);
                lastDeviceSubtitle = subtitle;
                JSONObject snap = BatteryStatsParser.parse(appCtx, raw);
                store.upsert(snap);
                JSONArray all = store.loadAll();
                checkStoreWarning();
                String html = ReportRenderer.renderHtml(appCtx, all, subtitle);
                finishCapture(activity -> {
                    activity.loadHtmlIntoWebView(html);
                    Toast.makeText(
                            activity,
                            "Captured via " + raw.source + " (" + snap.optDouble("on_battery_h") + "h · "
                                    + snap.optInt("discharge_mah") + " mAh)",
                            Toast.LENGTH_LONG
                    ).show();
                });
            } catch (Throwable t) {
                finishCapture(activity -> activity.showError("Capture failed: " + errorMessage(t)));
            }
        });
    }

    /** Reports the result on whichever activity is showing now, not the one that started it. */
    private void finishCapture(Consumer<MainActivity> report) {
        runOnUiThread(() -> {
            capturing = false;
            if (!isDestroyed()) showCapturing();
            MainActivity activity = current.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            activity.showCapturing();
            report.accept(activity);
        });
    }

    private void showCapturing() {
        btnCapture.setEnabled(!capturing);
        btnCapture.setText(capturing ? R.string.capturing : R.string.capture_now);
        progressBar.setVisibility(capturing ? View.VISIBLE : View.GONE);
    }

    private void refreshReport() {
        Context appCtx = getApplicationContext();
        ioExecutor.execute(() -> {
            try {
                JSONArray all = store.loadAll();
                checkStoreWarning();
                String html = ReportRenderer.renderHtml(appCtx, all, lastDeviceSubtitle);
                runOnUiIfAlive(() -> loadHtmlIntoWebView(html));
            } catch (Throwable t) {
                showError("Failed to render report: " + errorMessage(t));
            }
        });
    }

    private void launchImportPicker() {
        importJsonLauncher.launch(new String[]{"application/json", "text/plain", "*/*"});
    }

    private void importJsonFromUri(Uri uri) {
        if (isFinishing() || isDestroyed()) return;
        progressBar.setVisibility(View.VISIBLE);
        Context appCtx = getApplicationContext();
        ioExecutor.execute(() -> {
            try (InputStream in = appCtx.getContentResolver().openInputStream(uri)) {
                if (in == null) {
                    throw new IllegalStateException("Cannot open selected file.");
                }
                String text = SnapshotStore.readStream(in);
                int count = store.importFromJsonString(text);
                JSONArray all = store.loadAll();
                checkStoreWarning();
                String html = ReportRenderer.renderHtml(appCtx, all, lastDeviceSubtitle);
                runOnUiIfAlive(() -> {
                    progressBar.setVisibility(View.GONE);
                    loadHtmlIntoWebView(html);
                    Toast.makeText(
                            this,
                            "Imported " + count + " snapshot(s) · Total: " + all.length(),
                            Toast.LENGTH_LONG
                    ).show();
                });
            } catch (Throwable t) {
                runOnUiIfAlive(() -> {
                    progressBar.setVisibility(View.GONE);
                    showError("Import failed: " + errorMessage(t));
                });
            }
        });
    }

    private void saveFreshHtmlToUri(Uri uri) {
        Context appCtx = getApplicationContext();
        ioExecutor.execute(() -> {
            try {
                JSONArray all = store.loadAll();
                checkStoreWarning();
                String html = ReportRenderer.renderHtml(appCtx, all, lastDeviceSubtitle);
                if (html == null || html.isEmpty()) {
                    throw new IllegalStateException("Rendered HTML report is empty.");
                }
                writeTextToUriSync(appCtx, uri, html);
                runOnUiIfAlive(() -> Toast.makeText(this, "Saved HTML report", Toast.LENGTH_SHORT).show());
            } catch (Throwable t) {
                showError("Save failed: " + errorMessage(t));
            }
        });
    }

    private void shareHtmlReport() {
        Context appCtx = getApplicationContext();
        ioExecutor.execute(() -> {
            try {
                JSONArray all = store.loadAll();
                checkStoreWarning();
                String html = ReportRenderer.renderHtml(appCtx, all, lastDeviceSubtitle);
                if (html == null || html.isEmpty()) {
                    throw new IllegalStateException("Rendered HTML report is empty.");
                }
                File out = ReportRenderer.writeExportHtml(appCtx, html);
                Uri uri = FileProvider.getUriForFile(appCtx, BuildConfig.APPLICATION_ID + ".fileprovider", out);
                Intent share = new Intent(Intent.ACTION_SEND);
                share.setType("text/html");
                share.putExtra(Intent.EXTRA_SUBJECT, "BatteryPulse HTML Report (wakelock tags redacted)");
                share.putExtra(Intent.EXTRA_STREAM, uri);
                share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiIfAlive(() -> {
                    Toast.makeText(
                            this,
                            "Sharing offline HTML report (wakelock tags redacted)",
                            Toast.LENGTH_SHORT
                    ).show();
                    startActivity(Intent.createChooser(share, "Share HTML Battery Report"));
                });
            } catch (Throwable t) {
                showError("Share failed: " + errorMessage(t));
            }
        });
    }

    private static OutputStream openTruncatedOutputStream(Context ctx, Uri uri) throws IOException {
        try {
            return ctx.getContentResolver().openOutputStream(uri, "wt");
        } catch (IllegalArgumentException fallback) {
            return ctx.getContentResolver().openOutputStream(uri, "w");
        }
    }

    private static void writeTextToUriSync(Context ctx, Uri uri, String content) throws IOException {
        if (content == null || content.isEmpty()) {
            throw new IllegalStateException("Refusing to write empty output.");
        }
        try (OutputStream out = openTruncatedOutputStream(ctx, uri)) {
            if (out == null) {
                throw new IllegalStateException("Unable to open output stream.");
            }
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    private void showError(String msg) {
        runOnUiIfAlive(() -> new AlertDialog.Builder(this)
                .setTitle("BatteryPulse")
                .setMessage(msg)
                .setPositiveButton("OK", null)
                .show());
    }

    private static String errorMessage(Throwable t) {
        return (t != null && t.getMessage() != null && !t.getMessage().isEmpty())
                ? t.getMessage()
                : (t != null ? t.getClass().getSimpleName() : "Unknown error");
    }

    private class LockedWebViewClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return true;
        }

        @SuppressWarnings("deprecation")
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return true;
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            runOnUiIfAlive(() -> recreateWebViewAfterCrash(view));
            return true;
        }
    }

    private class JsBridge {
        @JavascriptInterface
        public void requestCapture() {
            runOnUiIfAlive(MainActivity.this::startCapture);
        }

        @JavascriptInterface
        public void requestImport() {
            runOnUiIfAlive(MainActivity.this::launchImportPicker);
        }

        @JavascriptInterface
        public void requestDelete(String snapId) {
            if (snapId == null || snapId.trim().isEmpty()) return;
            runOnUiIfAlive(() -> new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Delete Snapshot?")
                    .setMessage("Remove " + snapId + " from local history?")
                    .setPositiveButton("Delete", (d, w) -> ioExecutor.execute(() -> {
                        try {
                            store.deleteById(snapId);
                            refreshReport();
                        } catch (Throwable t) {
                            showError("Delete failed: " + errorMessage(t));
                        }
                    }))
                    .setNegativeButton("Cancel", null)
                    .show());
        }
    }
}
