package com.workbuddy.hondalink.phone;

import android.app.Notification;
import android.app.NotificationChannel;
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
 * 手机端前台接收服务:
 *  - 绑定 UDP 47811 接收车机数据包(校验 headId + 配对令牌);
 *  - 每 5s 发送 hello 刷新车机端记录的本机 IP; 超过 4s 没数据时每 2s 广播 DISC 探测车机;
 *  - 数据实时写入 {@link LinkState} 并约每 5s 持久化到 Store(最后一份快照)。
 */
public class LinkService extends Service {
    private static final String TAG = "HHLinkPhone";
    private static final int NOTIF_ID = 2;
    private static final String CHANNEL_ID = "hhl_link";

    private volatile boolean running = false;
    private DatagramSocket sock;
    private Thread rxThread;
    private Thread txThread;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private WifiManager.MulticastLock multicastLock;

    private long lastPersistElapsed = 0L;
    private long lastNotifyElapsed = 0L;

    /** 本次行驶距离累计状态(km): 车速 1Hz 积分, 按 seq 去重避免广播+单播重复计数。 */
    private long odoSeq = Long.MIN_VALUE;
    private long odoPrevEl = 0L;
    private boolean tripDirty = false;

    public static void start(Context c) {
        Intent i = new Intent(c, LinkService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable t) {
            Log.w(TAG, "start failed: " + t);
        }
    }

