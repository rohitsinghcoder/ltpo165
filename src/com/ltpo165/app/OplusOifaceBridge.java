package com.ltpo165.app;

import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Optional zero-permission bridge to ColorOS `oplusoiface` for GPU load readings (tx 863).
 * Uses cooldown retry instead of a permanent unavailable latch so early-boot races self-heal.
 */
public final class OplusOifaceBridge {
    private static final String SERVICE_NAME = "oplusoiface";
    private static final String IFACE_NAME = "com.oplus.oiface.IOIfaceService";
    private static final int TX_GET_GPU_LOAD = 863;

    private static final long NULL_RETRY_MS = 10_000L;
    private static final long FAILURE_COOLDOWN_MS = 60_000L;
    private static final int MAX_CONSECUTIVE_FAILURES = 5;

    private static volatile IBinder cachedService;
    private static volatile long nextRetryUptimeMs = 0L;
    private static final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private static volatile boolean securityDenied = false;

    private OplusOifaceBridge() {}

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

    public static String getHealthSummary() {
        if (securityDenied) return "denied";
        long rem = nextRetryUptimeMs - SystemClock.uptimeMillis();
        if (rem > 0L) return "cooldown(" + rem + "ms)";
        return (cachedService != null && cachedService.isBinderAlive()) ? "ok" : "unbound";
    }

    /** Returns normalized GPU load [0..1], or -1f if unavailable. */
    public static float readGpuLoad() {
        if (securityDenied) return -1f;
        long now = SystemClock.uptimeMillis();
        if (now < nextRetryUptimeMs) return -1f;
        IBinder svc = getService();
        if (svc == null) return -1f;

        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(IFACE_NAME);
            if (!svc.transact(TX_GET_GPU_LOAD, data, reply, 0) || reply.dataAvail() < Integer.BYTES) {
                recordFailure(now);
                return -1f;
            }
            reply.readException();
            // A missing float must never count as an idle GPU sample.
            float load = reply.dataAvail() >= Float.BYTES ? reply.readFloat() : -1f;
            if (isValidGpuLoad(load)) {
                consecutiveFailures.set(0);
                return load;
            }
            recordFailure(now);
            return -1f;
        } catch (SecurityException se) {
            securityDenied = true;
            cachedService = null;
            return -1f;
        } catch (Throwable t) {
            recordFailure(now);
            return -1f;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    static boolean isValidGpuLoad(float load) {
        // Engine thresholds use a fraction. Reject unknown units instead of rescaling.
        return load >= 0f && load <= 1f;
    }

    private static void recordFailure(long now) {
        cachedService = null;
        if (consecutiveFailures.incrementAndGet() >= MAX_CONSECUTIVE_FAILURES) {
            nextRetryUptimeMs = now + FAILURE_COOLDOWN_MS;
            consecutiveFailures.set(0);
        }
    }
}
