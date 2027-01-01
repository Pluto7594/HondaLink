package com.workbuddy.hondalink.head;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.os.Build;

import java.lang.reflect.Method;

/**
 * 通知兼容层(API 17 路径)。
 * API 26+ 的 NotificationChannel 逻辑全部隔离在 NotifyHelper26, 这里只通过反射触达,
 * 保证 Android 4.2.2 的 Dalvik 在类校验阶段完全碰不到高版本类。
 */
final class NotifyHelper {
    private static final String CLS_26 = "com.workbuddy.hondalink.head.NotifyHelper26";

    private NotifyHelper() {}

    static void ensureChannel(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            Class<?> cls = Class.forName(CLS_26);
            Method m = cls.getMethod("ensureChannel", Context.class);
            m.invoke(null, c);
        } catch (Throwable ignored) {
        }
    }

    static Notification build(Context c, String title, String text, PendingIntent contentIntent) {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                Class<?> cls = Class.forName(CLS_26);
                Method m = cls.getMethod("build", Context.class, String.class, String.class, PendingIntent.class);
                Object n = m.invoke(null, c, title, text, contentIntent);
                if (n instanceof Notification) return (Notification) n;
            } catch (Throwable ignored) {
                // 回退到旧构造方式
            }
        }
        Notification.Builder b = new Notification.Builder(c);
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setShowWhen(false);
        if (contentIntent != null) b.setContentIntent(contentIntent);
        return b.build();
    }
}
