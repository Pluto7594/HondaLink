package com.workbuddy.hondalink.phone;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 手机端配对页:
 *  - 绑定 UDP 47811, 每 1.5s 向广播地址(及手动填写的 IP)发送 "HHLINK1:DISC";
 *  - 车机端回 offer 后列出设备(名称 / 设备 ID / IP);
 *  - 选择设备 + 输入车机屏幕上的 6 位配对码 -> 发 pair 请求, 收到 paired ok 后保存令牌,
 *    启动 LinkService 并进入 MainActivity。
 */
public class PairActivity extends Activity {
    private static final String TAG = "HHLinkPhone";

    private static class Offer {
        String id;
        String name;
        String ip;
        boolean paired;
    }

    private final LinkedHashMap<String, Offer> offers = new LinkedHashMap<String, Offer>();
    private final List<Offer> shown = new ArrayList<Offer>();
    private ArrayAdapter<String> adapter;

    private EditText etCode;
    private EditText etIp;
    private Button btnPair;
    private TextView tvStatus;
    private TextView tvLocal;

    private volatile boolean scanning = false;
    private volatile boolean pairing = false;
    private volatile String selectedId = null;
    private volatile String manualIp = "";
    private volatile JSONObject pairReply = null;
    private volatile long pairReplyAt = 0L;

    private DatagramSocket sock;
    private Thread rxThread;
    private Thread txThread;
    private WifiManager.MulticastLock mcast;

    private final Handler ui = new Handler();
    private final SecureRandom rnd = new SecureRandom();

