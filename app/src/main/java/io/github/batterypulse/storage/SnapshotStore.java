package io.github.batterypulse.storage;

import android.content.Context;

import androidx.core.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import io.github.batterypulse.parser.BatteryStatsParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Local JSON store for parsed battery snapshots (zero bundled personal data).
 * Uses AtomicFile for crash-safe persistence, quarantines corrupt store files
 * without silent overwrites, and validates/normalizes imported snapshots.
 */
public class SnapshotStore {

    public static final int MAX_STREAM_BYTES = 16 * 1024 * 1024;
    private static final String FILE_NAME = "snapshots.json";

    private final File storeFile;
    private String lastWarning;
    private boolean unreadable;

    public SnapshotStore(Context context) {
        Context appCtx = context.getApplicationContext();
        File filesDir = (appCtx != null ? appCtx : context).getFilesDir();
        this.storeFile = new File(filesDir, FILE_NAME);
    }

    public SnapshotStore(File targetFile) {
        if (targetFile == null) {
            throw new IllegalArgumentException("targetFile must not be null");
        }
        this.storeFile = targetFile;
    }

    public synchronized String consumeLastWarning() {
        String w = lastWarning;
        lastWarning = null;
        return w;
    }

    public synchronized JSONArray loadAll() {
        unreadable = false;
        File backupFile = new File(storeFile.getPath() + ".bak");
        if (!storeFile.exists() && !backupFile.exists()) {
            return new JSONArray();
        }
        AtomicFile atomicFile = new AtomicFile(storeFile);
        try (FileInputStream fis = atomicFile.openRead()) {
            String raw = readStreamUnbounded(fis);
            if (raw.trim().isEmpty()) {
                return new JSONArray();
            }
            JSONArray parsed = extractArray(raw);
            JSONArray normalized = new JSONArray();
            for (int i = 0; i < parsed.length(); i++) {
                JSONObject valid = normalizeSnapshot(parsed.optJSONObject(i));
                if (valid != null) {
                    normalized.put(valid);
                }
            }
            return normalized;
        } catch (FileNotFoundException e) {
            return new JSONArray();
        } catch (JSONException e) {
            quarantineCorruptStore(e);
            return new JSONArray();
        } catch (IOException e) {
            unreadable = true;
            lastWarning = "Unable to read snapshot store (" + e.getMessage() + "); existing file left untouched.";
            return new JSONArray();
        }
    }

    public synchronized void upsert(JSONObject snapshot) throws IOException, JSONException {
        JSONObject valid = normalizeSnapshot(snapshot);
        if (valid == null) {
            throw new JSONException("Snapshot must be a JSON object with a non-empty string 'id'.");
        }
        JSONArray incoming = new JSONArray();
        incoming.put(valid);
        mergeArray(incoming);
    }

    /** Saves a capture made by hand, in place of any other from the same minute and charge cycle. */
    public synchronized void upsertManual(JSONObject snapshot) throws IOException, JSONException {
        JSONObject valid = requireValid(snapshot);
        List<JSONObject> kept = new ArrayList<>();
        JSONArray existing = loadForUpdate();
        for (int i = 0; i < existing.length(); i++) {
            JSONObject o = existing.getJSONObject(i);
            if (!sameId(valid, o) || !AutoSnapshots.sameCycle(valid, o)) {
                kept.add(o);
            } else if (AutoSnapshots.isAuto(o)) {
                AutoSnapshots.carryOver(valid, o);
            }
        }
        saveWithUniqueId(kept, valid);
    }

    /** Saves an automatic capture in place of earlier automatic ones from the same charge cycle. */
    public synchronized void upsertAuto(JSONObject snapshot) throws IOException, JSONException {
        JSONObject valid = requireValid(snapshot);
        AutoSnapshots.mark(valid);
        List<JSONObject> kept = new ArrayList<>();
        JSONArray existing = loadForUpdate();
        for (int i = existing.length() - 1; i >= 0; i--) {
            JSONObject o = existing.getJSONObject(i);
            if (!AutoSnapshots.sameCycle(valid, o)) {
                kept.add(o);
            } else if (AutoSnapshots.isAuto(o)) {
                AutoSnapshots.carryOver(valid, o);
            } else if (sameId(valid, o)) {
                return;   // captured by hand within the same minute
            } else {
                kept.add(o);
            }
        }
        saveWithUniqueId(kept, valid);
    }

