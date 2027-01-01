package com.workbuddy.hondalink.head;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机自启: 车机启动完成后直接拉起后台服务, 不显示任何界面。 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        SyncService.start(context);
    }
}
