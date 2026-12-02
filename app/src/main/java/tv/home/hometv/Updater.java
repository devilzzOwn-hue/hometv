package tv.home.hometv;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * In-app updates: looks at the latest GitHub release of this app, downloads HomeTV.apk and hands it to
 * Android's installer (the user confirms on screen). Release tags are "build-N" and the app's
 * versionCode is the same N, so a bigger N means a newer app.
 */
public class Updater {
    private static final String LATEST = "https://api.github.com/repos/devilzzOwn-hue/hometv/releases/latest";
    private static final String ACTION = "tv.home.hometv.INSTALL_RESULT";

    private final Context ctx;
    private volatile String state = "idle", message = "";
    private volatile int percent = 0;
    private volatile JSONObject latest;
    private volatile long checkedAt = 0;

    public Updater(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    public int installedCode() {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionCode;
        } catch (Exception e) { return 0; }
    }

    public String installedName() {
        try { return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName; }
        catch (Exception e) { return ""; }
    }

    private static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "HomeTV-updater");
        try {
            if (c.getResponseCode() >= 400) throw new IOException("GitHub replied HTTP " + c.getResponseCode());
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return new String(bo.toByteArray(), "UTF-8");
        } finally {
            c.disconnect();
        }
    }

    /** {available, current, latest, name, notes}. Cached for an hour unless forced. */
    public synchronized JSONObject check(boolean force) throws JSONException {
        JSONObject out = new JSONObject().put("current", installedCode()).put("current_name", installedName()).put("state", state);
        try {
            if (force || latest == null || System.currentTimeMillis() - checkedAt > 3600_000L) {
                latest = new JSONObject(get(LATEST));
                checkedAt = System.currentTimeMillis();
            }
            int n = 0;
            try { n = Integer.parseInt(latest.optString("tag_name", "").replaceAll("\\D", "")); } catch (NumberFormatException ignored) { }
            String apk = "";
            JSONArray assets = latest.optJSONArray("assets");
            for (int i = 0; assets != null && i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a != null && a.optString("name").endsWith(".apk")) apk = a.optString("browser_download_url");
            }
            out.put("latest", n).put("available", n > installedCode() && !apk.isEmpty())
               .put("name", latest.optString("name", "")).put("notes", latest.optString("body", ""));
        } catch (IOException e) {
            out.put("available", false).put("error", "Couldn't reach GitHub: " + e.getMessage());
        }
        return out;
    }

    public JSONObject status() throws JSONException {
        return new JSONObject().put("state", state).put("percent", percent).put("message", message);
    }

    /** Download the newest APK and open Android's "install update?" screen. Runs in the background. */
    public synchronized void start() {
        if ("downloading".equals(state) || "installing".equals(state)) return;
        state = "downloading"; percent = 0; message = "";
        new Thread(new Runnable() { @Override public void run() { Updater.this.run(); } }, "hometv-update").start();
    }

    private void run() {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !ctx.getPackageManager().canRequestPackageInstalls()) {
                state = "permission";
                message = "Allow Home TV to install updates: turn on Home TV in the screen that just opened, then press Back and choose Update again.";
                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { ctx.startActivity(i); } catch (Exception e) {
                    message = "On the Fire Stick open Settings → My Fire TV → Developer options → Install unknown apps, turn on Home TV, then choose Update again.";
                }
                return;
            }
            JSONObject info = check(true);
            if (!info.optBoolean("available")) { state = "idle"; message = "You already have the latest version."; return; }
            String url = "";
            JSONArray assets = latest.optJSONArray("assets");
            long size = 0;
            for (int i = 0; assets != null && i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a != null && a.optString("name").endsWith(".apk")) { url = a.optString("browser_download_url"); size = a.optLong("size"); }
            }
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "HomeTV-updater");
            // GitHub redirects to another https host; follow it by hand to be safe on old Android versions
            for (int hop = 0; hop < 5; hop++) {
                int code = c.getResponseCode();
                if (code / 100 != 3) break;
                String loc = c.getHeaderField("Location");
                c.disconnect();
                c = (HttpURLConnection) new URL(new URL(url), loc).openConnection();
                c.setConnectTimeout(20000);
                c.setReadTimeout(30000);
                c.setRequestProperty("User-Agent", "HomeTV-updater");
            }
            if (c.getResponseCode() >= 400) throw new IOException("Download failed (HTTP " + c.getResponseCode() + ")");
            if (size <= 0) size = c.getContentLength();

            PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(ctx.getPackageName());
            int id = pi.createSession(params);
            PackageInstaller.Session s = pi.openSession(id);
            try (InputStream in = c.getInputStream(); OutputStream o = s.openWrite("HomeTV.apk", 0, size > 0 ? size : -1)) {
                byte[] b = new byte[65536];
                long got = 0;
                int n;
                while ((n = in.read(b)) > 0) {
                    o.write(b, 0, n);
                    got += n;
                    if (size > 0) percent = (int) Math.min(99, got * 100 / size);
                }
                s.fsync(o);
            } finally {
                c.disconnect();
            }
            state = "installing"; percent = 100;
            message = "Confirm the update on screen. Home TV closes while it installs; open it again afterwards.";
            BroadcastReceiver rcv = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    int st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                    if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                        Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                        if (confirm != null) { confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); context.startActivity(confirm); }
                    } else if (st == PackageInstaller.STATUS_SUCCESS) {
                        state = "done"; message = "Updated.";
                    } else {
                        state = "error";
                        String m = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                        message = "The update didn't install" + (m == null || m.isEmpty() ? "." : ": " + m);
                        try { context.unregisterReceiver(this); } catch (Exception ignored) { }
                    }
                }
            };
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(rcv, new IntentFilter(ACTION), 4 /* Context.RECEIVER_NOT_EXPORTED */);
            else ctx.registerReceiver(rcv, new IntentFilter(ACTION));
            int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_UPDATE_CURRENT | 0x02000000 /* FLAG_MUTABLE */ : PendingIntent.FLAG_UPDATE_CURRENT;
            Intent cb = new Intent(ACTION).setPackage(ctx.getPackageName());
            PendingIntent piCb = PendingIntent.getBroadcast(ctx, id, cb, flags);
            s.commit(piCb.getIntentSender());
            s.close();
        } catch (Exception e) {
            state = "error";
            message = "Update failed: " + e.getMessage();
        }
    }
}