    private static JSONObject requireValid(JSONObject snapshot) throws JSONException {
        JSONObject valid = normalizeSnapshot(snapshot);
        if (valid == null) {
            throw new JSONException("Snapshot must be a JSON object with a non-empty string 'id'.");
        }
        return valid;
    }

    private static boolean sameId(JSONObject a, JSONObject b) throws JSONException {
        return a.getString("id").equals(b.getString("id"));
    }

    /** Ids are clock times, which repeat across charge cycles when the clock goes back. */
    private void saveWithUniqueId(List<JSONObject> kept, JSONObject added) throws IOException, JSONException {
        Set<String> used = new HashSet<>();
        for (JSONObject o : kept) used.add(o.getString("id"));
        String base = added.getString("id");
        for (int n = 2; used.contains(added.getString("id")); n++) added.put("id", base + "-" + n);
        kept.add(added);
        saveSorted(kept);
    }

    public synchronized int importFromJsonString(String jsonText) throws IOException, JSONException {
        if (jsonText == null || jsonText.trim().isEmpty()) {
            throw new JSONException("Empty JSON input.");
        }
        JSONArray incoming = extractArray(jsonText);
        return mergeArray(incoming);
    }

    public synchronized boolean deleteById(String id) throws IOException, JSONException {
        if (id == null || id.trim().isEmpty()) {
            return false;
        }
        JSONArray existing = loadAll();
        JSONArray kept = new JSONArray();
        boolean removed = false;
        for (int i = 0; i < existing.length(); i++) {
            JSONObject obj = existing.optJSONObject(i);
            if (obj == null) continue;
            if (id.equals(obj.optString("id"))) {
                removed = true;
            } else {
                kept.put(obj);
            }
        }
        if (removed) {
            save(kept);
        }
        return removed;
    }

