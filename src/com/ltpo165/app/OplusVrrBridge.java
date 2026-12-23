package com.ltpo165.app;

import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Field;

/**
 * Zero-permission bridge to ColorOS `oplus_vrr_service` (com.oplus.vrr.IOPlusRefreshRate).
 *
 * `getRefreshRateInfo()` (tx 69 on OnePlus 15 ColorOS 17) returns `"<reason>_<renderHz>_<modeHz>"`,
 * e.g. `"21_60.000000_120.000008"` while ColorOS TouchIdle is engaged (panel idling at 1 Hz)
 * and `"21_120.000000_120.000008"` the instant ColorOS's kernel touchscreen driver wakes the panel.
 *
 * Features:
 * - Zero Accessibility, zero Overlay, zero DUMP required (~0.3 ms binder call).
 * - Zero-allocation inline ASCII float parser on the hot path.
 * - Cooldown circuit-breaker (recovers cleanly after early boot or system_server restarts;
 *   never spin-loops on persistent errors).
 */
public final class OplusVrrBridge {
    private static final String TAG = "LTPO165";
    private static final String SERVICE_NAME = "oplus_vrr_service";
    private static final String IFACE_NAME = "com.oplus.vrr.IOPlusRefreshRate";
    private static final int DEFAULT_TX_GET_INFO = 69;

    private static final long NULL_RETRY_MS = 10_000L;
    private static final long FAILURE_COOLDOWN_MS = 60_000L;
    private static final int MAX_CONSECUTIVE_FAILURES = 5;

    private static volatile IBinder cachedService;
    private static volatile int txGetInfo = -1;
    private static volatile long nextRetryUptimeMs = 0L;
    private static volatile int consecutiveFailures = 0;
    private static volatile boolean securityDenied = false;

    private OplusVrrBridge() {}

    private static IBinder getService() {
        if (securityDenied) return null;
        IBinder svc = cachedService;
        if (svc != null && svc.isBinderAlive()) return svc;
        long now = SystemClock.uptimeMillis();
        if (now < nextRetryUptimeMs) return null;
        svc = OplusRateBridge.getSystemService(SERVICE_NAME);
        if (svc == null) {
            nextRetryUptimeMs = now + NULL_RETRY_MS;
        } else {
            nextRetryUptimeMs = 0L;
        }
        cachedService = svc;
        return svc;
    }

    private static int infoTx() {
        int c = txGetInfo;
        if (c < 0) {
            c = DEFAULT_TX_GET_INFO;
            try {
                Class<?> stub = Class.forName(IFACE_NAME + "$Stub");
                Field f = stub.getDeclaredField("TRANSACTION_getRefreshRateInfo");
                f.setAccessible(true);
                int resolved = f.getInt(null);
                if (resolved > 0) c = resolved;
            } catch (Throwable ignored) {}
            txGetInfo = c;
        }
        return c;
    }

    public static boolean isAvailable() {
        return getService() != null;
    }

    /**
     * Reads SurfaceFlinger's current render Hz from ColorOS VRR with zero string/regex allocations.
     * Returns -1f if unavailable, in cooldown, or unparseable.
     */
    public static float readRenderHz() {
        if (securityDenied) return -1f;
        long now = SystemClock.uptimeMillis();
        if (now < nextRetryUptimeMs) return -1f;
        IBinder svc = getService();
        if (svc == null) return -1f;

        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(IFACE_NAME);
            boolean ok = svc.transact(infoTx(), data, reply, 0);
            reply.readException();
            if (!ok) {
                recordFailure(now, null);
                return -1f;
            }
            float hz = parseMiddleFloat(reply.readString());
            if (hz > 0f) {
                consecutiveFailures = 0;
                return hz;
            }
            return -1f;
        } catch (SecurityException se) {
            securityDenied = true;
            cachedService = null;
            Log.w(TAG, "oplus_vrr_service denied by security policy", se);
            return -1f;
        } catch (Throwable t) {
            recordFailure(now, t);
            return -1f;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static void recordFailure(long now, Throwable t) {
        cachedService = null;
        int n = ++consecutiveFailures;
        if (n >= MAX_CONSECUTIVE_FAILURES) {
            nextRetryUptimeMs = now + FAILURE_COOLDOWN_MS;
            consecutiveFailures = 0;
            Log.w(TAG, "oplus_vrr_service cooling down 60s after repeated failures", t);
        }
    }

    /** Parses `<int>_<renderHz>_<modeHz>` inline with zero substring/regex allocations. */
    static float parseMiddleFloat(String raw) {
        if (raw == null) return -1f;
        int first = raw.indexOf('_');
        if (first < 0 || first + 1 >= raw.length()) return -1f;
        int second = raw.indexOf('_', first + 1);
        if (second <= first + 1) return -1f;

        long intPart = 0;
        long fracPart = 0;
        long fracDiv = 1;
        boolean inFrac = false;
        boolean hasDigit = false;
        for (int i = first + 1; i < second; i++) {
            char ch = raw.charAt(i);
            if (ch >= '0' && ch <= '9') {
                hasDigit = true;
                int d = ch - '0';
                if (!inFrac) {
                    intPart = intPart * 10 + d;
                    if (intPart > 10000L) return -1f;
                } else if (fracDiv < 1_000_000L) {
                    fracPart = fracPart * 10 + d;
                    fracDiv *= 10;
                }
            } else if (ch == '.' && !inFrac) {
                inFrac = true;
            } else {
                return -1f;
            }
        }
        if (!hasDigit) return -1f;
        float v = intPart + (fracPart / (float) fracDiv);
        return Float.isFinite(v) ? v : -1f;
    }
}
