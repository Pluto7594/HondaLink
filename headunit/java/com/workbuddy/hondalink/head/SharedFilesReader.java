package com.workbuddy.hondalink.head;

import android.os.SystemClock;
import android.util.Log;

import java.io.RandomAccessFile;

/**
 * 读取 Honda Hack 7.4.7 Xposed 模块写出的车辆数据文件:
 *   /data/local/tmp/shared_files/<KEY>  (4 字节大端有符号 int, RandomAccessFile.writeInt)
 *
 * 读取策略:
 *  1) 直接只读打开;
 *  2) 失败时(其它 uid 写的文件可能是 0600) 用 su 一次性 chmod 目录 755 / 文件 644,
 *     15 秒内不重复尝试, 避免频繁拉起 su 进程。
 * 读取失败返回 Integer.MIN_VALUE (调用方保留旧值)。
 */
final class SharedFilesReader {
    private static final String TAG = "HHLinkHead";
    static final String DIR = "/data/local/tmp/shared_files/";

    /** 与 Honda Hack 7.4.7 中 9 个文件键一致。 */
    static final String[] KEYS = {
            "SET_SPEED",              // 0 车速 km/h
            "ENG_COOLANT_TEMP",       // 1 冷却液温度 (实际℃ = 原始值 - 40)
            "TRIP_A_DISTANCE",        // 2 小计里程 A
            "TRIP_A_UNIT",            // 3 距离单位原始码
            "DISTANCE_TO_EMPTY",      // 4 续航里程 (整数, 单位随 TRIP_A_UNIT)
            "AVG_FUEL_EFF",           // 5 平均油耗 (0.1 单位)
            "AVG_FUEL_EFF_UNIT",      // 6 油耗单位原始码
            "AVG_FUEL_EFF_A",         // 7 平均油耗 A (0.1 单位)
            "AVG_FUEL_EFF_A_UNIT"     // 8 油耗单位 A 原始码
    };

    private static final int TEST_OK = 0;
    private static final int TEST_MISSING = 1;

    private long lastFixElapsed = -100000L;
    private int failStreak = 0;
    private boolean loggedOk = false;

    int[] readAll() {
        int[] out = new int[KEYS.length];
        int missing = 0;
        for (int i = 0; i < KEYS.length; i++) {
            out[i] = readOne(KEYS[i]);
            if (out[i] == Integer.MIN_VALUE) missing++;
        }
        if (missing > 0) {
            // 先探测文件是否根本不存在(没装 Honda Hack / 钩子未激活), 不存在就不必打扰 su
            if (exists(KEYS[0])) {
                if (tryFixPermissions()) {
                    for (int i = 0; i < KEYS.length; i++) {
                        if (out[i] == Integer.MIN_VALUE) out[i] = readOne(KEYS[i]);
                    }
                }
            } else {
                if (loggedOk || failStreak == 0) {
                    Log.w(TAG, "shared_files 不存在或不可访问: " + DIR + KEYS[0]);
                }
            }
            failStreak++;
            loggedOk = false;
        } else {
            if (!loggedOk) Log.i(TAG, "shared_files 读取正常 (9 个键)");
            loggedOk = true;
            failStreak = 0;
        }
        return out;
    }

    private boolean exists(String key) {
        try {
            return new java.io.File(DIR + key).exists();
        } catch (Throwable t) {
            return false;
        }
    }

    private int readOne(String key) {
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(DIR + key, "r");
            if (raf.length() < 4L) return Integer.MIN_VALUE;
            return raf.readInt(); // 大端
        } catch (Throwable t) {
            return Integer.MIN_VALUE;
        } finally {
            if (raf != null) {
                try { raf.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private boolean tryFixPermissions() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastFixElapsed < 15000L) return false;
        lastFixElapsed = now;
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{
                    "su", "-c",
                    "chmod 755 /data/local/tmp/shared_files 2>/dev/null; chmod 644 /data/local/tmp/shared_files/* 2>/dev/null"
            });
            long deadline = now + 2500L;
            while (SystemClock.elapsedRealtime() < deadline) {
                try {
                    p.exitValue();
                    return true;
                } catch (IllegalThreadStateException running) {
                    try { Thread.sleep(80L); } catch (InterruptedException ie) { return true; }
                }
            }
            try { p.destroy(); } catch (Throwable ignored) {}
            return true; // chmod 可能已执行, 交给下一轮读验证
        } catch (Throwable t) {
            Log.w(TAG, "su chmod 失败: " + t);
            return false;
        }
    }
}
