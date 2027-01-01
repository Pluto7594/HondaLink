package com.workbuddy.hondalink.head;

import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

/**
 * 独立进程(:guard)守护服务, 解决车机端退到后台/被划掉后数据断流:
 *  - 通过 bindService 绑定主进程的 SyncService, 绑定断开(主进程被杀或服务被销毁)时
 *    立即重新 startService, 并依赖系统 binder 自动重连;
 *  - 每 3s 心跳检查, 超过 8s 仍未绑定成功则强制重置并再次拉起 SyncService;
 *  - 自身 START_STICKY, 与主进程互不同生共死(独立进程, 独立 oom 优先级)。
 * 注意: 本进程内看不到主进程的 SyncService.RUNNING 静态值, 只用 binder 连接状态判断。
 */
public class GuardService extends Service {
    private static final String TAG = "HHLinkGuard";
    private static final long CHECK_MS = 3000L;
    private static final long REBIND_TIMEOUT_MS = 8000L;

    private boolean bound = false;
    private boolean binding = false;
    private long lastBoundEl = 0L;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            bound = true;
            binding = false;
            lastBoundEl = SystemClock.elapsedRealtime();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            // 主进程被杀/服务销毁: 立刻重新拉起(系统也会自动重连 binder)
            bound = false;
            Log.w(TAG, "sync service disconnected, restarting");
            SyncService.start(getApplicationContext());
        }
    };

    private final Runnable checker = new Runnable() {
        @Override
        public void run() {
            long now = SystemClock.elapsedRealtime();
            if (!bound) {
                if (binding && now - lastBoundEl > REBIND_TIMEOUT_MS) {
                    // 绑定超时: 强制解绑后重新绑定, 并再拉起一次主服务
                    binding = false;
                    try { unbindService(conn); } catch (Throwable ignored) {}
                    SyncService.start(getApplicationContext());
                }
                tryBind();
            }
            handler.postDelayed(this, CHECK_MS);
        }
    };

    public static void start(Context c) {
        try {
            c.startService(new Intent(c, GuardService.class));
        } catch (Throwable t) {
            Log.w(TAG, "start guard: " + t);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        lastBoundEl = SystemClock.elapsedRealtime();
        tryBind();
        handler.postDelayed(checker, CHECK_MS);
    }

    private void tryBind() {
        if (bound || binding) return;
        binding = true;
        try {
            boolean ok = bindService(new Intent(this, SyncService.class), conn, Context.BIND_AUTO_CREATE);
            if (!ok) binding = false;
        } catch (Throwable t) {
            binding = false;
            Log.w(TAG, "bind: " + t);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        try { if (binding || bound) unbindService(conn); } catch (Throwable ignored) {}
        bound = false;
        binding = false;
        super.onDestroy();
    }
}