    private final Runnable refreshList = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || pairing) return;
            shown.clear();
            List<String> lines = new ArrayList<String>();
            synchronized (offers) {
                for (Offer o : offers.values()) {
                    shown.add(o);
                    lines.add(o.name + "  ·  " + o.id + (o.paired ? "  （已配对过）" : "") + "\n" + o.ip + "  ·  点击选择");
                }
            }
            adapter.clear();
            adapter.addAll(lines);
            adapter.notifyDataSetChanged();
            if (pairing) return;
            if (shown.isEmpty()) {
                tvStatus.setText("正在搜索局域网内的车机…\n请确认车机端已启动，并与手机连接同一个 Wi-Fi。");
            } else if (selectedId == null) {
                tvStatus.setText("发现 " + shown.size() + " 台车机，请点击列表选择一台。");
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_pair);

        tvStatus = (TextView) findViewById(R.id.tv_pair_status);
        tvLocal = (TextView) findViewById(R.id.tv_local_ip);
        etCode = (EditText) findViewById(R.id.et_code);
        etIp = (EditText) findViewById(R.id.et_ip);
        btnPair = (Button) findViewById(R.id.btn_pair);
        ListView lv = (ListView) findViewById(R.id.lv_units);

        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, new ArrayList<String>());
        lv.setAdapter(adapter);
        lv.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < 0 || position >= shown.size()) return;
                Offer o = shown.get(position);
                selectedId = o.id;
                etIp.setText(o.ip);
                tvStatus.setText("已选择车机：" + o.name + "（" + o.ip + "）\n请输入车机屏幕上的 6 位配对码，然后点击“配对连接”。");
            }
        });

        etIp.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                manualIp = s == null ? "" : s.toString().trim();
            }
        });

        btnPair.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startPair();
            }
        });

        String localIp = NetUtils.localIp(this);
        tvLocal.setText("本机 IP：" + (localIp.length() > 0 ? localIp : "未连接 Wi-Fi")
                + "  ·  手机 ID：" + Store.phoneId(this)
                + "\n服务端口 UDP " + Protocol.PORT + "（手机与车机需在同一局域网）");

        startScan();
    }

    // ------------------------------------------------------------------ 发现

    private void startScan() {
        try {
            sock = new DatagramSocket(null);
            sock.setReuseAddress(true);
            sock.bind(new InetSocketAddress(Protocol.PORT));
            sock.setBroadcast(true);
            sock.setSoTimeout(300);
        } catch (Throwable t) {
            tvStatus.setText("UDP 端口 " + Protocol.PORT + " 绑定失败：" + t);
            return;
        }
        scanning = true;
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                mcast = wm.createMulticastLock("HHLink:pair");
                mcast.setReferenceCounted(false);
                mcast.acquire();
            }
        } catch (Throwable ignored) {
        }
        rxThread = new Thread(new Runnable() {
            @Override
            public void run() {
                rxLoop();
            }
        }, "hhl-pair-rx");
        txThread = new Thread(new Runnable() {
            @Override
            public void run() {
                txLoop();
            }
        }, "hhl-pair-tx");
        rxThread.start();
        txThread.start();
    }

    private void rxLoop() {
        byte[] buf = new byte[4096];
        while (scanning) {
            DatagramSocket s = sock;
            if (s == null) break;
            try {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                s.receive(pkt);
                String msg = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), "UTF-8").trim();
                if (!msg.startsWith("{")) continue;
                JSONObject j = new JSONObject(msg);
                String t = j.optString("t");
                if (Protocol.T_OFFER.equals(t)) {
                    Offer o = new Offer();
                    o.id = j.optString("id");
                    o.name = j.optString("name", "车机");
                    o.ip = pkt.getAddress().getHostAddress();
                    o.paired = j.optBoolean("paired", false);
                    if (o.id.length() == 0) continue;
                    boolean changed;
                    synchronized (offers) {
                        Offer old = offers.get(o.id);
                        changed = old == null || !old.ip.equals(o.ip) || old.paired != o.paired || !old.name.equals(o.name);
                        offers.put(o.id, o);
                    }
                    if (changed) ui.post(refreshList);
                } else if (Protocol.T_PAIRED.equals(t)) {
                    pairReply = j;
                    pairReplyAt = SystemClock.elapsedRealtime();
                }
            } catch (SocketTimeoutException te) {
                // 继续
            } catch (Throwable t) {
                if (scanning) Log.w(TAG, "scan rx: " + t);
            }
        }
    }

    private void txLoop() {
        while (scanning) {
            try {
                byte[] b = Protocol.DISC.getBytes("UTF-8");
                List<String> addrs = NetUtils.broadcastAddresses(PairActivity.this);
                for (int i = 0; i < addrs.size(); i++) sendTo(addrs.get(i), b);
                String m = manualIp;
                if (m.length() > 0) sendTo(m, b);
                Thread.sleep(1500L);
            } catch (InterruptedException ie) {
                break;
            } catch (Throwable t) {
                // 继续
            }
        }
    }

    private void sendTo(String ip, byte[] data) {
        DatagramSocket s = sock;
        if (s == null || s.isClosed() || ip == null || ip.length() == 0) return;
        try {
            DatagramPacket p = new DatagramPacket(data, data.length, InetAddress.getByName(ip), Protocol.PORT);
            s.send(p);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 配对

    private void startPair() {
        if (pairing) return;
        final String code = etCode.getText().toString().trim();
        if (!code.matches("\\d{4,8}")) {
            Toast.makeText(this, "请输入车机屏幕上的 6 位配对码", Toast.LENGTH_SHORT).show();
            etCode.requestFocus();
            return;
        }
        Offer chosen = null;
        synchronized (offers) {
            if (selectedId != null) chosen = offers.get(selectedId);
        }
        String ip = chosen != null ? chosen.ip : etIp.getText().toString().trim();
        if (ip == null || ip.length() == 0) {
            Toast.makeText(this, "请先点击列表选择车机；若列表为空，可手动填写车机 IP（见车机屏幕）", Toast.LENGTH_LONG).show();
            return;
        }
        if (!isValidIpv4(ip)) {
            Toast.makeText(this, "车机 IP 格式不正确：" + ip, Toast.LENGTH_SHORT).show();
            return;
        }
        final String targetIp = ip;
        final String hid = chosen != null ? chosen.id : "";
        final String hname = chosen != null ? chosen.name : "";
        pairing = true;
        btnPair.setEnabled(false);
        tvStatus.setText("正在与 " + targetIp + " 配对…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                doPair(targetIp, hid, hname, code);
            }
        }, "hhl-pair").start();
    }

    private void doPair(String ip, String hid, String hname, String code) {
        try {
            final String token = randomHex(16);
            for (int attempt = 0; attempt < 4; attempt++) {
                pairReply = null;
                JSONObject j = new JSONObject();
                j.put("t", Protocol.T_PAIR)
                        .put("code", code)
                        .put("tk", token)
                        .put("id", Store.phoneId(this))
                        .put("name", Build.MODEL);
                sendTo(ip, j.toString().getBytes("UTF-8"));
                long deadline = SystemClock.elapsedRealtime() + 1200L;
                while (SystemClock.elapsedRealtime() < deadline) {
                    JSONObject r = pairReply;
                    if (r != null && SystemClock.elapsedRealtime() - pairReplyAt < 3000L) {
                        if (r.optBoolean("ok", false)) {
                            final String headId = r.optString("id", hid);
                            final String headName = r.optString("name", hname);
                            Store.savePair(this, token, headId, headName, ip);
                            ui.post(new Runnable() {
                                @Override
                                public void run() {
                                    onPairSuccess(headId, headName, ip);
                                }
                            });
                            return;
                        }
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                onPairFail("配对码错误，请核对车机屏幕上的配对码。");
                            }
                        });
                        return;
                    }
                    Thread.sleep(40L);
                }
            }
            ui.post(new Runnable() {
                @Override
                public void run() {
                    onPairFail("车机没有响应。请确认手机与车机在同一 Wi-Fi、车机端服务正在运行，或检查是否开启了 AP 隔离。");
                }
            });
        } catch (Throwable t) {
            final String err = t.toString();
            ui.post(new Runnable() {
                @Override
                public void run() {
                    onPairFail("配对失败：" + err);
                }
            });
        }
    }

    private void onPairSuccess(String headId, String headName, String ip) {
        pairing = false;
        scanning = false;
        closeSocket();
        LinkState.reset();
        Toast.makeText(this, "配对成功，开始接收车机数据", Toast.LENGTH_SHORT).show();
        LinkService.start(this);
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }

    private void onPairFail(String msg) {
        pairing = false;
        btnPair.setEnabled(true);
        tvStatus.setText(msg);
    }

    private void closeSocket() {
        try {
            if (sock != null) sock.close();
        } catch (Throwable ignored) {
        }
        sock = null;
    }

    private String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        rnd.nextBytes(b);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (int i = 0; i < b.length; i++) sb.append(String.format("%02x", b[i] & 0xff));
        return sb.toString();
    }

    private static boolean isValidIpv4(String ip) {
        String[] parts = ip.split("\\.");
        if (parts.length != 4) return false;
        for (int i = 0; i < 4; i++) {
            try {
                int v = Integer.parseInt(parts[i]);
                if (v < 0 || v > 255) return false;
            } catch (Throwable t) {
                return false;
            }
        }
        return true;
    }

    @Override
    protected void onDestroy() {
        scanning = false;
        try {
            if (mcast != null && mcast.isHeld()) mcast.release();
        } catch (Throwable ignored) {
        }
        mcast = null;
        closeSocket();
        if (rxThread != null) rxThread.interrupt();
        if (txThread != null) txThread.interrupt();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
