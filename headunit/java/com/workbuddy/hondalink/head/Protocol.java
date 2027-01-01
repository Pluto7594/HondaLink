package com.workbuddy.hondalink.head;

/**
 * HondaLink 车机端 <-> 手机端 局域网协议常量。
 * 传输层: UDP 广播发现 + UDP 单播数据, 端口 47811。
 */
final class Protocol {
    private Protocol() {}

    static final int PORT = 47811;

    /** 手机端广播的发现报文(纯文本, 便于用 netcat 调试)。 */
    static final String DISC = "HHLINK1:DISC";

    /** 采集 + 发送周期。 */
    static final long TICK_MS = 1000L;

    // JSON 报文的 "t" 字段取值
    static final String T_OFFER = "offer";   // 车机 -> 手机: 设备信息
    static final String T_PAIR = "pair";     // 手机 -> 车机: 配对请求 {code, tk, name, id}
    static final String T_PAIRED = "paired"; // 车机 -> 手机: 配对结果 {ok, id, name}
    static final String T_HELLO = "hello";   // 手机 -> 车机: 刷新手机 IP {tk}
    static final String T_HERE = "here";     // 车机 -> 手机: hello 应答
    static final String T_DATA = "data";     // 车机 -> 手机: 每秒车辆数据

    // ---- 车辆数据字段(与 Honda Hack 7.4.7 的分析一致) ----
    // spd   车速, km/h, int (文件 SET_SPEED 原始值, 钩子内部已将 [1]/100)
    // cool  冷却液温度, 实际摄氏度, int (文件 ENG_COOLANT_TEMP 原始值 - 40)
    // tripA 小计里程 A, int, 单位由 tripU 决定 (文件 TRIP_A_DISTANCE)
    // tripU 距离单位原始码: 0=km, 其它=mi (文件 TRIP_A_UNIT)
    // dte   续航里程, 整数, 单位随 tripU (文件 DISTANCE_TO_EMPTY 原值, 不再除以 10)
    // avgF  平均油耗, 0.1 单位 (文件 AVG_FUEL_EFF -> 展示值 = 原始值/10.0)
    // avgFU 平均油耗单位原始码: 0=km/l, 1=mpg, 2=mpg(UK), 其它=L/100km (AVG_FUEL_EFF_UNIT)
    // avgFA 平均油耗 A, 0.1 单位 (文件 AVG_FUEL_EFF_A)
    // avgFAU 平均油耗 A 单位原始码 (AVG_FUEL_EFF_A_UNIT)
    // volt  电瓶电压, 0.01V, int (AIDL BatteryAndVspPulse: int/100.0f)
    // gear  挡位原始码, int (AIDL GearInformationListener d(I))
    // gps   GPS 是否已定位: 0/1
    // brg   方位角, 度, int 0..359
}
