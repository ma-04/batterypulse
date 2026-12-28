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
import android.text.format.DateUtils;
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
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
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
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.google.android.material.snackbar.Snackbar;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

import io.github.batterypulse.capture.AutoCapture;
import io.github.batterypulse.capture.CaptureLog;
import io.github.batterypulse.capture.CaptureRunner;
import io.github.batterypulse.collector.BatteryCollector;
import io.github.batterypulse.collector.ShizukuCollector;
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
    private TextView tvLastFailure;
    private ProgressBar progressBar;
    private WebView webView;

    /** The {@link CaptureRunner#savedCount()} that the report on screen includes. */
    private int shownCount = -1;
    private int renderCrashCount = 0;

    private final CaptureRunner.Observer captureObserver = new CaptureRunner.Observer() {
        @Override
        public void onCaptureStarted() {
            showCapturing();
        }

        @Override
        public void onCaptureFinished(CaptureRunner.Result result) {
            showCapturing();
            showLastFailure();
            if (result.auto) {
                // Reloading would interrupt someone reading the report, so let them choose.
                if (result.snapshot != null) {
                    Snackbar.make(webView, "Auto capture saved", Snackbar.LENGTH_LONG)
                            .setAction("Refresh", v -> refreshReport())
                            .show();
                }
            } else if (result.snapshot != null) {
                refreshReport();
                JSONObject snap = result.snapshot;
                Toast.makeText(
                        MainActivity.this,
                        "Captured via " + snap.optString("source") + " (" + snap.optDouble("on_battery_h")
                                + "h · " + snap.optInt("discharge_mah") + " mAh)",
                        Toast.LENGTH_LONG
                ).show();
            } else {
                showError("Capture failed: " + result.error);
            }
        }
    };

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
        tvLastFailure = findViewById(R.id.tvLastFailure);
        progressBar = findViewById(R.id.progressBar);
        webView = findViewById(R.id.webView);

        configureWebView(webView);

        btnCapture.setOnClickListener(v -> startCapture());
        tvGrantAction.setOnClickListener(v -> handleSetupAction());
        tvLastFailure.setOnClickListener(v -> showCaptureLog());

        Shizuku.addRequestPermissionResultListener(shizukuPermListener);
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener);
        Shizuku.addBinderDeadListener(binderDeadListener);

        CaptureRunner.setObserver(captureObserver);
        AutoCapture.arm(this);
        showCapturing();
        updateCollectorStatus();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!CaptureRunner.isRunning()) new CaptureLog(this).recordInterrupted();
        showLastFailure();
        if (shownCount != CaptureRunner.savedCount()) refreshReport();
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
        CaptureRunner.removeObserver(captureObserver);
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
    public boolean onPrepareOptionsMenu(Menu menu) {
        menu.findItem(R.id.action_auto_capture).setTitle(
                getString(R.string.menu_auto_capture) + ": " + intervalLabel(AutoCapture.intervalMin(this)));
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_auto_capture) {
            showAutoCaptureDialog();
            return true;
        } else if (id == R.id.action_capture_log) {
            showCaptureLog();
            return true;
        } else if (id == R.id.action_import_json) {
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
        String msg = "BatteryPulse is strictly read-only, runs in the background only if you turn on auto capture, and requests no network permission.\n\n"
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
        if (CaptureRunner.isRunning() || isFinishing() || isDestroyed()) return;
        BatteryCollector.Status status = BatteryCollector.checkStatus(this);
        if (status == BatteryCollector.Status.SHIZUKU_NEEDS_PERMISSION) {
            logNotReady("Shizuku permission not granted.");
            requestShizukuPermission();
            return;
        }
        if (status == BatteryCollector.Status.SETUP_REQUIRED) {
            logNotReady("Shizuku isn't running and DUMP isn't granted.");
            showSetupDialog();
            return;
        }

        CaptureRunner.start(this, false, null);
    }

    private void logNotReady(String message) {
        new CaptureLog(this).recordFailure(false, message);
        showLastFailure();
    }

    private void showLastFailure() {
        CaptureLog.Failure failure = new CaptureLog(this).latestFailure();
        tvLastFailure.setVisibility(failure != null ? View.VISIBLE : View.GONE);
        if (failure != null) tvLastFailure.setText("Last capture failed: " + describe(failure));
    }

    private String describe(CaptureLog.Failure failure) {
        return DateUtils.formatDateTime(this, failure.timeMs,
                DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_ABBREV_ALL)
                + " (" + (failure.auto ? "auto" : "manual") + ")\n" + failure.message;
    }

    private void showCaptureLog() {
        List<CaptureLog.Failure> failures = new CaptureLog(this).failures();
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("Failed Captures")
                .setPositiveButton("Close", null);
        if (failures.isEmpty()) {
            b.setMessage("No failed captures.");
        } else {
            StringBuilder text = new StringBuilder();
            for (CaptureLog.Failure f : failures) {
                if (text.length() > 0) text.append("\n\n");
                text.append(describe(f));
            }
            b.setMessage(text);
            b.setNegativeButton("Clear Log", (d, w) -> {
                new CaptureLog(this).clear();
                showLastFailure();
            });
        }
        b.show();
    }

    private static String intervalLabel(int minutes) {
        if (minutes <= 0) return "Off";
        if (minutes < 60) return "Every " + minutes + " minutes";
        return minutes == 60 ? "Every hour" : "Every " + minutes / 60 + " hours";
    }

    private void showAutoCaptureDialog() {
        int[] intervals = AutoCapture.INTERVALS_MIN;
        RadioGroup choices = new RadioGroup(this);
        for (int i = 0; i < intervals.length; i++) {
            RadioButton choice = new MaterialRadioButton(this);
            choice.setId(i + 1);
            choice.setText(intervalLabel(intervals[i]));
            choices.addView(choice, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (intervals[i] == AutoCapture.intervalMin(this)) choices.check(i + 1);
        }
        CheckBox dontWake = new MaterialCheckBox(this);
        dontWake.setText(R.string.auto_capture_dont_wake);
        dontWake.setChecked(!AutoCapture.mayWakePhone(this));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(18 * getResources().getDisplayMetrics().density);
        content.setPadding(pad, 0, pad, 0);
        content.addView(choices);
        content.addView(dontWake);
        // One scrolling view, so that small and landscape screens can reach everything.
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);

        new AlertDialog.Builder(this)
                .setTitle(R.string.menu_auto_capture)
                .setView(scroll)
                .setPositiveButton("Save", (d, w) -> {
                    int minutes = intervals[Math.max(0, choices.getCheckedRadioButtonId() - 1)];
                    AutoCapture.configure(this, minutes, !dontWake.isChecked());
                    Toast.makeText(this, "Auto capture: " + intervalLabel(minutes), Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showCapturing() {
        boolean capturing = CaptureRunner.isRunning();
        btnCapture.setEnabled(!capturing);
        btnCapture.setText(capturing ? R.string.capturing : R.string.capture_now);
        progressBar.setVisibility(capturing ? View.VISIBLE : View.GONE);
    }

    private void refreshReport() {
        shownCount = CaptureRunner.savedCount();
        Context appCtx = getApplicationContext();
        ioExecutor.execute(() -> {
            try {
                JSONArray all = store.loadAll();
                checkStoreWarning();
                String html = ReportRenderer.renderHtml(appCtx, all, CaptureRunner.deviceSubtitle());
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
                String html = ReportRenderer.renderHtml(appCtx, all, CaptureRunner.deviceSubtitle());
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
                String html = ReportRenderer.renderHtml(appCtx, all, CaptureRunner.deviceSubtitle());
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
                String html = ReportRenderer.renderHtml(appCtx, all, CaptureRunner.deviceSubtitle());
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
