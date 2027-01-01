package com.workbuddy.hondalink.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import java.security.MessageDigest;

/** 手机端持久化: 配对信息、最后快照、显示项开关、核心图、里程累计、停车定位。 */
final class Store {
    private static final String NAME = "hhl_phone";

    private Store() {}

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    static synchronized String phoneId(Context c) {
        SharedPreferences p = sp(c);
        String id = p.getString("phone_id", null);
        if (id == null) {
            String seed = null;
            try {
                seed = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ANDROID_ID);
            } catch (Throwable ignored) {}
            if (seed == null) seed = String.valueOf(System.nanoTime());
            try {
                MessageDigest md = MessageDigest.getInstance("MD5");
                byte[] d = md.digest(seed.getBytes("UTF-8"));
                StringBuilder sb = new StringBuilder("PH-");
                for (int i = 0; i < 4; i++) sb.append(String.format("%02X", d[i] & 0xff));
                id = sb.toString();
            } catch (Throwable t) {
                id = "PH-" + Integer.toHexString(seed.hashCode()).toUpperCase();
            }
            p.edit().putString("phone_id", id).apply();
        }
        return id;
    }

    static boolean isPaired(Context c) {
        return sp(c).getString("token", "").length() >= 16 && sp(c).getString("head_id", "").length() > 0;
    }

    static String token(Context c) {
        return sp(c).getString("token", "");
    }

    static String headId(Context c) {
        return sp(c).getString("head_id", "");
    }

    static String headName(Context c) {
        return sp(c).getString("head_name", "");
    }

    static String headIp(Context c) {
        return sp(c).getString("head_ip", "");
    }

    static void savePair(Context c, String token, String headId, String headName, String headIp) {
        sp(c).edit()
                .putString("token", token)
                .putString("head_id", headId)
                .putString("head_name", headName)
                .putString("head_ip", headIp)
                .commit();
    }

    static void saveHeadIp(Context c, String ip) {
        if (ip == null || ip.length() == 0 || ip.equals(headIp(c))) return;
        sp(c).edit().putString("head_ip", ip).apply();
    }

    static void saveLast(Context c, String json, long wallTs) {
        sp(c).edit().putString("last_json", json).putLong("last_ts", wallTs).apply();
    }

    static String lastJson(Context c) {
        return sp(c).getString("last_json", "");
    }

    static long lastTs(Context c) {
        return sp(c).getLong("last_ts", 0L);
    }

    static void clearPair(Context c) {
        sp(c).edit()
                .remove("token").remove("head_id").remove("head_name").remove("head_ip")
                .apply();
    }

    // ------------------------------------------------------------------ 显示项开关

    /** 显示项默认全部开启; key 见 MainActivity 卡片定义。 */
    static boolean show(Context c, String key) {
        return sp(c).getBoolean("show_" + key, true);
    }

    static void setShow(Context c, String key, boolean on) {
        sp(c).edit().putBoolean("show_" + key, on).apply();
    }

    // ------------------------------------------------------------------ 核心展示区图片

    static String coreImgUri(Context c) {
        return sp(c).getString("core_img_uri", "");
    }

    static void setCoreImgUri(Context c, String uri) {
        if (uri == null) uri = "";
        sp(c).edit().putString("core_img_uri", uri).commit();
    }

    // ------------------------------------------------------------------ 核心展示区图片(裁剪输出)

    /** 裁剪后保存到应用私有目录的图片路径; 非空时优先于 core_img_uri 使用。 */
    static String coreImgPath(Context c) {
        return sp(c).getString("core_img_path", "");
    }

    static void setCoreImgPath(Context c, String path) {
        if (path == null) path = "";
        sp(c).edit().putString("core_img_path", path).commit();
    }

    // ------------------------------------------------------------------ 里程累计

    /** 本次行驶距离(km), 由 LinkService 按车速对时间积分后持久化。 */
    static float tripKm(Context c) {
        return sp(c).getFloat("trip_km", 0f);
    }

    static void saveTripKm(Context c, double km) {
        sp(c).edit().putFloat("trip_km", (float) km).apply();
    }

    /** 是否已手动设置过总行驶里程初始值。 */
    static boolean odoInited(Context c) {
        return sp(c).getBoolean("odo_inited", false);
    }

    /** 总行驶里程基准: 总里程 = odoBaseKm + 本次行驶距离 tripKm。 */
    static float odoBaseKm(Context c) {
        return sp(c).getFloat("odo_base_km", 0f);
    }

    /** 手动设置当前总里程: 令 base = 输入值 - 当前本次行驶距离, 之后本次行驶距离继续累加。 */
    static void setOdoNow(Context c, double totalKm, double currentTripKm) {
        sp(c).edit()
                .putBoolean("odo_inited", true)
                .putFloat("odo_base_km", (float) (totalKm - currentTripKm))
                .commit();
    }

    // ------------------------------------------------------------------ 停车定位缓存

    static void saveLocation(Context c, double lat, double lon, float acc, long ts,
                             String addr, String detail) {
        sp(c).edit()
                .putString("loc_lat", Double.toString(lat))
                .putString("loc_lon", Double.toString(lon))
                .putFloat("loc_acc", acc)
                .putLong("loc_ts", ts)
                .putString("loc_addr", addr == null ? "" : addr)
                .putString("loc_detail", detail == null ? "" : detail)
                .apply();
    }

    static String[] loadLocation(Context c) {
        SharedPreferences p = sp(c);
        String lat = p.getString("loc_lat", "");
        if (lat.length() == 0) return null;
        return new String[]{
                lat,
                p.getString("loc_lon", "0"),
                String.valueOf(p.getFloat("loc_acc", 0f)),
                String.valueOf(p.getLong("loc_ts", 0L)),
                p.getString("loc_addr", ""),
                p.getString("loc_detail", "")
        };
    }
}
