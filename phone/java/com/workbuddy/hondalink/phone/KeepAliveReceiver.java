package com.workbuddy.hondalink.phone;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 后台保活接收器:
 *  - 开机 / 应用更新后: 已配对则拉起 {@link LinkService} 并排看门狗;
 *  - 看门狗闹钟: 服务被系统杀掉则重新拉起, 并排下一次闹钟;
 *  - 未配对时不做任何事(不驻留服务)。
 */
public class KeepAliveReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            Context app = context.getApplicationContext();
            if (!Store.isPaired(app)) {
                KeepAlive.cancel(app);
                return;
            }
            LinkService.start(app);
            String action = intent == null ? "" : String.valueOf(intent.getAction());
            if (KeepAlive.ACTION_WATCHDOG.equals(action)
                    || Intent.ACTION_BOOT_COMPLETED.equals(action)
                    || "android.intent.action.QUICKBOOT_POWERON".equals(action)
                    || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
                KeepAlive.schedule(app, KeepAlive.PERIOD_MS);
            }
        } catch (Throwable ignored) {}
    }
}
