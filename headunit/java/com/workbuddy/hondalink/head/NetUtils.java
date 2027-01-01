package com.workbuddy.hondalink.head;

import android.content.Context;
import android.net.wifi.WifiManager;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** 局域网地址工具 (API 17 无 ConnectivityManager 的按网络取地址接口, 直接用 WifiManager DhcpInfo)。 */
final class NetUtils {
    private NetUtils() {}

    static String localIp(Context c) {
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                android.net.DhcpInfo d = wm.getDhcpInfo();
                if (d != null && d.ipAddress != 0) return intToIp(d.ipAddress);
            }
        } catch (Throwable ignored) {}
        return "";
    }

    static List<String> broadcastAddresses(Context c) {
        LinkedHashSet<String> set = new LinkedHashSet<String>();
        set.add("255.255.255.255");
        try {
            WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                android.net.DhcpInfo d = wm.getDhcpInfo();
                if (d != null && d.ipAddress != 0 && d.netmask != 0) {
                    int b = (d.ipAddress & d.netmask) | (~d.netmask);
                    set.add(intToIp(b));
                }
            }
        } catch (Throwable ignored) {}
        return new ArrayList<String>(set);
    }

    static String intToIp(int v) {
        return (v & 0xff) + "." + ((v >> 8) & 0xff) + "." + ((v >> 16) & 0xff) + "." + ((v >> 24) & 0xff);
    }
}
