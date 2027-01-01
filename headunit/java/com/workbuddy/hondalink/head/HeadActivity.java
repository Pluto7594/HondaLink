package com.workbuddy.hondalink.head;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 车机端唯一界面: 仅首次配对时显示。
 *  - 已配对: onCreate 直接启动服务并 finish, 不显示任何界面;
 *  - 未配对: 显示 6 位配对码 / 设备 ID / 本机 IP, 收到配对成功广播后禁用 Launcher 入口并关闭。
 */
public class HeadActivity extends Activity {
    private TextView tvCode;
    private TextView tvInfo;
    private TextView tvStatus;

    private final Handler handler = new Handler();
    private boolean pairedHandled = false;

    private final BroadcastReceiver pairReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            onPaired();
        }
    };

    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            refreshInfo();
            handler.postDelayed(this, 2000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (Prefs.isPaired(this)) {
            // 后续启动不再显示界面
            disableLauncher();
            SyncService.start(this);
            GuardService.start(this);
            finish();
            return;
        }

        setContentView(R.layout.activity_head);
        tvCode = (TextView) findViewById(R.id.tv_code);
        tvInfo = (TextView) findViewById(R.id.tv_info);
        tvStatus = (TextView) findViewById(R.id.tv_status);

        tvCode.setText(prettyCode(Prefs.pairCode(this)));
        registerReceiver(pairReceiver, new IntentFilter(SyncService.ACTION_PAIRED));

        SyncService.start(this);
        refreshInfo();
        handler.postDelayed(refresher, 2000L);
    }

    private String prettyCode(String c) {
        return c != null && c.length() == 6 ? c.substring(0, 3) + "  " + c.substring(3) : String.valueOf(c);
    }

    private void refreshInfo() {
        StringBuilder sb = new StringBuilder();
        sb.append("设备 ID：").append(Prefs.unitId(this)).append('\n');
        String ip = NetUtils.localIp(this);
        sb.append("车机 IP：").append(ip.length() > 0 ? ip : "未连接 Wi-Fi").append("    端口：").append(Protocol.PORT).append('\n');
        sb.append("后台服务：").append(SyncService.RUNNING ? "运行中" : "启动中…");
        tvInfo.setText(sb.toString());
        if (!pairedHandled) {
            tvStatus.setText(SyncService.RUNNING ? "正在局域网内等待手机端连接…" : "正在启动同步服务…");
        }
    }

    private void onPaired() {
        if (pairedHandled) return;
        pairedHandled = true;
        handler.removeCallbacks(refresher);
        tvStatus.setText("配对成功！界面即将关闭，车辆数据将在后台持续发送。");
        Toast.makeText(this, "配对成功", Toast.LENGTH_SHORT).show();

        // 配对后禁用 Launcher 入口: 桌面不再出现该应用, 也不再显示界面
        disableLauncher();
        // 再确认一次后台服务与守护进程处于启动状态, 避免界面关闭瞬间掉线
        SyncService.start(this);
        GuardService.start(this);

        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                finish();
            }
        }, 1800L);
    }

    /** 禁用 Launcher 入口(幂等, 失败忽略)。 */
    private void disableLauncher() {
        try {
            getPackageManager().setComponentEnabledSetting(
                    new ComponentName(this, HeadActivity.class),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 按返回键不销毁界面, 只退到后台:
     * 保留一个 cached Activity 提高进程优先级, 服务与看门狗继续工作, 不会因退出而断流。
     */
    @Override
    public void onBackPressed() {
        moveTaskToBack(true);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        try {
            unregisterReceiver(pairReceiver);
        } catch (Throwable ignored) {
        }
        // 无论界面以何种方式结束, 都保证后台服务与守护进程继续运行
        SyncService.start(getApplicationContext());
        GuardService.start(getApplicationContext());
        super.onDestroy();
    }
}
