package com.ltpo165.app;

import android.os.BadParcelableException;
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
 *   - Used only if `tx 16` is explicitly unsupported or denied (`PRIORITY_MEMC = 70`).
 */
public final class OplusRateBridge {
    private static final String TAG = "LTPO165";
    private static final String SERVICE_NAME = "oplusscreenmode";
    private static final String IFACE_NAME = "com.oplus.screenmode.IOplusScreenMode";

    private static final int DEFAULT_TX_TOKEN_RATE = 13;
    private static final int DEFAULT_TX_PS_MODE_TOKEN = 16;

    public static final int RESULT_OK = 1;
    public static final int RESULT_REFUSED = 0;
    public static final int RESULT_IPC_ERROR = -1; // Delivery unknown.
    public static final int RESULT_NOT_SENT = -2;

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
        return withRetry((high, enable, rate) -> transact(getService(), token, high, enable, rate));
    }

    static DisplayVote withRetry(DisplayVote.Transport attempt) {
        return new DisplayVote((high, enable, rate) -> {
            int result = attempt.request(high, enable, rate);
            if (result != RESULT_IPC_ERROR) return result;
            // A refusal or missing service on retry says nothing about the first call.
            return attempt.request(high, enable, rate) == RESULT_OK ? RESULT_OK : RESULT_IPC_ERROR;
        });
    }

    /**
     * Classify exceptions thrown during Binder vote transactions.
     * OTA signature drift (IllegalArgumentException, UnsupportedOperationException,
     * BadParcelableException) and SecurityException are treated as explicit refusals so
     * DisplayVote can disable tx 16 and fall back cleanly to tx 13 instead of wedging pending=true.
     */
    static int classifyException(Throwable t, boolean attempted) {
        if (!attempted) return RESULT_NOT_SENT;
        if (t instanceof SecurityException
                || t instanceof IllegalArgumentException
                || t instanceof UnsupportedOperationException
                || t instanceof BadParcelableException) {
            return RESULT_REFUSED;
        }
        return RESULT_IPC_ERROR;
    }

    // Both routes have the same argument layout. Only tx13 returns a boolean.
    static int transact(IBinder svc, IBinder token, boolean high, boolean enable, int rateId) {
        if (svc == null) return RESULT_NOT_SENT;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        boolean attempted = false;
        try {
            data.writeInterfaceToken(IFACE_NAME);
            data.writeInt(enable ? 1 : 0);
            data.writeInt(rateId);
            data.writeStrongBinder(token);
            int code = high ? psModeTx() : tokenTx();
            attempted = true;
            if (!svc.transact(code, data, reply, 0)) return RESULT_REFUSED;
            if (reply.dataAvail() < Integer.BYTES) {
                cachedService = null;
                return RESULT_IPC_ERROR;
            }
            reply.readException();
            if (high) return RESULT_OK;
            if (reply.dataAvail() < Integer.BYTES) {
                cachedService = null;
                return RESULT_IPC_ERROR;
            }
            return reply.readInt() != 0 ? RESULT_OK : RESULT_REFUSED;
        } catch (Throwable t) {
            int result = classifyException(t, attempted);
            if (result == RESULT_REFUSED) {
                Log.w(TAG, "Display vote refused", t);
            } else {
                cachedService = null;
                Log.w(TAG, "Display vote transaction failed", t);
            }
            return result;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
