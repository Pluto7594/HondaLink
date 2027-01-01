package com.workbuddy.hondalink.head;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import java.security.MessageDigest;
import java.security.SecureRandom;

/** 车机端持久化: 设备 ID、配对码、配对令牌、手机 IP。 */
final class Prefs {
    private static final String NAME = "hhl_head";
    private static final String K_UNIT_ID = "unit_id";
    private static final String K_PAIR_CODE = "pair_code";
    private static final String K_TOKEN = "token";
    private static final String K_PHONE_IP = "phone_ip";
    private static final String K_PHONE_NAME = "phone_name";
    private static final String K_PAIRED = "paired";

    private Prefs() {}

    static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    /** 首次调用时生成设备 ID 与 6 位配对码并落盘。 */
    static synchronized void ensure(Context c) {
        SharedPreferences p = sp(c);
        SharedPreferences.Editor e = null;
        if (p.getString(K_UNIT_ID, null) == null) {
            e = p.edit();
            e.putString(K_UNIT_ID, genUnitId(c));
        }
        if (p.getString(K_PAIR_CODE, null) == null) {
            if (e == null) e = p.edit();
            e.putString(K_PAIR_CODE, genPairCode());
        }
        if (e != null) e.commit();
    }

    static String unitId(Context c) {
        ensure(c);
        return sp(c).getString(K_UNIT_ID, "HU-000000");
    }

    static String pairCode(Context c) {
        ensure(c);
        return sp(c).getString(K_PAIR_CODE, "000000");
    }

    static boolean isPaired(Context c) {
        return sp(c).getBoolean(K_PAIRED, false) && sp(c).getString(K_TOKEN, "").length() >= 16;
    }

    static String token(Context c) {
        return sp(c).getString(K_TOKEN, "");
    }

    static String phoneIp(Context c) {
        return sp(c).getString(K_PHONE_IP, "");
    }

    static String phoneName(Context c) {
        return sp(c).getString(K_PHONE_NAME, "");
    }

    static void savePair(Context c, String token, String phoneIp, String phoneName) {
        sp(c).edit()
                .putString(K_TOKEN, token)
                .putString(K_PHONE_IP, phoneIp)
                .putString(K_PHONE_NAME, phoneName == null ? "" : phoneName)
                .putBoolean(K_PAIRED, true)
                .commit();
    }

    static void savePhoneIp(Context c, String ip) {
        if (ip == null || ip.length() == 0) return;
        if (ip.equals(phoneIp(c))) return;
        sp(c).edit().putString(K_PHONE_IP, ip).apply();
    }

    private static String genUnitId(Context c) {
        String seed = null;
        try {
            seed = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (Throwable ignored) {}
        if (seed == null || seed.length() == 0) seed = String.valueOf(System.nanoTime());
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(seed.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder("HU-");
            for (int i = 0; i < 4; i++) sb.append(String.format("%02X", d[i] & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return "HU-" + Integer.toHexString(seed.hashCode()).toUpperCase();
        }
    }

    private static String genPairCode() {
        SecureRandom r = new SecureRandom();
        int v = r.nextInt(1000000);
        return String.format("%06d", v);
    }
}
