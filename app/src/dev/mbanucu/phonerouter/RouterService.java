package dev.mbanucu.phonerouter;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.IBinder;

import dev.mbanucu.phonerouter.core.ServiceState;

/** Foreground service hosting the phone-router directory. */
public final class RouterService extends Service {
    private static final ServiceState STATE = new ServiceState();
    private NotificationManager notificationManager;

    public static boolean isRunning() {
        return STATE.isRunning();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        notificationManager = getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(
                ServiceState.CHANNEL_ID,
                STATE.title(),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("phone-router directory service");
        notificationManager.createNotificationChannel(channel);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ServiceState.ACTION_STOP.equals(action)) {
            STATE.stop();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }

        STATE.start();
        Notification notification = buildNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(ServiceState.NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(ServiceState.NOTIFICATION_ID, notification);
        }
        return START_STICKY;
    }

    private Notification buildNotification() {
        Intent launchIntent = new Intent(this, MainActivity.class);
        PendingIntent launchPending = PendingIntent.getActivity(
                this, 0, launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopIntent = new Intent(this, RouterService.class)
                .setAction(ServiceState.ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(
                this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Action stopAction = new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_stat_router),
                STATE.stopActionLabel(),
                stopPending).build();

        return new Notification.Builder(this, ServiceState.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_router)
                .setContentTitle(STATE.title())
                .setContentText(STATE.text())
                .setContentIntent(launchPending)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .addAction(stopAction)
                .build();
    }

    @Override
    public void onDestroy() {
        STATE.stop();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
