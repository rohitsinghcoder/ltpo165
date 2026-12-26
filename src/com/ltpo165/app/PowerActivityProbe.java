package com.ltpo165.app;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.util.Log;

import java.io.FileDescriptor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Zero-Accessibility, zero-Overlay, zero-allocation reader for PowerManagerService's
 * kernel-driven `mLastUserActivityTime(excludingAttention)=<uptimeMillis>` via `IBinder.dumpAsync`.
 *
 * Optimizations & safety:
 * - Uses `IBinder.dumpAsync()` (one-way IPC) + `Os.poll()` + `Os.read()` (retrying `EINTR`)
 *   with a 600 ms timeout: zero helper threads, zero `FileInputStream`/`CloseGuard` allocations,
 *   zero `StructPollfd` per-call allocations, zero deadlock possibility.
 * - Scans raw ASCII bytes in a reusable 8 KB buffer (zero String/BufferedReader GC).
 * - Prefers `mLastUserActivityTime(excludingAttention)=` over `mLastUserActivityTime=` (ignoring
 *   `NoChangeLights` and zero entries from inactive PowerGroups).
 * - Caches `DUMP` permission check with a 60 s TTL and preserves `dumpDenied` latch cleanly.
 */
public final class PowerActivityProbe {
    private static final String TAG = "LTPO165";
    private static final String[] EMPTY_ARGS = new String[0];
    static final byte[] KEY_EXCLUDING = PowerDumpParser.KEY_EXCLUDING;
    static final byte[] KEY_PLAIN = PowerDumpParser.KEY_PLAIN;
    static final byte[] KEY_DENIED = PowerDumpParser.KEY_DENIED;

    private static final long PERM_CACHE_TTL_MS = 60_000L;
    private static final int READ_TIMEOUT_MS = 600;

