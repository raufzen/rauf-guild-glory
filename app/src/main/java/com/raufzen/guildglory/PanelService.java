package com.raufzen.guildglory;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
 android.service.ForegroundService;
import androidx.core.app.NotificationCompat;
import timber.log.Timber;
import java.net.Socket;

public class PanelService extends ForegroundService {

    private static final int PANEL_NOTIFICATION_ID = 1001;
    private static final String CHANNEL_ID = "rauf.guild.glory.panel";
    private static final int PORT = 20000;

    @Override
    public void onCreate() {
        super.onCreate();
        Timber.i("PanelService: onCreate");
        startForeground(PANEL_NOTIFICATION_ID, panelNotification());
        ensurePanelRunning();
    }

    private Notification panelNotification() {
        Intent intent = new Intent(this, MainActivity.class);
        intent.setAction("android.intent.action.MAIN");
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_TASK_RESET_TASK_IF_NEEDED);
        PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        String channelName = "RAUF Guild Glory Panel";
        String channelDesc = "Panel service running in background";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Importance imm = Importance.LOW;
            android.app.NotificationChannel channel = new android.app.NotificationChannel(CHANNEL_ID, channelName, imm);
            getSystemService(android.app.NotificationManager.class).createNotificationChannel(channel);
        }

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("RAUF Guild Glory Panel")
                .setContentText("Panel running • 127.0.0.1:20000")
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_LOW)
                .build();
    }

    private void ensurePanelRunning() {
        // If port file exists and port is open, we're good.
        if (isPortOpen(PORT)) {
            Timber.i("PanelService: port %d already open", PORT);
            return;
        }
        // Delete stale port file if present
        try {
            new java.io.File(getFilesDir(), "port.txt").delete();
        } catch (Exception e) {
            Timber.w(e, "failed to delete stale port.txt");
        }
        // Trigger the panel start via bootstrap
        try {
            getModule("bootstrap").callAttr("restart", getFilesDir().getAbsolutePath(), PORT);
            Timber.i("PanelService: triggered bootstrap restart");
        } catch (Exception e) {
            Timber.e(e, "PanelService: bootstrap restart failed");
        }
        // Wait up to 15s for port to appear, polling every 500ms
        new Thread(() -> {
            for (int i = 0; i < 30; i++) {
                try { Thread.sleep(500); } catch (InterruptedException ignored) {}
                if (isPortOpen(PORT)) {
                    Timber.i("PanelService: port %d now open after %ds", PORT, i/20);
                    break;
                }
            }
            // If still not open, try a fresh start
            Timber.w("PanelService: port still not open after 15s, triggering full start");
            try {
                getModule("bootstrap").callAttr("start", getFilesDir().getAbsolutePath(), PORT);
            } catch (Exception e) {
                Timber.e(e, "PanelService: full start failed");
            }
        }).start();
    }

    /** Attempt a TCP connect to 127.0.0.1:PORT with a short timeout. */
    private boolean isPortOpen(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new java.net.InetSocketAddress("127.0.0.1", port), 3000); // 3s timeout
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        // Foreground service does not need binding
        return null;
    }

    // Keep the service alive across process death; Android will restart if
    // android:directBootAware is true (not needed for our use case).
}
