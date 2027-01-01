package com.workbuddy.hondalink.head;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.List;

/**
 * 车机端常驻服务:
 *  - 前台服务 + PARTIAL_WAKE_LOCK + WifiLock + AlarmManager 看门狗 + START_STICKY, 保证后台常驻;
 *  - UDP 47811 监听手机端的发现/配对/hello 报文;
 *  - 1Hz 采集车辆数据(shared_files 文件 + Mitsubishi AIDL + GPS), 打包 JSON 单播给已配对手机;
 *  - 未配对时每 2s 广播 offer; 已配对时每 5 个周期额外广播一次数据包(手机 IP 变化时兜底)。
 */
public class SyncService extends Service {
    private static final String TAG = "HHLinkHead";

    /** 配对成功(或手机 IP 更新)时发给界面的本地广播。 */
    public static final String ACTION_PAIRED = "com.workbuddy.hondalink.head.PAIRED";

    private static final int NOTIF_ID = 1;
    private static final String CHANNEL_ID = "hhl_sync";
    /** 看门狗周期: 车机端被退后台/划掉/杀进程后 5s 内自动拉回服务。 */
    private static final long WATCHDOG_MS = 5000L;
    private static final int WD_REPEAT_REQ = 0;
    private static final int WD_NOW_REQ = 1;

    /** 进程内服务存活标志, 供看门狗 / 界面查询。 */
    public static volatile boolean RUNNING = false;

    private volatile boolean running = false;
    private DatagramSocket serverSock;
    private final Object sendLock = new Object();
    private DatagramSocket sendSock;
    private Thread serverThread;
    private Thread loopThread;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private WifiManager.MulticastLock multicastLock;

    private SharedFilesReader files;
    private AidlVehicleClient aidl;
    private GpsWatcher gps;
    private final VehicleState state = new VehicleState();
    private long seq = 0;
    private volatile boolean aidlConnected = false;

