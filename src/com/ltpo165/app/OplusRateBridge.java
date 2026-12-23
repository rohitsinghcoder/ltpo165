package com.ltpo165.app;

import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Unguarded ColorOS/OxygenOS oplusscreenmode binder bridge.
 *
 * Primary path: requestRefreshRateWithToken(boolean enable, int rateId, IBinder token)
 *   - tx 13 (0x0d) on OnePlus 15 ColorOS 17 (auto-resolved from Stub when readable)
 *   - Sets PRIORITY_MEMC display-wide vote when enable=true, cleanly releases to stock
 *     1-120 Hz LTPO ADFR (1 Hz hardware min_fps within ~15 ms) when enable=false.
 *   - Automatically unlinked by system_server if process dies (token.linkToDeath).
 */
public final class OplusRateBridge {
    private static final String TAG = "LTPO165";
    private static final String SERVICE_NAME = "oplusscreenmode";
    private static final String IFACE_NAME = "com.oplus.screenmode.IOplusScreenMode";

    private static final int DEFAULT_TX_GAME_RATE = 12;
    private static final int DEFAULT_TX_TOKEN_RATE = 13;

    private static volatile int txTokenRate = -1;
    private static volatile int txGameRate = -1;

    private OplusRateBridge() {}

    private static IBinder getService() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method m = sm.getMethod("getService", String.class);
            return (IBinder) m.invoke(null, SERVICE_NAME);
        } catch (Throwable t) {
            Log.w(TAG, "getService(oplusscreenmode) failed", t);
            return null;
        }
    }

    private static int resolveTxCode(String methodName, int fallback) {
        try {
            Class<?> stub = Class.forName(IFACE_NAME + "$Stub");
            Field f = stub.getDeclaredField("TRANSACTION_" + methodName);
            f.setAccessible(true);
            int code = f.getInt(null);
            if (code > 0) {
                Log.i(TAG, "Resolved " + methodName + " = tx " + code);
                return code;
            }
        } catch (Throwable ignored) {
            // Hidden API / reflection restricted on some builds; use verified default.
        }
        return fallback;
    }

    private static int tokenTx() {
        if (txTokenRate < 0) {
            txTokenRate = resolveTxCode("requestRefreshRateWithToken", DEFAULT_TX_TOKEN_RATE);
        }
        return txTokenRate;
    }

    private static int gameTx() {
        if (txGameRate < 0) {
            txGameRate = resolveTxCode("requestGameRefreshRate", DEFAULT_TX_GAME_RATE);
        }
        return txGameRate;
    }

    public static boolean isServiceReachable() {
        return getService() != null;
    }

    public static boolean holdDisplayRate(int rateId, IBinder token) {
        return transactToken(true, rateId, token);
    }

    public static boolean releaseDisplayRate(IBinder token) {
        return transactToken(false, 0, token);
    }

    private static boolean transactToken(boolean enable, int rateId, IBinder token) {
        IBinder svc = getService();
        if (svc == null || token == null) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(IFACE_NAME);
            data.writeInt(enable ? 1 : 0);
            data.writeInt(rateId);
            data.writeStrongBinder(token);
            boolean ok = svc.transact(tokenTx(), data, reply, 0);
            reply.readException();
            int res = reply.readInt();
            return ok && res != 0;
        } catch (Throwable t) {
            Log.w(TAG, "transactToken(enable=" + enable + ", rate=" + rateId + ") failed", t);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    public static boolean setGameRate(String pkg, int rateId) {
        IBinder svc = getService();
        if (svc == null || pkg == null || pkg.isEmpty()) return false;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(IFACE_NAME);
            data.writeString(pkg);
            data.writeInt(rateId);
            boolean ok = svc.transact(gameTx(), data, reply, 0);
            reply.readException();
            return ok && reply.readInt() != 0;
        } catch (Throwable t) {
            Log.w(TAG, "setGameRate(" + pkg + ", " + rateId + ") failed", t);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