    public synchronized void clearAll() throws IOException {
        AtomicFile atomicFile = new AtomicFile(storeFile);
        atomicFile.delete();
        if (storeFile.exists()) {
            throw new IOException("Failed to clear snapshot store: " + storeFile.getName());
        }
        File parent = storeFile.getParentFile();
        if (parent != null && parent.isDirectory()) {
            File[] badFiles = parent.listFiles((dir, name) ->
                    name.startsWith("snapshots.bad-") && name.endsWith(".json"));
            if (badFiles != null) {
                for (File f : badFiles) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
        lastWarning = null;
    }

    public synchronized String exportJsonString() throws JSONException {
        JSONObject wrapper = new JSONObject();
        wrapper.put("format", "batterypulse-v1");
        wrapper.put("snapshots", loadAll());
        return wrapper.toString();
    }

    private int mergeArray(JSONArray incoming) throws IOException, JSONException {
        JSONArray existing = loadForUpdate();
        Map<String, JSONObject> byId = new LinkedHashMap<>();
        for (int i = 0; i < existing.length(); i++) {
            JSONObject o = normalizeSnapshot(existing.optJSONObject(i));
            if (o != null) {
                byId.put(o.getString("id"), o);
            }
        }
        int addedOrUpdated = 0;
        for (int i = 0; i < incoming.length(); i++) {
            JSONObject o = normalizeSnapshot(incoming.optJSONObject(i));
            if (o != null) {
                byId.put(o.getString("id"), o);
                addedOrUpdated++;
            }
        }
        if (addedOrUpdated == 0) {
            return 0;
        }
        saveSorted(new ArrayList<>(byId.values()));
        return addedOrUpdated;
    }

    private JSONArray loadForUpdate() throws IOException {
        JSONArray existing = loadAll();
        // Not based on lastWarning: with no screen open to show it, it can outlive the problem.
        if (unreadable) {
            throw new IOException("Refusing to overwrite unreadable snapshot store: " + lastWarning);
        }
        return existing;
    }

    private void saveSorted(List<JSONObject> sorted) throws IOException {
        Collections.sort(sorted, (a, b) -> a.optString("id").compareTo(b.optString("id")));
        JSONArray out = new JSONArray();
        for (JSONObject o : sorted) {
            out.put(o);
        }
        save(out);
    }

    private void save(JSONArray arr) throws IOException {
        File parent = storeFile.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        AtomicFile atomicFile = new AtomicFile(storeFile);
        FileOutputStream fos = null;
        try {
            fos = atomicFile.startWrite();
            fos.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            fos.flush();
            atomicFile.finishWrite(fos);
        } catch (IOException e) {
            if (fos != null) {
                atomicFile.failWrite(fos);
            }
            throw e;
        }
    }

    private void quarantineCorruptStore(Exception cause) {
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(new Date());
        File parent = storeFile.getParentFile();
        File quarantined = new File(parent, "snapshots.bad-" + ts + ".json");
        boolean moved = false;
        if (storeFile.exists()) {
            moved = storeFile.renameTo(quarantined);
        } else {
            File backupFile = new File(storeFile.getPath() + ".bak");
            if (backupFile.exists()) {
                moved = backupFile.renameTo(quarantined);
            }
        }
        String reason = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
        if (moved) {
            lastWarning = "Corrupt snapshot store was quarantined to " + quarantined.getName()
                    + " (" + reason + "). Starting with an empty history.";
        } else {
            unreadable = true;
            lastWarning = "Snapshot store could not be read (" + reason
                    + ") and could not be quarantined; existing file was left untouched.";
        }
    }

    private static JSONObject normalizeSnapshot(JSONObject raw) {
        if (raw == null) {
            return null;
        }
        Object rawId = raw.opt("id");
        if (!(rawId instanceof String)) {
            return null;
        }
        String id = ((String) rawId).trim();
        if (id.isEmpty()) {
            return null;
        }
        try {
            JSONObject copy = new JSONObject(raw.toString());
            copy.put("id", id);
            Object rawLabel = copy.opt("label");
            if (!(rawLabel instanceof String) || ((String) rawLabel).trim().isEmpty()) {
                copy.put("label", id);
            } else {
                copy.put("label", ((String) rawLabel).trim());
            }
            copy.put("hourly", sanitizeObjectArray(copy.opt("hourly")));
            copy.put("top_apps", sanitizeObjectArray(copy.opt("top_apps")));
            if (copy.has("top_off_apps")) {
                copy.put("top_off_apps", sanitizeObjectArray(copy.opt("top_off_apps")));
            }
            if (copy.has("top_wakeupap")) {
                copy.put("top_wakeupap", sanitizeObjectArray(copy.opt("top_wakeupap")));
            }
            if (copy.has("mcast_holders")) {
                copy.put("mcast_holders", sanitizeObjectArray(copy.opt("mcast_holders")));
            }
            if (copy.has("ble_holders")) {
                copy.put("ble_holders", sanitizeObjectArray(copy.opt("ble_holders")));
            }
            copy.put("top_wakes", sanitizeObjectArray(copy.opt("top_wakes")));
            JSONArray wls = sanitizeObjectArray(copy.opt("top_wls"));
            for (int i = 0; i < wls.length(); i++) {
                JSONObject wl = wls.optJSONObject(i);
                if (wl != null && wl.has("tag")) {
                    String rawTag = wl.optString("tag", "");
                    String cleanTag = BatteryStatsParser.redactTag(rawTag);
                    if (cleanTag.length() > 52) cleanTag = cleanTag.substring(0, 52);
                    wl.put("tag", cleanTag);
                }
            }
            copy.put("top_wls", wls);
            JSONObject usage = copy.optJSONObject("usage");
            if (usage != null) {
                usage.put("hours", sanitizeObjectArray(usage.opt("hours")));
            } else {
                copy.remove("usage");
            }
            return copy;
        } catch (JSONException e) {
            return null;
        }
    }

    private static JSONArray sanitizeObjectArray(Object raw) {
        JSONArray clean = new JSONArray();
        if (raw instanceof JSONArray) {
            JSONArray arr = (JSONArray) raw;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null) {
                    clean.put(item);
                }
            }
        }
        return clean;
    }

    private static JSONArray extractArray(String raw) throws JSONException {
        String trimmed = raw.trim();
        if (trimmed.startsWith("[")) {
            return new JSONArray(trimmed);
        }
        if (trimmed.startsWith("{")) {
            JSONObject obj = new JSONObject(trimmed);
            if (obj.has("snapshots") && obj.optJSONArray("snapshots") != null) {
                return obj.getJSONArray("snapshots");
            }
        }
        throw new JSONException("Expected a JSON array or an object containing a 'snapshots' array.");
    }

    public static String readStream(InputStream in) throws IOException {
        return readStreamInternal(in, MAX_STREAM_BYTES);
    }

    private static String readStreamUnbounded(InputStream in) throws IOException {
        return readStreamInternal(in, Integer.MAX_VALUE);
    }

    private static String readStreamInternal(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(16384);
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new IOException("File exceeds 16 MB safety limit");
            }
            baos.write(buf, 0, n);
        }
        return baos.toString(StandardCharsets.UTF_8.name());
    }
}
