package com.workbuddy.hondalink.phone;

/** 进程内共享状态: 后台服务写, 界面读。 */
final class LinkState {
    private LinkState() {}

    static volatile boolean serviceRunning = false;

    /** 最近一次收到合法数据包的 SystemClock.elapsedRealtime(); 0 表示本次进程尚未收到。 */
    static volatile long lastPacketElapsed = 0L;

    /** 最近一次收到合法数据包的墙钟时间, 用于显示"最后更新 HH:mm:ss"。 */
    static volatile long lastPacketWall = 0L;

    static volatile long lastSeq = -1L;

    /** 最近一次数据对象 d 的 JSON 字符串(空串表示无)。 */
    static volatile String snapshot = "";

    /** 本次行驶距离(km): 按 1Hz 车速积分累计, 服务写界面读。 */
    static volatile double tripKm = 0d;

    static void reset() {
        lastPacketElapsed = 0L;
        lastPacketWall = 0L;
        lastSeq = -1L;
        snapshot = "";
    }
}