    /** 启动服务(API 26+ 通过反射调用 startForegroundService, 避免 API 17 校验高版本方法)。 */
    public static void start(Context c) {
        Intent i = new Intent(c, SyncService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    Context.class.getMethod("startForegroundService", Intent.class).invoke(c, i);
                    return;
                } catch (Throwable ignored) {
                    // 回退到 startService
                }
            }
            c.startService(i);
        } catch (Throwable t) {
            Log.w(TAG, "start service failed: " + t);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        RUNNING = true;
        Prefs.ensure(this);

        NotifyHelper.ensureChannel(this);
        startForeground(NOTIF_ID, buildNotification());

        acquireLocks();
        scheduleWatchdog();

        files = new SharedFilesReader();

        gps = new GpsWatcher(this);
        gps.start();

        aidl = new AidlVehicleClient(this, new AidlVehicleClient.Callback() {
            @Override
            public void onVoltage(int hundredths) {
                if (hundredths > 0 && hundredths < 3000) state.voltage100 = Integer.valueOf(hundredths);
            }

            @Override
            public void onGear(int gear) {
                state.gear = Integer.valueOf(gear);
            }

            @Override
            public void onConnection(boolean connected, String detail) {
                aidlConnected = connected;
                Log.i(TAG, "AIDL " + detail);
            }
        });
        aidl.start();

        serverThread = new Thread(new Runnable() {
            @Override
            public void run() {
                serverLoop();
            }
        }, "hhl-udp");
        loopThread = new Thread(new Runnable() {
            @Override
            public void run() {
                collectLoop();
            }
        }, "hhl-tick");
        serverThread.start();
        loopThread.start();

        // 独立进程守护: 主进程被杀后立即拉起服务
        GuardService.start(this);

        Log.i(TAG, "service started, paired=" + Prefs.isPaired(this) + " id=" + Prefs.unitId(this));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 幂等: 可能是看门狗/守护进程/界面重复拉起, 确保锁与线程都在
        acquireLocksIfNeeded();
        ensureThreads();
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // 用户从最近任务划掉/退出车机端: 立即重新拉起服务并加一次近程看门狗
        Log.w(TAG, "task removed, restarting service");
        SyncService.start(getApplicationContext());
        scheduleImmediateWatchdog();
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        running = false;
        RUNNING = false;
        if (aidl != null) {
            try { aidl.stop(); } catch (Throwable ignored) {}
        }
        if (gps != null) {
            try { gps.stop(); } catch (Throwable ignored) {}
        }
        closeQuietly(serverSock);
        synchronized (sendLock) {
            closeQuietly(sendSock);
            sendSock = null;
        }
        if (serverThread != null) {
            serverThread.interrupt();
            try { serverThread.join(500L); } catch (Throwable ignored) {}
        }
        if (loopThread != null) {
            loopThread.interrupt();
            try { loopThread.join(500L); } catch (Throwable ignored) {}
        }
        releaseLocks();
        try { stopForeground(true); } catch (Throwable ignored) {}
        super.onDestroy();
    }

    // ------------------------------------------------------------------ 常驻保障

    private void acquireLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HHLink:sync");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire();
            }
        } catch (Throwable t) {
            Log.w(TAG, "wakelock: " + t);
        }
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) {
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "HHLink:wifi");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
                multicastLock = wm.createMulticastLock("HHLink:mcast");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Throwable t) {
            Log.w(TAG, "wifilock: " + t);
        }
    }

    /** 部分 ROM/网络切换后会回收唤醒锁与 WifiLock, 每秒巡检重新持有。 */
    private void acquireLocksIfNeeded() {
        try {
            if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire();
        } catch (Throwable ignored) {}
        try {
            if (wifiLock != null && !wifiLock.isHeld()) wifiLock.acquire();
        } catch (Throwable ignored) {}
        try {
            if (multicastLock != null && !multicastLock.isHeld()) multicastLock.acquire();
        } catch (Throwable ignored) {}
    }

    /** 确保 UDP 接收线程与采集线程存活(被异常终止时自动重建)。 */
    private void ensureThreads() {
        boolean restartServer = (serverThread == null || !serverThread.isAlive());
        boolean restartLoop = (loopThread == null || !loopThread.isAlive());
        if (restartServer) {
            serverThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    serverLoop();
                }
            }, "hhl-udp");
            serverThread.start();
        }
        if (restartLoop) {
            loopThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    collectLoop();
                }
            }, "hhl-tick");
            loopThread.start();
        }
    }

    private void releaseLocks() {
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Throwable ignored) {}
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Throwable ignored) {}
        try { if (multicastLock != null && multicastLock.isHeld()) multicastLock.release(); } catch (Throwable ignored) {}
        wakeLock = null;
        wifiLock = null;
        multicastLock = null;
    }

    private void scheduleWatchdog() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(this, WatchdogReceiver.class);
            i.setAction(WatchdogReceiver.ACTION_TICK);
            PendingIntent pi = PendingIntent.getBroadcast(this, WD_REPEAT_REQ, i, PendingIntent.FLAG_UPDATE_CURRENT);
            am.setRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + WATCHDOG_MS, WATCHDOG_MS, pi);
        } catch (Throwable t) {
            Log.w(TAG, "watchdog: " + t);
        }
    }

    /** 一次性近程闹钟(独立 requestCode, 不覆盖上面的循环闹钟): 0.8s 后触发看门狗。 */
    private void scheduleImmediateWatchdog() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(this, WatchdogReceiver.class);
            i.setAction(WatchdogReceiver.ACTION_TICK);
            PendingIntent pi = PendingIntent.getBroadcast(this, WD_NOW_REQ, i, PendingIntent.FLAG_UPDATE_CURRENT);
            am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 800L, pi);
        } catch (Throwable t) {
            Log.w(TAG, "immediate watchdog: " + t);
        }
    }

    // ------------------------------------------------------------------ 通知

    private Notification buildNotification() {
        boolean paired = Prefs.isPaired(this);
        String text;
        if (paired) {
            String ip = Prefs.phoneIp(this);
            text = "已配对 · 手机 " + (ip.length() > 0 ? ip : "等待连接") + " · AIDL " + (aidlConnected ? "已连接" : "不可用");
        } else {
            text = "等待手机配对 · 配对码 " + Prefs.pairCode(this);
        }
        PendingIntent ci = null;
        if (!paired) {
            try {
                Intent i = new Intent(this, HeadActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ci = PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_UPDATE_CURRENT);
            } catch (Throwable ignored) {}
        }
        return NotifyHelper.build(this, "HondaLink 车机端", text, ci);
    }

    private void refreshNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------------ UDP 服务端

    private void serverLoop() {
        byte[] buf = new byte[2048];
        while (running) {
            try {
                if (serverSock == null || serverSock.isClosed()) {
                    DatagramSocket s = new DatagramSocket(null);
                    s.setReuseAddress(true);
                    s.bind(new InetSocketAddress(Protocol.PORT));
                    s.setSoTimeout(500);
                    serverSock = s;
                    Log.i(TAG, "UDP listening on " + Protocol.PORT);
                }
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                serverSock.receive(pkt);
                String msg = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), "UTF-8").trim();
                handlePacket(msg, pkt.getAddress().getHostAddress());
            } catch (SocketTimeoutException te) {
                // 周期性醒来检查 running
            } catch (Throwable t) {
                if (!running) break;
                // 端口被占/网络切换导致 socket 失效: 关闭后 0.8s 重建, 不退出循环
                Log.w(TAG, "udp loop: " + t);
                closeQuietly(serverSock);
                serverSock = null;
                try {
                    Thread.sleep(800L);
                } catch (InterruptedException ie) {
                    break;
                }
            }
        }
    }

    private synchronized void handlePacket(String msg, String src) {
        try {
            if (Protocol.DISC.equals(msg)) {
                sendOffer(src);
                return;
            }
            if (!msg.startsWith("{")) return;
            JSONObject j = new JSONObject(msg);
            String t = j.optString("t");

            if (Protocol.T_PAIR.equals(t)) {
                String code = j.optString("code");
                String tk = j.optString("tk");
                String name = j.optString("name", "");
                boolean ok = code.equals(Prefs.pairCode(this)) && tk.length() >= 16;
                JSONObject r = new JSONObject();
                r.put("t", Protocol.T_PAIRED);
                if (ok) {
                    Prefs.savePair(this, tk, src, name);
                    r.put("ok", true).put("id", Prefs.unitId(this)).put("name", Build.MODEL);
                    sendTo(src, r.toString().getBytes("UTF-8"));
                    sendBroadcast(new Intent(ACTION_PAIRED).setPackage(getPackageName()));
                    refreshNotification();
                    Log.i(TAG, "paired with " + src + " (" + name + ")");
                } else {
                    r.put("ok", false).put("why", "code");
                    sendTo(src, r.toString().getBytes("UTF-8"));
                    Log.w(TAG, "pair rejected from " + src);
                }
            } else if (Protocol.T_HELLO.equals(t)) {
                String tk = j.optString("tk");
                if (Prefs.isPaired(this) && tk.equals(Prefs.token(this))) {
                    String oldIp = Prefs.phoneIp(this);
                    Prefs.savePhoneIp(this, src);
                    if (!src.equals(oldIp)) refreshNotification();
                    JSONObject r = new JSONObject();
                    r.put("t", Protocol.T_HERE).put("id", Prefs.unitId(this)).put("name", Build.MODEL);
                    sendTo(src, r.toString().getBytes("UTF-8"));
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "handlePacket: " + t);
        }
    }

    private void sendOffer(String dst) {
        try {
            JSONObject o = new JSONObject();
            o.put("t", Protocol.T_OFFER)
                    .put("v", 1)
                    .put("id", Prefs.unitId(this))
                    .put("name", Build.MODEL)
                    .put("paired", Prefs.isPaired(this))
                    .put("port", Protocol.PORT);
            sendTo(dst, o.toString().getBytes("UTF-8"));
        } catch (Throwable ignored) {}
    }

    private void broadcastOffer() {
        try {
            JSONObject o = new JSONObject();
            o.put("t", Protocol.T_OFFER)
                    .put("v", 1)
                    .put("id", Prefs.unitId(this))
                    .put("name", Build.MODEL)
                    .put("paired", Prefs.isPaired(this))
                    .put("port", Protocol.PORT);
            broadcastRaw(o.toString().getBytes("UTF-8"));
        } catch (Throwable ignored) {}
    }

    private void broadcastRaw(byte[] data) {
        List<String> addrs = NetUtils.broadcastAddresses(this);
        for (int i = 0; i < addrs.size(); i++) {
            sendTo(addrs.get(i), data);
        }
    }

    private void sendTo(String ip, byte[] data) {
        if (ip == null || ip.length() == 0) return;
        synchronized (sendLock) {
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    if (sendSock == null || sendSock.isClosed()) {
                        sendSock = new DatagramSocket();
                        sendSock.setBroadcast(true);
                    }
                    DatagramPacket p = new DatagramPacket(data, data.length, InetAddress.getByName(ip), Protocol.PORT);
                    sendSock.send(p);
                    return;
                } catch (Throwable t) {
                    // 网络切换后旧 socket 可能失效: 丢弃重建重试一次
                    Log.w(TAG, "sendTo " + ip + " (try " + attempt + "): " + t);
                    closeQuietly(sendSock);
                    sendSock = null;
                }
            }
        }
    }

    // ------------------------------------------------------------------ 1Hz 采集 + 发送

    private void collectLoop() {
        long next = SystemClock.elapsedRealtime();
        while (running) {
            try {
                acquireLocksIfNeeded();
                collectOnce();
                tick();
            } catch (Throwable t) {
                Log.w(TAG, "tick error: " + t);
            }
            next += Protocol.TICK_MS;
            long sleep = next - SystemClock.elapsedRealtime();
            if (sleep > 0) {
                try {
                    Thread.sleep(sleep);
                } catch (InterruptedException ie) {
                    break;
                }
            } else {
                next = SystemClock.elapsedRealtime();
            }
        }
    }

    private void collectOnce() {
        int[] v = files.readAll();
        if (v[0] >= 0 && v[0] < 1000) state.speedKmh = Integer.valueOf(v[0]);
        // 冷却液原始值带 +40 偏移(OBD 口径): 实际 ℃ = 原始值 - 40; 原始值 0 视为无效
        if (v[1] > 0 && v[1] <= 250) state.coolantC = Integer.valueOf(v[1] - 40);
        if (v[2] >= 0) state.tripA = Integer.valueOf(v[2]);
        if (v[3] >= 0) state.tripUnit = Integer.valueOf(v[3]);
        if (v[4] >= 0) state.dteKm = Integer.valueOf(v[4]);
        if (v[5] >= 0) state.avgFuel = Integer.valueOf(v[5]);
        if (v[6] >= 0) state.avgFuelUnit = Integer.valueOf(v[6]);
        if (v[7] >= 0) state.avgFuelA = Integer.valueOf(v[7]);
        if (v[8] >= 0) state.avgFuelAUnit = Integer.valueOf(v[8]);

        Boolean g = gps.available;
        if (g != null) state.gpsOk = g;
        Integer br = gps.bearing;
        if (br != null) state.bearing = br;
    }

    private void tick() {
        seq++;
        if (!Prefs.isPaired(this)) {
            if (seq % 2 == 0) broadcastOffer();
            return;
        }
        try {
            JSONObject p = new JSONObject();
            p.put("t", Protocol.T_DATA)
                    .put("v", 1)
                    .put("id", Prefs.unitId(this))
                    .put("tk", Prefs.token(this))
                    .put("seq", seq)
                    .put("ts", System.currentTimeMillis())
                    .put("d", state.toJson());
            byte[] b = p.toString().getBytes("UTF-8");
            String ip = Prefs.phoneIp(this);
            if (ip.length() > 0) sendTo(ip, b);
            if (seq % 5 == 0) broadcastRaw(b);
        } catch (Throwable t) {
            Log.w(TAG, "build packet: " + t);
        }
        if (seq % 10 == 0) refreshNotification();
        // 守护进程若被系统连同清理掉, 由主服务每 30s 重新拉起(幂等)
        if (seq % 30 == 0) GuardService.start(this);
    }

    private static void closeQuietly(DatagramSocket s) {
        if (s != null) {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }
}
