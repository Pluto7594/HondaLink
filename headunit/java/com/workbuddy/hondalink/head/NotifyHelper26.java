package com.workbuddy.hondalink.head;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;

/** API 26+ 通知实现; Android 4.2.2 设备不会加载本类。 */
final class NotifyHelper26 {
    private static final String CHANNEL_ID = "hhl_sync";

    private NotifyHelper26() {}

    static void ensureChannel(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "HondaLink 车辆同步",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        } catch (Throwable ignored) {
        }
    }

    static Notification build(Context c, String title, String text, PendingIntent contentIntent) {
        Notification.Builder b = new Notification.Builder(c, CHANNEL_ID);
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setShowWhen(false);
        if (contentIntent != null) b.setContentIntent(contentIntent);
        return b.build();
    }
}
