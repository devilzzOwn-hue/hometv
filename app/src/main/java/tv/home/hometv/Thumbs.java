package tv.home.hometv;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.Semaphore;

/**
 * Posters and channel logos, shrunk once to the size they are shown at and kept on the device.
 * Providers often send full-size pictures (1–3 MB each); decoding dozens of those is what makes
 * scrolling slow on a Fire Stick. A small JPEG decodes many times faster and uses far less memory.
 */
public class Thumbs {
    private final File dir;
    private final Semaphore slots = new Semaphore(4);      // at most 4 downloads at once
    private static final int MAX_FILES = 2500;

    public Thumbs(File cacheDir) {
        dir = new File(cacheDir, "img");
        dir.mkdirs();
    }

    private static String hash(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 12; i++) sb.append(String.format("%02x", d[i]));
            return sb.toString();
        } catch (Exception e) { return Integer.toHexString(s.hashCode()); }
    }

    private static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) { bo.write(b, 0, n); if (bo.size() > max) throw new IOException("too big"); }
        in.close();
        return bo.toByteArray();
    }

    /** JPEG bytes no wider than w pixels, or null if the picture can't be fetched or decoded. */
    public byte[] get(String url, int w) {
        if (url == null || !url.matches("(?i)https?://.+")) return null;
        w = Math.max(80, Math.min(1280, w));
        File f = new File(dir, hash(url) + "-" + w + ".jpg");
        if (f.exists() && f.length() > 0) {
            try (InputStream in = new FileInputStream(f)) { return readAll(in, 4_000_000); } catch (IOException ignored) { }
        }
        boolean got = false;
        try {
            slots.acquire(); got = true;
            if (f.exists() && f.length() > 0) {                    // another request just made it
                try (InputStream in = new FileInputStream(f)) { return readAll(in, 4_000_000); }
            }
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3");
            byte[] raw;
            try {
                if (c.getResponseCode() >= 400) return null;
                raw = readAll(c.getInputStream(), 15_000_000);
            } finally { c.disconnect(); }

            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            if (o.outWidth <= 0) return null;
            int sample = 1;
            while (o.outWidth / (sample * 2) >= w) sample *= 2;
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = sample;
            Bitmap bm = BitmapFactory.decodeByteArray(raw, 0, raw.length, d);
            if (bm == null) return null;
            if (bm.getWidth() > w * 1.25) {
                Bitmap s = Bitmap.createScaledBitmap(bm, w, Math.max(1, Math.round(bm.getHeight() * (w / (float) bm.getWidth()))), true);
                if (s != bm) bm.recycle();
                bm = s;
            }
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.JPEG, 82, bo);
            bm.recycle();
            byte[] out = bo.toByteArray();
            try (FileOutputStream fo = new FileOutputStream(f)) { fo.write(out); } catch (IOException ignored) { }
            trim();
            return out;
        } catch (Throwable t) {          // includes OutOfMemoryError on a huge picture
            return null;
        } finally {
            if (got) slots.release();
        }
    }

    private long lastTrim = 0;
    private synchronized void trim() {
        if (System.currentTimeMillis() - lastTrim < 60000) return;
        lastTrim = System.currentTimeMillis();
        File[] fs = dir.listFiles();
        if (fs == null || fs.length <= MAX_FILES) return;
        Arrays.sort(fs, new Comparator<File>() { @Override public int compare(File a, File b) { return Long.compare(a.lastModified(), b.lastModified()); } });
        for (int i = 0; i < fs.length - MAX_FILES; i++) fs[i].delete();
    }
}