    private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);
    // Accessed only while IN_FLIGHT is held (single reader at a time)
    private static final byte[] IO_BUF = new byte[8192];
    private static final PowerDumpParser PARSER = new PowerDumpParser();
    private static final PowerProbeHealth HEALTH = new PowerProbeHealth();
    private static StructPollfd[] pollFds;

    private static volatile IBinder cachedPowerService;
    private static volatile boolean cachedPermGranted = false;
    private static volatile long permCheckedAtMs = -1L;
    private static volatile long totalDumpCalls = 0L;

    private PowerActivityProbe() {}

    public static void invalidatePermissionCache() {
        permCheckedAtMs = -1L;
        HEALTH.reset();
    }

    public static boolean hasDumpPermission(Context ctx) {
        long now = SystemClock.uptimeMillis();
        if (permCheckedAtMs >= 0L && (now - permCheckedAtMs) < PERM_CACHE_TTL_MS) {
            return cachedPermGranted;
        }
        boolean wasGranted = cachedPermGranted;
        boolean granted = ctx.checkSelfPermission("android.permission.DUMP")
                == PackageManager.PERMISSION_GRANTED;
        cachedPermGranted = granted;
        permCheckedAtMs = now;
        if (granted && !wasGranted) HEALTH.reset();
        return granted;
    }

    public static boolean isDumpDenied() {
        return HEALTH.denied();
    }

    public static boolean isConfigured(Context ctx) {
        return hasDumpPermission(ctx) && !HEALTH.denied();
    }

    public static boolean isWorking(Context ctx) {
        return hasDumpPermission(ctx)
                && HEALTH.working(SystemClock.uptimeMillis());
    }

    public static long getTotalDumpCalls() {
        return totalDumpCalls;
    }

    public static String getHealthSummary(Context ctx) {
        boolean perm = hasDumpPermission(ctx);
        if (!perm) return "no-perm";
        if (HEALTH.denied()) return "denied";
        long rem = HEALTH.cooldownRemaining(SystemClock.uptimeMillis());
        if (rem > 0L) return "cooldown(" + rem + "ms) calls=" + totalDumpCalls;
        return "ok calls=" + totalDumpCalls;
    }

    private static IBinder getPowerService() {
        IBinder svc = cachedPowerService;
        if (svc != null && svc.isBinderAlive()) return svc;
        svc = OplusRateBridge.getSystemService("power");
        cachedPowerService = svc;
        return svc;
    }

    /**
     * Returns SystemClock.uptimeMillis() of the last real user touch/drag/key event,
     * or -1 when unavailable. A timeout can preserve complete lines only.
     */
    public static long readLastUserActivityUptimeMs(Context ctx) {
        if (!isWorking(ctx)) return -1L;
        if (!IN_FLIGHT.compareAndSet(false, true)) return -1L;
        PARSER.reset();

        ParcelFileDescriptor readEnd = null;
        ParcelFileDescriptor writeEnd = null;
        try {
            IBinder svc = getPowerService();
            if (svc == null) {
                recordError();
                return -1L;
            }

            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            readEnd = pipe[0];
            writeEnd = pipe[1];
            totalDumpCalls++;

            try {
                svc.dumpAsync(writeEnd.getFileDescriptor(), EMPTY_ARGS);
            } catch (Throwable t) {
                cachedPowerService = null;
                recordError();
                Log.w(TAG, "power.dumpAsync() failed: " + t.getMessage());
                return -1L;
            } finally {
                // Close local write end immediately so readEnd receives clean EOF once system_server finishes.
                closeQuietly(writeEnd);
                writeEnd = null;
            }

            FileDescriptor rfd = readEnd.getFileDescriptor();
            StructPollfd[] fds = pollFds;
            if (fds == null) {
                fds = new StructPollfd[]{ new StructPollfd() };
                pollFds = fds;
            }
            fds[0].fd = rfd;
            fds[0].events = (short) OsConstants.POLLIN;
            fds[0].revents = 0;

            long deadline = SystemClock.uptimeMillis() + READ_TIMEOUT_MS;
            while (true) {
                int remaining = (int) (deadline - SystemClock.uptimeMillis());
                if (remaining <= 0) return finishRead(true);
                int ready;
                try {
                    ready = Os.poll(fds, remaining);
                } catch (ErrnoException ee) {
                    if (ee.errno == OsConstants.EINTR) continue;
                    throw ee;
                }
                if (ready <= 0) return finishRead(true);
                int n;
                try {
                    n = Os.read(rfd, IO_BUF, 0, IO_BUF.length);
                } catch (ErrnoException ee) {
                    if (ee.errno == OsConstants.EINTR) continue;
                    throw ee;
                }
                if (n <= 0) break;
                PARSER.feed(IO_BUF, n);
            }
            return finishRead(false);
        } catch (Throwable t) {
            recordError();
            Log.w(TAG, "readLastUserActivityUptimeMs failed", t);
            return -1L;
        } finally {
            if (pollFds != null) pollFds[0].fd = null;
            closeQuietly(writeEnd);
            closeQuietly(readEnd);
            IN_FLIGHT.set(false);
        }
    }

    private static long finishRead(boolean timedOut) {
        PARSER.finish(timedOut);
        if (PARSER.denied()) {
            HEALTH.recordDenied();
            Log.w(TAG, "power.dumpAsync() permission denied; using ColorOS VRR mode");
            return -1L;
        }
        long value = PARSER.valueAt(SystemClock.uptimeMillis());
        if (value > 0) {
            if (timedOut) recordError();
            else HEALTH.recordSuccess();
            return value;
        }
        recordError();
        return -1L;
    }

    private static void recordError() {
        HEALTH.recordError(SystemClock.uptimeMillis());
    }

    private static void closeQuietly(ParcelFileDescriptor pfd) {
        if (pfd != null) {
            try { pfd.close(); } catch (Throwable ignored) {}
        }
    }

    static boolean containsBytes(byte[] buf, int len, byte[] needle) {
        return PowerDumpParser.containsBytes(buf, len, needle);
    }

    static long extractPositiveLong(byte[] line, int len, byte[] key) {
        return PowerDumpParser.extractPositiveLong(line, len, key);
    }
}
