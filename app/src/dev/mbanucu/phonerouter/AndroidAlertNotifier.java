package dev.mbanucu.phonerouter;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import dev.mbanucu.phonerouter.core.alert.AlertNotificationSink;
import dev.mbanucu.phonerouter.core.alert.AndroidNotificationAlertChannel;

/** Thin Android NotificationManager adapter for core alert notifications. */
final class AndroidAlertNotifier implements AlertNotificationSink {
  private static final String CHANNEL_NAME = "phone-router alerts";

  private final Context context;
  private final NotificationManager manager;

  AndroidAlertNotifier(Context context, NotificationManager manager) {
    if (context == null) {
      throw new IllegalArgumentException("context must not be null");
    }
    if (manager == null) {
      throw new IllegalArgumentException("manager must not be null");
    }
    this.context = context;
    this.manager = manager;
  }

  void ensureChannel() {
    NotificationChannel channel =
        new NotificationChannel(
            AndroidNotificationAlertChannel.CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH);
    channel.setDescription("tunnel rotation, failure and leak alerts");
    manager.createNotificationChannel(channel);
  }

  @Override
  public void post(String title, String text) {
    Notification notification =
        new Notification.Builder(context, AndroidNotificationAlertChannel.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_router)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_ALARM)
            .build();
    manager.notify(AndroidNotificationAlertChannel.NOTIFICATION_ID, notification);
  }
}
