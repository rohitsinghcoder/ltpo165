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
 *   - Properly linked to `DeathRecipient` (case 140): process stop/crash always restores stock 1 Hz LTPO.
 *   - Callers MUST pair high-priority mode with lockscreen/FOD (`130`) and thermal (`80`) guards.
 *
 * Automatic fallback path:
 *   `requestRefreshRateWithToken(boolean enable, int rateId, IBinder token)` (tx 13, boolean return)
 *   - Used if `tx 16` is unavailable/denied or when caller requests standard priority (`PRIORITY_MEMC = 70`).
 */
public final class OplusRateBridge {
    private static final String TAG = "LTPO165";
    private static final String SERVICE_NAME = "oplusscreenmode";
    private static final String IFACE_NAME = "com.oplus.screenmode.IOplusScreenMode";

    private static final int DEFAULT_TX_TOKEN_RATE = 13;
    private static final int DEFAULT_TX_PS_MODE_TOKEN = 16;

    private static final int MODE_NONE = 0;
    private static final int MODE_PS_140 = 1;
    private static final int MODE_TOKEN_70 = 2;

    public static final int RESULT_OK = 1;
    public static final int RESULT_REFUSED = 0;
    public static final int RESULT_IPC_ERROR = -1;

    private static volatile IBinder cachedService;
    private static volatile Method getServiceMethod;
    private static volatile int txTokenRate = -1;
    private static volatile int txPsModeToken = -1;
    private static volatile boolean psModeDisabled = false;
    private static volatile int psModeFailCount = 0;
    private static volatile int activeMode = MODE_NONE;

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

    public static boolean isHighPriorityAvailable() {
        return !psModeDisabled;
    }

    public static String getActiveModeLabel() {
        if (activeMode == MODE_PS_140) return "tx16(prio140)";
        if (activeMode == MODE_TOKEN_70) return "tx13(prio70)";
        return psModeDisabled ? "idle(tx13)" : "idle(tx16)";
    }

    public static boolean holdDisplayRate(int rateId, IBinder token) {
        return holdDisplayRate(rateId, token, true);
    }

    public static boolean holdDisplayRate(int rateId, IBinder token, boolean allowHighPriority) {
        if (token == null) return false;
        boolean wantPs = allowHighPriority && !psModeDisabled;
        if (wantPs) {
            if (activeMode == MODE_TOKEN_70) {
                transactLegacyToken(false, 0, token);
                activeMode = MODE_NONE;
            }
            int res = transactPsModeToken(true, rateId, token);
            if (res == RESULT_OK) {
                psModeFailCount = 0;
                activeMode = MODE_PS_140;
                return true;
            }
            // Fall back cleanly to tx 13 if tx 16 is unsupported or denied on this build.
            if (res == RESULT_REFUSED || ++psModeFailCount >= 3) {
                psModeDisabled = true;
            }
        } else if (activeMode == MODE_PS_140) {
            transactPsModeToken(false, 0, token);
            activeMode = MODE_NONE;
        }

        int legacy = transactLegacyToken(true, rateId, token);
        if (legacy == RESULT_OK) {
            activeMode = MODE_TOKEN_70;
            return true;
        }
        return false;
    }

    public static boolean releaseDisplayRate(IBinder token) {
        return releaseDisplayRateStatus(token) >= RESULT_REFUSED;
    }

    /**
     * Releases whichever display vote slot is currently held, with immediate single retry on
     * stale-binder transport failure. Returns RESULT_OK (1), RESULT_REFUSED (0), or RESULT_IPC_ERROR (-1).
     */
    public static int releaseDisplayRateStatus(IBinder token) {
        if (token == null) return RESULT_IPC_ERROR;
        int mode = activeMode;
        if (mode == MODE_PS_140) {
            int r = transactPsModeToken(false, 0, token);
            if (r >= RESULT_REFUSED) activeMode = MODE_NONE;
            return r;
        }
        if (mode == MODE_TOKEN_70) {
            int r = transactLegacyToken(false, 0, token);
            if (r >= RESULT_REFUSED) activeMode = MODE_NONE;
            return r;
        }
        // Defensive release when activeMode is MODE_NONE (e.g. onDestroy cleanup):
        int r = psModeDisabled
                ? transactLegacyToken(false, 0, token)
                : transactPsModeToken(false, 0, token);
        if (r < RESULT_REFUSED && !psModeDisabled) {
            r = transactLegacyToken(false, 0, token);
        }
        return r;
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
                if (!ok) {
                    cachedService = null;
                    continue;
                }
                reply.readException();
                return RESULT_OK;
            } catch (SecurityException se) {
                Log.w(TAG, "enterPSModeOnRateWithToken denied; falling back to tx 13", se);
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
                if (!ok) {
                    cachedService = null;
                    continue;
                }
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