    public static void stop(Context c) {
        try {
            KeepAlive.cancel(c);
        } catch (Throwable ignored) {}
        try {
            c.stopService(new Intent(c, LinkService.class));
        } catch (Throwable ignored) {}
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        LinkState.serviceRunning = true;
        // 恢复已累计的本次行驶距离
        if (LinkState.tripKm == 0d) LinkState.tripKm = Store.tripKm(this);

        createChannel();
        startForeground(NOTIF_ID, buildNotification());

        acquireLocks();
        // 看门狗: 60s 后由 KeepAliveReceiver 检查并拉回被系统杀掉的接收服务
        KeepAlive.schedule(this, KeepAlive.PERIOD_MS);

        try {
            sock = new DatagramSocket(null);
            sock.setReuseAddress(true);
            sock.bind(new InetSocketAddress(Protocol.PORT));
            sock.setBroadcast(true);
            sock.setSoTimeout(500);
        } catch (Throwable t) {
            Log.e(TAG, "UDP bind " + Protocol.PORT + " failed", t);
        }

        rxThread = new Thread(new Runnable() {
            @Override
            public void run() {
                rxLoop();
            }
        }, "hhl-rx");
        txThread = new Thread(new Runnable() {
            @Override
            public void run() {
                txLoop();
            }
        }, "hhl-tx");
        rxThread.start();
        txThread.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 每次被拉起都续排看门狗, START_STICKY 被杀后由系统重建
        KeepAlive.schedule(this, KeepAlive.PERIOD_MS);
        return START_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // 用户从最近任务划掉 App: 服务应继续, 若被一并杀掉则由 1.5s 后的看门狗拉回
        if (Store.isPaired(this)) KeepAlive.schedule(this, 1500L);
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onDestroy() {
        running = false;
        LinkState.serviceRunning = false;
        try { Store.saveTripKm(this, LinkState.tripKm); } catch (Throwable ignored) {}
        if (sock != null) {
            try { sock.close(); } catch (Throwable ignored) {}
            sock = null;
        }
        if (rxThread != null) rxThread.interrupt();
        if (txThread != null) txThread.interrupt();
        releaseLocks();
        try { stopForeground(true); } catch (Throwable ignored) {}
        super.onDestroy();
    }

    // ------------------------------------------------------------------ 锁 / 通知

    private void acquireLocks() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HHLink:phone");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire();
            }
        } catch (Throwable ignored) {}
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wm != null) {
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "HHLink:pwifi");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
                multicastLock = wm.createMulticastLock("HHLink:pmcast");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Throwable ignored) {}
    }

    /** 部分 ROM 会在后台回收唤醒锁, 每秒巡检一次并重新持有。 */
    private void ensureLocks() {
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

    private void releaseLocks() {
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Throwable ignored) {}
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Throwable ignored) {}
        try { if (multicastLock != null && multicastLock.isHeld()) multicastLock.release(); } catch (Throwable ignored) {}
        wakeLock = null;
        wifiLock = null;
        multicastLock = null;
    }

    @SuppressWarnings("deprecation")
    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) {
                    NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "HondaLink 数据接收",
                            NotificationManager.IMPORTANCE_LOW);
                    ch.setShowBadge(false);
                    nm.createNotificationChannel(ch);
                }
            } catch (Throwable ignored) {}
        }
    }

    private boolean isOnline() {
        return LinkState.lastPacketElapsed > 0L
                && (SystemClock.elapsedRealtime() - LinkState.lastPacketElapsed) < Protocol.STALE_MS;
    }

    private Notification buildNotification() {
        String name = Store.headName(this);
        if (name == null || name.length() == 0) name = "车机";
        String text = isOnline() ? ("已连接 · " + name + " · 数据实时更新中") : "等待车机数据（保留最后接收到的信息）";
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(this, CHANNEL_ID);
        else b = new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("HondaLink")
                .setContentText(text)
                .setOngoing(true)
                .setShowWhen(false);
        try {
            Intent ci = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            b.setContentIntent(PendingIntent.getActivity(this, 0, ci, flags));
        } catch (Throwable ignored) {}
        return b.build();
    }

    private void updateNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------------ 接收

    private void rxLoop() {
        if (sock == null) return;
        byte[] buf = new byte[4096];
        while (running) {
            try {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                sock.receive(pkt);
                String msg = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), "UTF-8").trim();
                if (msg.startsWith("{")) {
                    handle(msg, pkt.getAddress().getHostAddress());
                }
            } catch (SocketTimeoutException te) {
                // 周期性醒来检查 running
            } catch (Throwable t) {
                if (running) Log.w(TAG, "rx: " + t);
            }
        }
    }

    private void handle(String msg, String srcIp) {
        try {
            JSONObject j = new JSONObject(msg);
            String t = j.optString("t");
            if (!Protocol.T_DATA.equals(t)) return;
            if (!Store.isPaired(this)) return;
            if (!Store.headId(this).equals(j.optString("id"))) return;
            if (!Store.token(this).equals(j.optString("tk"))) return;
            JSONObject d = j.optJSONObject("d");
            if (d == null) return;

            long nowEl = SystemClock.elapsedRealtime();
            long nowWall = System.currentTimeMillis();
            long pktSeq = j.optLong("seq", -1L);

            // 本次行驶距离累计: 同一 seq 只计一次(单播+广播会收到重复包)
            long seqKey = pktSeq >= 0L ? pktSeq : nowEl;
            if (seqKey != odoSeq) {
                int spd = (d.has("spd") && !d.isNull("spd")) ? d.optInt("spd", -1) : -1;
                if (odoPrevEl > 0L && spd > 0) {
                    double dt = (nowEl - odoPrevEl) / 1000.0;
                    if (dt > 0.05 && dt <= 6.0) {
                        LinkState.tripKm += spd * dt / 3600.0;
                        tripDirty = true;
                    }
                }
                odoSeq = seqKey;
                odoPrevEl = nowEl;
            }

            LinkState.lastPacketElapsed = nowEl;
            LinkState.lastPacketWall = nowWall;
            LinkState.lastSeq = pktSeq;
            LinkState.snapshot = d.toString();

            // 车机实际来源 IP 若有变化(手机/车机 DHCP 换址)则更新
            if (srcIp != null && srcIp.length() > 0) Store.saveHeadIp(this, srcIp);

            if (lastPersistElapsed == 0L || nowEl - lastPersistElapsed > 5000L) {
                lastPersistElapsed = nowEl;
                Store.saveLast(this, LinkState.snapshot, nowWall);
                if (tripDirty) {
                    tripDirty = false;
                    Store.saveTripKm(this, LinkState.tripKm);
                }
            }
            if (lastNotifyElapsed == 0L || nowEl - lastNotifyElapsed > 10000L) {
                lastNotifyElapsed = nowEl;
                updateNotification();
            }
        } catch (Throwable t) {
            Log.w(TAG, "handle: " + t);
        }
    }

    // ------------------------------------------------------------------ 发送(hello / 探测)

    private void txLoop() {
        int tick = 0;
        while (running) {
            try {
                tick++;
                ensureLocks();
                if (Store.isPaired(this)) {
                    if (tick % 5 == 1) sendHello();
                    boolean stale = (SystemClock.elapsedRealtime() - LinkState.lastPacketElapsed) > Protocol.STALE_MS;
                    if (stale && tick % 2 == 0) sendDiscover();
                }
                Thread.sleep(1000L);
            } catch (InterruptedException ie) {
                break;
            } catch (Throwable t) {
                if (running) Log.w(TAG, "tx: " + t);
            }
        }
    }

    private void sendHello() {
        try {
            String ip = Store.headIp(this);
            if (ip == null || ip.length() == 0) return;
            JSONObject j = new JSONObject();
            j.put("t", Protocol.T_HELLO).put("tk", Store.token(this));
            sendTo(ip, j.toString().getBytes("UTF-8"));
        } catch (Throwable ignored) {}
    }

    private void sendDiscover() {
        try {
            byte[] b = Protocol.DISC.getBytes("UTF-8");
            List<String> addrs = NetUtils.broadcastAddresses(this);
            for (int i = 0; i < addrs.size(); i++) {
                sendTo(addrs.get(i), b);
            }
        } catch (Throwable ignored) {}
    }

    private void sendTo(String ip, byte[] data) {
        DatagramSocket s = sock;
        if (s == null || s.isClosed()) return;
        try {
            DatagramPacket p = new DatagramPacket(data, data.length, InetAddress.getByName(ip), Protocol.PORT);
            s.send(p);
        } catch (Throwable ignored) {}
    }
}
