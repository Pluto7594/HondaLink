package com.workbuddy.hondalink.head;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * AlarmManager 每 5s 一次的看门狗:
 *  - 无条件调用 SyncService.start(幂等): 进程被杀则重建服务, 服务存活则走 onStartCommand
 *    自动补齐锁/线程, 双端一致地兜住"退出后台/被划掉/被清理"的场景。
 */
public class WatchdogReceiver extends BroadcastReceiver {
    public static final String ACTION_TICK = "com.workbuddy.hondalink.head.WATCHDOG";

    @Override
    public void onReceive(Context context, Intent intent) {
        SyncService.start(context);
    }
}
