package com.workbuddy.hondalink.phone;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;

/**
 * 手机端后台保活看门狗: 用 AlarmManager 定时(60s)拉起 {@link KeepAliveReceiver},
 * 由接收器确认配对有效时把 {@link LinkService} 拉回前台并重新排下一次闹钟。
 * 不依赖精确闹钟权限(setAndAllowWhileIdle 在 Doze 下也会触发, 只是可能被延后)。
 */
final class KeepAlive {
    static final String ACTION_WATCHDOG = "com.workbuddy.hondalink.phone.action.WATCHDOG";
    static final long PERIOD_MS = 60_000L;
    private static final int REQ_CODE = 7001;

    private KeepAlive() {}

    private static PendingIntent pending(Context c) {
        Intent i = new Intent(c, KeepAliveReceiver.class).setAction(ACTION_WATCHDOG);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(c, REQ_CODE, i, flags);
    }

    static void schedule(Context c, long delayMs) {
        try {
            AlarmManager am = (AlarmManager) c.getApplicationContext().getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            long at = SystemClock.elapsedRealtime() + Math.max(1000L, delayMs);
            PendingIntent pi = pending(c);
            if (Build.VERSION.SDK_INT >= 23) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
            } else {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
            }
        } catch (Throwable ignored) {}
    }

    static void cancel(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getApplicationContext().getSystemService(Context.ALARM_SERVICE);
            if (am != null) am.cancel(pending(c));
        } catch (Throwable ignored) {}
    }
}
