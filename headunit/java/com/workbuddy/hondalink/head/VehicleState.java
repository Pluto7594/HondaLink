package com.workbuddy.hondalink.head;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * 车机端最新车辆数据快照。
 * 每个字段为 null 表示从未取到过; 取到后一直保留最后值。
 * 各字段的原始码/缩放见 {@link Protocol}。
 */
final class VehicleState {
    volatile Integer speedKmh;   // km/h
    volatile Integer coolantC;   // 实际摄氏度 (文件原始值 - 40)
    volatile Integer tripA;      // 小计里程 A, 原始整数
    volatile Integer tripUnit;   // 0=km, 其它=mi
    volatile Integer dteKm;      // 续航里程, km 整数 (DISTANCE_TO_EMPTY 原值)
    volatile Integer avgFuel;    // 平均油耗, 0.1 单位
    volatile Integer avgFuelUnit;
    volatile Integer avgFuelA;   // 平均油耗 A, 0.1 单位
    volatile Integer avgFuelAUnit;
    volatile Integer voltage100; // 0.01V
    volatile Integer gear;       // 原始挡位码
    volatile Boolean gpsOk;      // GPS 是否已定位
    volatile Integer bearing;    // 0..359 度

    JSONObject toJson() throws JSONException {
        JSONObject d = new JSONObject();
        put(d, "spd", speedKmh);
        put(d, "cool", coolantC);
        put(d, "tripA", tripA);
        put(d, "tripU", tripUnit);
        put(d, "dte", dteKm);
        put(d, "avgF", avgFuel);
        put(d, "avgFU", avgFuelUnit);
        put(d, "avgFA", avgFuelA);
        put(d, "avgFAU", avgFuelAUnit);
        put(d, "volt", voltage100);
        put(d, "gear", gear);
        if (gpsOk != null) d.put("gps", gpsOk.booleanValue() ? 1 : 0);
        put(d, "brg", bearing);
        return d;
    }

    private static void put(JSONObject o, String k, Integer v) throws JSONException {
        if (v != null) o.put(k, v.intValue());
    }
}
