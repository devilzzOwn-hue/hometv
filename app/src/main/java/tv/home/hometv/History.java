package tv.home.hometv;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * "Continue watching": what was played on this Fire Stick (from the TV or a phone), newest first,
 * with the resume position for movies and episodes. Kept in one small file on the device only.
 * Every change is merged here on the device, so the TV and a phone never overwrite each other.
 */
public class History {
    private static final int MAX = 60;
    private final File file;
    private JSONArray items;

    public History(File dir) {
        file = new File(dir, "history.json");
    }

    private JSONArray load() {
        if (items != null) return items;
        items = new JSONArray();
        if (file.exists()) {
            try (InputStream in = new FileInputStream(file)) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                items = new JSONArray(new String(bo.toByteArray(), "UTF-8"));
            } catch (IOException | JSONException e) {
                items = new JSONArray();
            }
        }
        return items;
    }

    private void save() {
        try (FileOutputStream fo = new FileOutputStream(file)) {
            fo.write(load().toString().getBytes("UTF-8"));
        } catch (IOException ignored) { }
    }

    private int indexOf(String key) {
        JSONArray a = load();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && key.equals(o.optString("key"))) return i;
        }
        return -1;
    }

    private static JSONArray without(JSONArray a, int skip) {
        JSONArray o = new JSONArray();
        for (int i = 0; i < a.length(); i++) if (i != skip) o.put(a.opt(i));
        return o;
    }

    public synchronized JSONArray list(boolean hideAdult) {
        JSONArray out = new JSONArray();
        JSONArray a = load();
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null || (hideAdult && (o.optBoolean("adult") || (o.optJSONObject("v") != null && o.optJSONObject("v").optBoolean("adult"))))) continue;
            out.put(o);
        }
        return out;
    }

    /** Put an item at the front. Keeps the saved position if the same title was already there. */
    public synchronized void add(JSONObject item) throws JSONException {
        String key = item.optString("key");
        if (key.isEmpty() || item.toString().length() > 8000) return;
        JSONArray a = load();
        int i = indexOf(key);
        if (i >= 0) {
            JSONObject old = a.optJSONObject(i);
            if (!item.has("pos") && old != null && old.has("pos")) { item.put("pos", old.opt("pos")); item.put("dur", old.opt("dur")); }
            a = without(a, i);
        }
        item.put("t", System.currentTimeMillis());
        JSONArray nu = new JSONArray().put(item);
        for (int k = 0; k < a.length() && nu.length() < MAX; k++) nu.put(a.opt(k));
        items = nu;
        save();
    }

    public synchronized void progress(String key, double pos, double dur) throws JSONException {
        int i = indexOf(key);
        if (i < 0) return;
        JSONObject o = load().getJSONObject(i);
        o.put("pos", Math.max(0, Math.round(pos))).put("dur", Math.max(0, Math.round(dur)));
        save();
    }

    public synchronized void remove(String key) {
        int i = indexOf(key);
        if (i < 0) return;
        items = without(load(), i);
        save();
    }

    public synchronized void clear() {
        items = new JSONArray();
        save();
    }
}
