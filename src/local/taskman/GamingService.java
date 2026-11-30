package local.taskman;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.Toast;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import rikka.shizuku.Shizuku;

public final class GamingService extends Service {
    static final String ACTION_SYNC = "sync";
    static final String ACTION_OFF = "off";
    private static final String CHANNEL_ID = "gaming_mode";
    private static final int NOTIFICATION_ID = 43;
    private static final int FGS_TYPE_SPECIAL_USE = 1073741824;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean restoring = false;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID, "Gaming Mode", NotificationManager.IMPORTANCE_LOW));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_SYNC : intent.getAction();
        boolean active = GamingMode.isActive(this);
        List<String> frozen = GamingMode.getFrozen(this);

        if (!ACTION_OFF.equals(action) && !active && frozen.isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }

        Notification notification = buildNotification(active, frozen.size());
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, FGS_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }

        if (ACTION_OFF.equals(action) && !this.restoring) {
            this.restoring = true;
            this.worker.execute(() -> {
                boolean shizukuReady;
                try {
                    shizukuReady = Shizuku.pingBinder() && Shizuku.checkSelfPermission() == 0;
                } catch (Exception e) {
                    shizukuReady = false;
                }
                if (!shizukuReady) {
                    this.ui.post(() -> {
                        this.restoring = false;
                        Toast.makeText(this, "Start Shizuku & allow Task Manager to restore frozen apps", Toast.LENGTH_LONG).show();
                        NotificationManager nm = getSystemService(NotificationManager.class);
                        nm.notify(NOTIFICATION_ID, buildNotification(GamingMode.isActive(this), GamingMode.getFrozen(this).size()));
                    });
                    return;
                }
                GamingMode.Report report = GamingMode.turnOffAndRestore(this);
                this.ui.post(() -> {
                    this.restoring = false;
                    if (GamingMode.getFrozen(this).isEmpty() && !GamingMode.isActive(this)) {
                        String msg = report.succeeded == 0
                            ? "Gaming Mode OFF"
                            : "Gaming Mode OFF · restored " + report.succeeded + (report.succeeded == 1 ? " app" : " apps");
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
                        stopForeground(STOP_FOREGROUND_REMOVE);
                        stopSelf();
                    } else {
                        Toast.makeText(this, "Restore incomplete (" + report.failed + " failed): open Task Manager", Toast.LENGTH_LONG).show();
                        NotificationManager nm = getSystemService(NotificationManager.class);
                        nm.notify(NOTIFICATION_ID, buildNotification(GamingMode.isActive(this), GamingMode.getFrozen(this).size()));
                    }
                });
            });
        }

        return START_STICKY;
    }

    private Notification buildNotification(boolean active, int frozenCount) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPending = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent offIntent = new Intent(this, GamingService.class).setAction(ACTION_OFF);
        PendingIntent offPending = PendingIntent.getForegroundService(this, 1, offIntent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        String title = active ? "Gaming Mode ON" : "Gaming Mode · restore pending";
        String text;
        if (frozenCount == 0) {
            text = "Active · stopped apps stay frozen until OFF";
        } else {
            text = frozenCount + (frozenCount == 1 ? " app frozen" : " apps frozen") + " · tap OFF to restore";
        }

        return new Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_power_off)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openPending)
            .setOngoing(true)
            .addAction(new Notification.Action.Builder((Icon) null, "Turn OFF & restore", offPending).build())
            .build();
    }

    @Override
    public void onDestroy() {
        this.worker.shutdownNow();
        super.onDestroy();
    }
}
