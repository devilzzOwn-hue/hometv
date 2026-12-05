package tv.home.hometv;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.TimeZone;

/** Portal login details, entered once on the Settings screen and stored on the Fire Stick. */
public class Config {
    public static final String[] KEYS = {"portal_url", "mac", "serial", "device_id", "device_id2", "model", "timezone"};

    private final SharedPreferences sp;

    public Config(Context ctx) {
        sp = ctx.getSharedPreferences("config", Context.MODE_PRIVATE);
    }

    public String get(String key) {
        String v = sp.getString(key, "");
        if (v == null || v.isEmpty()) {
            if ("model".equals(key)) return "MAG424";
            if ("timezone".equals(key)) return TimeZone.getDefault().getID();
            if ("device_id2".equals(key)) return sp.getString("device_id", "");
            return "";
        }
        return v;
    }

    /** Let phones / laptops on the same Wi-Fi open the full app (not just Settings). */
    public boolean allowLan() { return sp.getBoolean("allow_lan", true); }

    public boolean singleStream() {
        return sp.getBoolean("single_stream", true);
    }

    public boolean isConfigured() {
        return !get("portal_url").isEmpty() && !get("mac").isEmpty();
    }

    public String pin() { return sp.getString("parental_pin", ""); }

    /** "Continue watching" on Home. Can be switched off in Settings. */
    public boolean historyOn() { return sp.getBoolean("history", true); }

    /** Use the Fire Stick's built-in video player (ExoPlayer) instead of the web player. */
    public boolean nativePlayer() { return sp.getBoolean("native_player", true); }

    /** Keep the local server running in the background so phones can watch while the TV shows another app. */
    public boolean backgroundServer() { return sp.getBoolean("background_server", true); }

    /** OpenSubtitles.com login + API key: typed in on the Settings page, kept only on this device. */
    public String osUser() { return sp.getString("os_user", ""); }
    public String osPass() { return sp.getString("os_pass", ""); }
    public String osKey()  { return sp.getString("os_key", ""); }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        for (String k : KEYS) o.put(k, sp.getString(k, ""));
        o.put("model", get("model"));
        o.put("timezone", get("timezone"));
        o.put("single_stream", singleStream());
        o.put("allow_lan", allowLan());
        o.put("configured", isConfigured());
        o.put("pin_set", !pin().isEmpty());
        o.put("history", historyOn());
        o.put("native_player", nativePlayer());
        o.put("background_server", backgroundServer());
        o.put("os_user", osUser());                    // never the password or API key, only whether they are set
        o.put("os_pass_set", !osPass().isEmpty());
        o.put("os_key_set", !osKey().isEmpty());
        return o;
    }

    public void save(JSONObject o) {
        SharedPreferences.Editor e = sp.edit();
        for (String k : KEYS) {
            if (o.has(k)) e.putString(k, o.optString(k, "").trim());
        }
        if (o.has("single_stream")) e.putBoolean("single_stream", o.optBoolean("single_stream", true));
        if (o.has("allow_lan")) e.putBoolean("allow_lan", o.optBoolean("allow_lan", true));
        if (o.has("history")) e.putBoolean("history", o.optBoolean("history", true));
        if (o.has("native_player")) e.putBoolean("native_player", o.optBoolean("native_player", true));
        if (o.has("background_server")) e.putBoolean("background_server", o.optBoolean("background_server", true));
        if (o.has("os_user")) e.putString("os_user", o.optString("os_user", "").trim());
        String osPass = o.optString("os_pass", "");
        if (!osPass.isEmpty()) e.putString("os_pass", osPass);          // blank = keep the current one
        String osKey = o.optString("os_key", "").trim();
        if (!osKey.isEmpty()) e.putString("os_key", osKey);
        if (o.optBoolean("os_forget", false)) { e.remove("os_user"); e.remove("os_pass"); e.remove("os_key"); }
        String pin = o.optString("parental_pin", "").trim();
        if (pin.matches("\\d{4,8}")) e.putString("parental_pin", pin);   // blank = keep the current PIN
        e.commit();
    }
}
