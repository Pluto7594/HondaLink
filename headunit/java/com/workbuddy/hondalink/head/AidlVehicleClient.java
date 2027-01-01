package com.workbuddy.hondalink.head;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

/**
 * 通过原始 Binder 事务直接对接车机 Mitsubishi VehicleInfoManager 服务(Honda Hack 7.4.7 的 AIDL 接口):
 *
 *   action / 描述符:
 *     com.mitsubishielectric.ada.appservice.vehicleinfomanager.IVehicleInfoManagerApService
 *
 *   管理器方法 (由 Honda Hack 的 d.b.a.a.c.f$a$a 字节码还原):
 *     transact(98,  [token, IBinder listener]) -> int   注册 IVehicleBatteryAndVspPulseInformationListener
 *     transact(101, [token, IBinder listener]) -> int   注册 IVehicleGearInformationListener
 *     transact(99,  [token, IBinder listener]) -> int   注销上述电量监听
 *     transact(100, [token, IBinder listener]) -> int   注销上述挡位监听
 *
 *   回调 (服务端调用我们的 Binder.onTransact):
 *     电量监听 a(J,I):  int 参数为电压 x100 (Honda Hack 中 int/100.0f 即伏特)
 *     挡位监听 d(I):    int 参数为原始挡位码
 *
 * 全程 try/catch: 服务不存在 / 权限不足 / 版本差异时静默降级, 不影响其他数据源。
 */
final class AidlVehicleClient {
    interface Callback {
        void onVoltage(int hundredths);
        void onGear(int gear);
        void onConnection(boolean connected, String detail);
    }

    static final String DESC = "com.mitsubishielectric.ada.appservice.vehicleinfomanager.IVehicleInfoManagerApService";
    static final String DESC_BATTERY = "com.mitsubishielectric.ada.appservice.vehicleinfomanager.IVehicleBatteryAndVspPulseInformationListener";
    static final String DESC_GEAR = "com.mitsubishielectric.ada.appservice.vehicleinfomanager.IVehicleGearInformationListener";

    private static final int TX_REG_BATTERY = 98;
    private static final int TX_UNREG_BATTERY = 99;
    private static final int TX_UNREG_GEAR = 100;
    private static final int TX_REG_GEAR = 101;

    private final Context ctx;
    private final Callback cb;
    private boolean bound = false;
    private volatile IBinder remote;

    private final Binder batteryListener = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == IBinder.INTERFACE_TRANSACTION) {
                reply.writeString(DESC_BATTERY);
                return true;
            }
            try {
                data.enforceInterface(DESC_BATTERY);
                data.readLong();              // 时间戳/脉冲计数值, 不使用
                int v = data.readInt();       // 电压 x100
                cb.onVoltage(v);
            } catch (Throwable ignored) {
            }
            return true;
        }
    };

    private final Binder gearListener = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == IBinder.INTERFACE_TRANSACTION) {
                reply.writeString(DESC_GEAR);
                return true;
            }
            try {
                data.enforceInterface(DESC_GEAR);
                int g = data.readInt();
                cb.onGear(g);
            } catch (Throwable ignored) {
            }
            return true;
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            remote = service;
            boolean okBat = register(service, TX_REG_BATTERY, batteryListener);
            boolean okGear = register(service, TX_REG_GEAR, gearListener);
            cb.onConnection(okBat || okGear,
                    "connected " + (name != null ? name.getClassName() : "?") + " battery=" + okBat + " gear=" + okGear);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            remote = null;
            cb.onConnection(false, "disconnected");
        }
    };

    AidlVehicleClient(Context c, Callback cb) {
        this.ctx = c.getApplicationContext();
        this.cb = cb;
    }

    void start() {
        try {
            // 与分析一致: 用接口描述符作为隐式 action, BIND_AUTO_CREATE
            Intent i = new Intent(DESC);
            bound = ctx.bindService(i, conn, Context.BIND_AUTO_CREATE);
            if (!bound) cb.onConnection(false, "bindService=false");
        } catch (Throwable t) {
            bound = false;
            cb.onConnection(false, "bind exception: " + t);
        }
    }

    void stop() {
        IBinder b = remote;
        if (b != null) {
            unregister(b, TX_UNREG_BATTERY, batteryListener);
            unregister(b, TX_UNREG_GEAR, gearListener);
        }
        try {
            if (bound) ctx.unbindService(conn);
        } catch (Throwable ignored) {
        }
        bound = false;
        remote = null;
    }

    private boolean register(IBinder b, int tx, Binder listener) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESC);
            data.writeStrongBinder(listener);
            boolean ok = b.transact(tx, data, reply, 0);
            if (!ok) return false;
            reply.readException();
            reply.readInt();
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private void unregister(IBinder b, int tx, Binder listener) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESC);
            data.writeStrongBinder(listener);
            b.transact(tx, data, reply, 0);
            reply.readException();
        } catch (Throwable ignored) {
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
