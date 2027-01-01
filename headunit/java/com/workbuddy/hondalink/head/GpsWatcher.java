package com.workbuddy.hondalink.head;

import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;

/** GPS: 定位可用状态 + 方位角 (对应分析中的 GPS_STATUS / UPDATE_BEARING 两个广播)。 */
final class GpsWatcher implements LocationListener {
    private final LocationManager lm;
    volatile Boolean available = Boolean.FALSE;
    volatile Integer bearing = null;

    GpsWatcher(android.content.Context c) {
        LocationManager m = null;
        try {
            m = (LocationManager) c.getApplicationContext().getSystemService(android.content.Context.LOCATION_SERVICE);
        } catch (Throwable ignored) {}
        lm = m;
    }

    void start() {
        try {
            if (lm != null && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this);
            }
            available = Boolean.FALSE; // 定位前为未定位
        } catch (Throwable t) {
            available = Boolean.FALSE;
        }
    }

    void stop() {
        try {
            if (lm != null) lm.removeUpdates(this);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onLocationChanged(Location l) {
        if (l == null) return;
        available = Boolean.TRUE;
        if (l.hasBearing()) {
            int b = Math.round(l.getBearing());
            b = ((b % 360) + 360) % 360;
            bearing = Integer.valueOf(b);
        }
    }

    @Override
    public void onProviderDisabled(String provider) {
        if (LocationManager.GPS_PROVIDER.equals(provider)) available = Boolean.FALSE;
    }

    @Override
    public void onProviderEnabled(String provider) {
        if (LocationManager.GPS_PROVIDER.equals(provider)) available = Boolean.FALSE;
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle extras) {
    }
}
