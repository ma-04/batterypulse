package io.github.batterypulse.capture;

import android.content.Context;
import android.util.Log;

import androidx.core.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Remembers failed captures, newest first, and whether the latest capture was one of them. */
public final class CaptureLog {

    public static final class Failure {
        public final long timeMs;
        public final boolean auto;
        public final String message;

        Failure(long timeMs, boolean auto, String message) {
            this.timeMs = timeMs;
            this.auto = auto;
            this.message = message;
        }
    }

    static final int MAX_ENTRIES = 50;
    private static final int MAX_MESSAGE_CHARS = 300;
    private static final String TAG = "BatteryPulse";
    private static final String FILE_NAME = "capture-log.json";

    // One lock for every instance, since the activity and the background job each make their own.
    private static final Object LOCK = new Object();

    private final AtomicFile file;

    public CaptureLog(Context context) {
        this(new File(context.getFilesDir(), FILE_NAME));
    }

    CaptureLog(File target) {
        file = new AtomicFile(target);
    }

    public void recordFailure(boolean auto, String message) {
        String text = message == null || message.trim().isEmpty() ? "Unknown error" : message.trim();
        if (text.length() > MAX_MESSAGE_CHARS) text = text.substring(0, MAX_MESSAGE_CHARS) + "…";
        Log.w(TAG, (auto ? "Auto" : "Manual") + " capture failed: " + text);
        synchronized (LOCK) {
            List<Failure> all = new ArrayList<>();
            all.add(new Failure(System.currentTimeMillis(), auto, text));
            all.addAll(failures());
            save(true, all.subList(0, Math.min(MAX_ENTRIES, all.size())));
        }
    }

    public void recordSuccess() {
        synchronized (LOCK) {
            if (latestFailure() != null) save(false, failures());
        }
    }

    /** The latest capture's failure, or null if it worked. */
    public Failure latestFailure() {
        synchronized (LOCK) {
            if (!read().optBoolean("latest_failed")) return null;
            List<Failure> all = failures();
            return all.isEmpty() ? null : all.get(0);
        }
    }

    public List<Failure> failures() {
        synchronized (LOCK) {
            List<Failure> out = new ArrayList<>();
            JSONArray arr = read().optJSONArray("failures");
            for (int i = 0; arr != null && i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) out.add(new Failure(o.optLong("t"), o.optBoolean("auto"), o.optString("message")));
            }
            return out;
        }
    }

    public void clear() {
        synchronized (LOCK) {
            file.delete();
        }
    }

    private JSONObject read() {
        try {
            return new JSONObject(new String(file.readFully(), StandardCharsets.UTF_8));
        } catch (IOException | JSONException e) {
            return new JSONObject();
        }
    }

    // A log that can't be written must not turn a good capture into a failed one.
    private void save(boolean latestFailed, List<Failure> failures) {
        FileOutputStream out = null;
        try {
            JSONArray arr = new JSONArray();
            for (Failure f : failures) {
                arr.put(new JSONObject().put("t", f.timeMs).put("auto", f.auto).put("message", f.message));
            }
            JSONObject root = new JSONObject().put("latest_failed", latestFailed).put("failures", arr);
            out = file.startWrite();
            out.write(root.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (IOException | JSONException e) {
            if (out != null) file.failWrite(out);
            Log.e(TAG, "Could not write the capture log", e);
        }
    }
}
