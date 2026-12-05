package tv.home.hometv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Keeps Home TV's local server running in the background, so phones on the Wi-Fi (or Tailscale) can watch
 * even while the TV is showing another app. Switched on/off by "Keep phone watching available" in Settings.
 */
public class ServerService extends Service {
    public static final int PORT = 8765;
    private static final String CHANNEL = "hometv_server";
    private static LocalServer server;

    /** The one local server for the whole app (shared by the screen and this service). */
    public static synchronized LocalServer server(Context ctx) {
        if (server == null) {
            server = new LocalServer(ctx.getApplicationContext(), PORT);
            server.start();
        }
        return server;
    }

    /** Start or stop the background service to match the setting. */
    public static void apply(Context ctx) {
        Context app = ctx.getApplicationContext();
        Intent i = new Intent(app, ServerService.class);
        try {
            if (new Config(app).backgroundServer()) {
                if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i); else app.startService(i);
            } else {
                app.stopService(i);
            }
        } catch (Exception ignored) { }        // e.g. not allowed right now; the app still works while open
    }

    @Override public void onCreate() {
        super.onCreate();
        server(this);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Phone watching", NotificationManager.IMPORTANCE_MIN));
            b = new Notification.Builder(this, CHANNEL);
        } else {
            b = new Notification.Builder(this).setPriority(Notification.PRIORITY_MIN);
        }
        Intent open = new Intent(this, MainActivity.class);
        int fl = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        b.setSmallIcon(R.mipmap.ic_launcher)
         .setContentTitle("Home TV")
         .setContentText("Phones can watch on this Wi-Fi")
         .setOngoing(true)
         .setContentIntent(PendingIntent.getActivity(this, 0, open, fl));
        Notification n = b.build();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            else startForeground(1, n);
        } catch (Exception e) {
            stopSelf();
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        server(this);
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    /** After the Fire Stick restarts, bring phone watching back without opening the app. */
    public static class Boot extends BroadcastReceiver {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) apply(ctx);
        }
    }
}
