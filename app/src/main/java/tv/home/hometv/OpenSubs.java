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
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Locale;
import java.util.TreeMap;

/**
 * Subtitles from OpenSubtitles.com (REST API). The user's own free account and API key are typed in
 * on the Settings page and stored only on this device (never in the app's public source code).
 * Downloads count against the account's daily quota, so every downloaded file is cached on the device.
 */
public class OpenSubs {
    public static class SubsException extends IOException {
        public SubsException(String m) { super(m); }
    }

    private static final String API = System.getProperty("hometv.os.api", "https://api.opensubtitles.com/api/v1");   // overridable only for local tests
<<<<<<< Updated upstream
    private static final String UA = "HomeTV v3.2";
=======
    private static final String UA = "HomeTV v3.4";
>>>>>>> Stashed changes

    private final Config cfg;
    private final File cacheDir;
    private String token = "", tokenFor = "", base = API;
    private long tokenAt = 0;

    public OpenSubs(Config cfg, File cacheDir) {
        this.cfg = cfg;
        this.cacheDir = new File(cacheDir, "subs");
        this.cacheDir.mkdirs();
    }

    public boolean configured() { return !cfg.osKey().isEmpty(); }

    private HttpURLConnection open(String url, String method, boolean auth) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(15000);
        c.setReadTimeout(25000);
        c.setRequestProperty("Api-Key", cfg.osKey());
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept", "application/json");
        if (auth && !token.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + token);
        return c;
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) { bo.write(b, 0, n); if (bo.size() > 6_000_000) break; }
        in.close();
        return new String(bo.toByteArray(), "UTF-8");
    }

    private JSONObject call(String url, String method, JSONObject body, boolean auth) throws IOException {
        HttpURLConnection c = open(url, method, auth);
        try {
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                OutputStream o = c.getOutputStream();
                o.write(body.toString().getBytes("UTF-8"));
                o.close();
            }
            int code = c.getResponseCode();
            String text = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
            JSONObject j;
            try { j = new JSONObject(text.isEmpty() ? "{}" : text); } catch (JSONException e) { j = new JSONObject(); }
            if (code == 401 || code == 403) {
                if (cfg.osKey().isEmpty()) throw new SubsException("Add your OpenSubtitles API key in Settings.");
                throw new SubsException("OpenSubtitles didn't accept the login or API key. Check them in Settings.");
            }
            if (code == 406 || code == 429) {
                String m = j.optString("message", "");
                throw new SubsException(m.toLowerCase(Locale.US).contains("download")
                        ? "Today's OpenSubtitles download limit is used up. It resets at 4 pm (midnight UTC)."
                        : "OpenSubtitles is busy. Try again in a few seconds.");
            }
            if (code >= 400) throw new SubsException("OpenSubtitles replied HTTP " + code);
            return j;
        } finally {
            c.disconnect();
        }
    }

    /** Signs in with the saved account (if any) so downloads use its larger daily quota. */
    private synchronized void login() {
        String user = cfg.osUser(), pass = cfg.osPass();
        if (user.isEmpty() || pass.isEmpty()) { token = ""; base = API; return; }
        String who = user + "\n" + pass.hashCode();
        if (!token.isEmpty() && who.equals(tokenFor) && System.currentTimeMillis() - tokenAt < 20L * 3600 * 1000) return;
        try {
            JSONObject r = call(API + "/login", "POST", new JSONObject().put("username", user).put("password", pass), false);
            token = r.optString("token", "");
            String b = r.optString("base_url", "");
            base = b.isEmpty() ? API : API.substring(0, API.indexOf("://") + 3) + b.replaceFirst("^https?://", "").replaceAll("/+$", "") + "/api/v1";
            tokenFor = who;
            tokenAt = System.currentTimeMillis();
        } catch (IOException | JSONException e) {
            token = "";            // fall back to anonymous downloads (5 a day)
            base = API;
        }
    }

    public void reset() { token = ""; tokenFor = ""; }

    /** Best English matches for a movie (season 0) or an episode, most downloaded first. */
    public JSONArray search(String title, String year, int season, int episode, String lang) throws IOException, JSONException {
        if (!configured()) throw new SubsException("To find subtitles online, add your OpenSubtitles details in Settings.");
        TreeMap<String, String> q = new TreeMap<>();          // the API wants parameters sorted and lower-case
        q.put("languages", lang.isEmpty() ? "en" : lang.toLowerCase(Locale.US));
        q.put("order_by", "download_count");
        q.put("query", title.toLowerCase(Locale.US).trim());
        if (season > 0) {
            q.put("type", "episode");
            q.put("season_number", String.valueOf(season));
            if (episode > 0) q.put("episode_number", String.valueOf(episode));
        } else {
            q.put("type", "movie");
            if (year.matches("\\d{4}")) q.put("year", year);
        }
        StringBuilder sb = new StringBuilder(API).append("/subtitles?");
        boolean first = true;
        for (java.util.Map.Entry<String, String> e : q.entrySet()) {
            if (!first) sb.append('&');
            first = false;
            sb.append(e.getKey()).append('=').append(URLEncoder.encode(e.getValue(), "UTF-8").replace("+", "%20"));
        }
        JSONArray data = call(sb.toString(), "GET", null, false).optJSONArray("data");
        JSONArray out = new JSONArray();
        for (int i = 0; data != null && i < data.length() && out.length() < 5; i++) {
            JSONObject a = data.optJSONObject(i) == null ? null : data.optJSONObject(i).optJSONObject("attributes");
            if (a == null) continue;
            JSONArray files = a.optJSONArray("files");
            if (files == null || files.length() == 0) continue;
            JSONObject f = files.optJSONObject(0);
            JSONObject fd = a.optJSONObject("feature_details");
            out.put(new JSONObject()
                    .put("file_id", f.optLong("file_id"))
                    .put("name", a.optString("release", f.optString("file_name", "")))
                    .put("title", fd == null ? "" : fd.optString("title", fd.optString("movie_name", "")))
                    .put("year", fd == null ? "" : fd.optString("year", ""))
                    .put("downloads", a.optInt("download_count"))
                    .put("hi", a.optBoolean("hearing_impaired")));
        }
        return out;
    }

    /** The subtitle file as WebVTT. Cached, so replaying a title costs no extra download. */
    public byte[] vtt(long fileId) throws IOException, JSONException {
        File f = new File(cacheDir, fileId + ".vtt");
        if (f.exists() && f.length() > 0) {
            try (InputStream in = new FileInputStream(f)) { return readAll(in).getBytes("UTF-8"); }
        }
        if (!configured()) throw new SubsException("Add your OpenSubtitles details in Settings.");
        login();
        JSONObject r = call(base + "/download", "POST", new JSONObject().put("file_id", fileId).put("sub_format", "webvtt"), true);
        String link = r.optString("link", "");
        if (link.isEmpty()) throw new SubsException("OpenSubtitles didn't return the file. Try another match.");
        HttpURLConnection c = (HttpURLConnection) new URL(link).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(25000);
        c.setRequestProperty("User-Agent", UA);
        String text;
        try {
            if (c.getResponseCode() >= 400) throw new SubsException("Subtitle download failed (HTTP " + c.getResponseCode() + ")");
            text = readAll(c.getInputStream());
        } finally {
            c.disconnect();
        }
        text = toVtt(text);
        byte[] bytes = text.getBytes("UTF-8");
        try (FileOutputStream fo = new FileOutputStream(f)) { fo.write(bytes); } catch (IOException ignored) { }
        trimCache();
        return bytes;
    }

    static String toVtt(String text) {
        if (text.startsWith("﻿")) text = text.substring(1);
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        if (!text.startsWith("WEBVTT")) text = "WEBVTT\n\n" + text.replaceAll("(\\d{1,2}:\\d{2}:\\d{2}),(\\d{3})", "$1.$2");
        return text;
    }

    private void trimCache() {
        File[] fs = cacheDir.listFiles();
        if (fs == null || fs.length <= 200) return;
        java.util.Arrays.sort(fs, new java.util.Comparator<File>() { @Override public int compare(File a, File b) { return Long.compare(a.lastModified(), b.lastModified()); } });
        for (int i = 0; i < fs.length - 200; i++) fs[i].delete();
    }
}
