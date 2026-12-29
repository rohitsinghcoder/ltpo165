package com.ltpo165.app;

import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Zero-permission bridge to ColorOS `oplus_vrr_service` (com.oplus.vrr.IOPlusRefreshRate).
 *
 * `getRefreshRateInfo()` (tx 69 on OnePlus 15 ColorOS 17) returns `"<reason>_<renderHz>_<modeHz>"`,
 * e.g. `"21_60.000000_120.000008"` during a possible idle period
 * and `"21_120.000000_120.000008"` after a possible wake.
 *
 * Features:
 * - Zero Accessibility, zero Overlay, zero DUMP required (~0.3 ms binder call).
 * - Zero-allocation inline ASCII snapshot parser (`reason`, `renderHz`, `modeHz`).
 * - Cooldown circuit-breaker (recovers cleanly after early boot or system_server restarts;
 *   trips even on format drift and never spin-loops).
 */
public final class OplusVrrBridge {
    private static final String TAG = "LTPO165";
    private static final String SERVICE_NAME = "oplus_vrr_service";
    private static final String IFACE_NAME = "com.oplus.vrr.IOPlusRefreshRate";
    private static final int DEFAULT_TX_GET_INFO = 69;

    private static final long NULL_RETRY_MS = 10_000L;
    private static final long FAILURE_COOLDOWN_MS = 60_000L;
    private static final int MAX_CONSECUTIVE_FAILURES = 5;

    /** Reusable zero-allocation output container filled in-place by {@link #readSnapshot(Snapshot)}. */
    public static final class Snapshot {
        public int reason = -1;
        public float renderHz = -1f;
        public float modeHz = -1f;

        public void reset() {
            reason = -1;
            renderHz = -1f;
            modeHz = -1f;
        }
    }

    private static volatile IBinder cachedService;
    private static volatile int txGetInfo = -1;
    private static volatile long nextRetryUptimeMs = 0L;
    private static final AtomicInteger consecutiveFailures = new AtomicInteger(0);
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

    public static String getHealthSummary() {
        if (securityDenied) return "denied";
        long rem = nextRetryUptimeMs - SystemClock.uptimeMillis();
        if (rem > 0L) return "cooldown(" + rem + "ms)";
        return (cachedService != null && cachedService.isBinderAlive()) ? "ok" : "unbound";
    }

    /**
     * Parses the Binder reply into {@code out} without allocating temporary fields.
     * Requires a nonnegative reason and two positive rates.
     */
    public static boolean readSnapshot(Snapshot out) {
        if (out == null) return false;
        out.reset();
        if (securityDenied) return false;
        long now = SystemClock.uptimeMillis();
        if (now < nextRetryUptimeMs) return false;
        IBinder svc = getService();
        if (svc == null) return false;

        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(IFACE_NAME);
            boolean ok = svc.transact(infoTx(), data, reply, 0);
            if (!ok || reply.dataAvail() < Integer.BYTES) {
                recordFailure(now, null);
                return false;
            }
            reply.readException();
            if (reply.dataAvail() >= Integer.BYTES && parseSnapshot(reply.readString(), out)) {
                consecutiveFailures.set(0);
                return true;
            }
            recordFailure(now, null);
            return false;
        } catch (SecurityException se) {
            securityDenied = true;
            cachedService = null;
            Log.w(TAG, "oplus_vrr_service denied by security policy", se);
            return false;
        } catch (Throwable t) {
            recordFailure(now, t);
            return false;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    /** Convenience wrapper returning render Hz or -1f. */
    public static float readRenderHz() {
        Snapshot s = new Snapshot();
        return readSnapshot(s) ? s.renderHz : -1f;
    }

    private static void recordFailure(long now, Throwable t) {
        cachedService = null;
        if (consecutiveFailures.incrementAndGet() >= MAX_CONSECUTIVE_FAILURES) {
            nextRetryUptimeMs = now + FAILURE_COOLDOWN_MS;
            consecutiveFailures.set(0);
            Log.w(TAG, "oplus_vrr_service cooling down 60s after repeated failures", t);
        }
    }

    /** Parses `<reason>_<renderHz>_<modeHz>` inline with zero substring/regex allocations. */
    static boolean parseSnapshot(String raw, Snapshot out) {
        if (out == null) return false;
        if (parseRates(raw, out) > 0f) return true;
        out.reset();
        return false;
    }

    /** Returns the render rate only for a complete, valid snapshot. */
    static float parseMiddleFloat(String raw) {
        return parseRates(raw, null);
    }

    private static float parseRates(String raw, Snapshot out) {
        if (raw == null) return -1f;
        int len = raw.length();
        int first = raw.indexOf('_');
        if (first <= 0 || first + 1 >= len) return -1f;
        int second = raw.indexOf('_', first + 1);
        if (second <= first + 1) return -1f;

        int reason = parseIntRange(raw, 0, first);
        if (reason < 0) return -1f;
        float renderHz = parseFloatRange(raw, first + 1, second);
        if (renderHz <= 0f) return -1f;
        // Allow optional vendor fields after the mode rate.
        int third = raw.indexOf('_', second + 1);
        float modeHz = parseFloatRange(raw, second + 1, third < 0 ? len : third);
        if (modeHz <= 0f) return -1f;

        if (out != null) {
            out.reason = reason;
            out.renderHz = renderHz;
            out.modeHz = modeHz;
        }
        return renderHz;
    }

    private static int parseIntRange(String s, int start, int end) {
        int val = 0;
        boolean hasDigit = false;
        for (int i = start; i < end; i++) {
            char ch = s.charAt(i);
            if (ch >= '0' && ch <= '9') {
                hasDigit = true;
                val = val * 10 + (ch - '0');
                if (val > 100_000) return -1;
            } else {
                return -1;
            }
        }
        return hasDigit ? val : -1;
    }

    private static float parseFloatRange(String s, int start, int end) {
        long intPart = 0;
        long fracPart = 0;
        long fracDiv = 1;
        boolean inFrac = false;
        boolean hasDigit = false;
        for (int i = start; i < end; i++) {
            char ch = s.charAt(i);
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
