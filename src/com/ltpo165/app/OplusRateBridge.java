package com.ltpo165.app;

import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Unguarded ColorOS/OxygenOS oplusscreenmode binder bridge.
 *
 * Caches IBinder & ServiceManager reflection handle so hot-path rate switches incur minimal overhead.
 * Primary path: requestRefreshRateWithToken(boolean enable, int rateId, IBinder token) (tx 13).
 *   - Linked to token death by system_server: process stop/crash always restores stock LTPO.
 */
public final class OplusRateBridge {
    private static final String TAG = "LTPO165";
    private static final String SERVICE_NAME = "oplusscreenmode";
    private static final String IFACE_NAME = "com.oplus.screenmode.IOplusScreenMode";

    private static final int DEFAULT_TX_GAME_RATE = 12;
    private static final int DEFAULT_TX_TOKEN_RATE = 13;

    public static final int RESULT_OK = 1;
    public static final int RESULT_REFUSED = 0;
    public static final int RESULT_IPC_ERROR = -1;

    private static volatile IBinder cachedService;
    private static volatile Method getServiceMethod;
    private static volatile int txTokenRate = -1;
    private static volatile int txGameRate = -1;

    private OplusRateBridge() {}

    static IBinder getSystemService(String name) {
        try {
            Method m = getServiceMethod;
            if (m == null) {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                m = sm.getMethod("getService", String.class);
                getServiceMethod = m;
            }
            return (IBinder) m.invoke(null, name);
        } catch (Throwable t) {
            Log.w(TAG, "getService(" + name + ") failed", t);
            return null;
        }
    }

    private static IBinder getService() {
        IBinder svc = cachedService;
        if (svc != null && svc.isBinderAlive()) return svc;
        svc = getSystemService(SERVICE_NAME);
        cachedService = svc;
        return svc;
    }

    private static int resolveTxCode(String methodName, int fallback) {
        try {
            Class<?> stub = Class.forName(IFACE_NAME + "$Stub");
            Field f = stub.getDeclaredField("TRANSACTION_" + methodName);
            f.setAccessible(true);
            int code = f.getInt(null);
            if (code > 0) return code;
        } catch (Throwable ignored) {}
        return fallback;
    }

    private static int tokenTx() {
        int c = txTokenRate;
        if (c < 0) {
            c = resolveTxCode("requestRefreshRateWithToken", DEFAULT_TX_TOKEN_RATE);
            txTokenRate = c;
        }
        return c;
    }

    private static int gameTx() {
        int c = txGameRate;
        if (c < 0) {
            c = resolveTxCode("requestGameRefreshRate", DEFAULT_TX_GAME_RATE);
            txGameRate = c;
        }
        return c;
    }

    public static boolean isServiceReachable() {
        return getService() != null;
    }

    public static boolean holdDisplayRate(int rateId, IBinder token) {
        return transactTokenWithRetry(true, rateId, token) == RESULT_OK;
    }

    public static boolean releaseDisplayRate(IBinder token) {
        return releaseDisplayRateStatus(token) >= RESULT_REFUSED;
    }

    /**
     * Releases the display token with an immediate single retry on stale-binder transport failure.
     * Returns RESULT_OK (1), RESULT_REFUSED (0, cleanly delivered), or RESULT_IPC_ERROR (-1).
     */
    public static int releaseDisplayRateStatus(IBinder token) {
        return transactTokenWithRetry(false, 0, token);
    }

    private static int transactTokenWithRetry(boolean enable, int rateId, IBinder token) {
        if (token == null) return RESULT_IPC_ERROR;
        for (int attempt = 0; attempt < 2; attempt++) {
            IBinder svc = getService();
            if (svc == null) return RESULT_IPC_ERROR;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(IFACE_NAME);
                data.writeInt(enable ? 1 : 0);
                data.writeInt(rateId);
                data.writeStrongBinder(token);
                boolean ok = svc.transact(tokenTx(), data, reply, 0);
                if (!ok) {
                    cachedService = null;
                    continue;
                }
                reply.readException();
                return reply.readInt() != 0 ? RESULT_OK : RESULT_REFUSED;
            } catch (Throwable t) {
                cachedService = null;
                if (attempt == 1) {
                    Log.w(TAG, "transactToken(enable=" + enable + ", rate=" + rateId + ") failed", t);
                }
            } finally {
                data.recycle();
                reply.recycle();
            }
        }
        return RESULT_IPC_ERROR;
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
            cachedService = null;
            Log.w(TAG, "setGameRate(" + pkg + ", " + rateId + ") failed", t);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
