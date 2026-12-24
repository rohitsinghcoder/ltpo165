package com.ltpo165.app;

import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Unguarded ColorOS/OxygenOS `oplusscreenmode` binder bridge.
 *
 * Primary path (ColorOS 17 bytecode-verified on OnePlus 15):
 *   `enterPSModeOnRateWithToken(boolean open, int rateId, IBinder token)` (tx 16, void return)
 *   - Votes at `PRIORITY_RATING_MODE = 140`, outranking `PRIORITY_LAUNCHER_REQUEST (85)` and
 *     `PRIORITY_START_ANIMATION_BOOST (90)` so app switches, home swipes, and recents stay at
 *     165 Hz instead of dropping to 120 Hz.
 *   - Properly linked to `DeathRecipient` (case 140): process death should remove this vote.
 *   - Callers MUST pair high-priority mode with lockscreen/FOD (`130`) and thermal (`80`) guards.
 *
 * Automatic fallback path:
 *   `requestRefreshRateWithToken(boolean enable, int rateId, IBinder token)` (tx 13, boolean return)
 *   - Used if `tx 16` is unavailable/denied (`PRIORITY_MEMC = 70`).
 */
public final class OplusRateBridge {
    private static final String TAG = "LTPO165";
    private static final String SERVICE_NAME = "oplusscreenmode";
    private static final String IFACE_NAME = "com.oplus.screenmode.IOplusScreenMode";

    private static final int DEFAULT_TX_TOKEN_RATE = 13;
    private static final int DEFAULT_TX_PS_MODE_TOKEN = 16;

    public static final int RESULT_OK = 1;
    public static final int RESULT_REFUSED = 0;
    public static final int RESULT_IPC_ERROR = -1;

    private static volatile IBinder cachedService;
    private static volatile Method getServiceMethod;
    private static volatile int txTokenRate = -1;
    private static volatile int txPsModeToken = -1;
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

    private static int psModeTx() {
        int c = txPsModeToken;
        if (c < 0) {
            c = resolveTxCode("enterPSModeOnRateWithToken", DEFAULT_TX_PS_MODE_TOKEN);
            txPsModeToken = c;
        }
        return c;
    }

    public static boolean isServiceReachable() {
        return getService() != null;
    }

    static DisplayVote forToken(IBinder token) {
        return new DisplayVote((high, enable, rate) -> high
                ? transactPsModeToken(enable, rate, token)
                : transactLegacyToken(enable, rate, token));
    }

    /**
     * void enterPSModeOnRateWithToken(boolean open, int rateId, IBinder token) [tx 16, PRIORITY_RATING_MODE=140].
     * Returns RESULT_OK on clean delivery, RESULT_REFUSED on SecurityException, or RESULT_IPC_ERROR on transport error.
     */
    private static int transactPsModeToken(boolean enable, int rateId, IBinder token) {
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
                boolean ok = svc.transact(psModeTx(), data, reply, 0);
                if (!ok) return RESULT_REFUSED; // Unknown transaction on this firmware
                reply.readException();
                return RESULT_OK;
            } catch (SecurityException se) {
                Log.w(TAG, "enterPSModeOnRateWithToken denied", se);
                return RESULT_REFUSED;
            } catch (Throwable t) {
                cachedService = null;
                if (attempt == 1) {
                    Log.w(TAG, "transactPsModeToken(enable=" + enable + ", rate=" + rateId + ") failed", t);
                }
            } finally {
                data.recycle();
                reply.recycle();
            }
        }
        return RESULT_IPC_ERROR;
    }

    /** boolean requestRefreshRateWithToken(boolean enable, int rateId, IBinder token) [tx 13, PRIORITY_MEMC=70]. */
    private static int transactLegacyToken(boolean enable, int rateId, IBinder token) {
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
                if (!ok) return RESULT_REFUSED; // Unknown transaction on this firmware
                reply.readException();
                return reply.readInt() != 0 ? RESULT_OK : RESULT_REFUSED;
            } catch (Throwable t) {
                cachedService = null;
                if (attempt == 1) {
                    Log.w(TAG, "transactLegacyToken(enable=" + enable + ", rate=" + rateId + ") failed", t);
                }
            } finally {
                data.recycle();
                reply.recycle();
            }
        }
        return RESULT_IPC_ERROR;
    }
}
