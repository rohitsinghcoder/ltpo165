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
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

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
    static final byte[] KEY_EXCLUDING =
            "mLastUserActivityTime(excludingAttention)=".getBytes(StandardCharsets.US_ASCII);
    static final byte[] KEY_PLAIN =
            "mLastUserActivityTime=".getBytes(StandardCharsets.US_ASCII);
    static final byte[] KEY_DENIED =
            "Permission Denial".getBytes(StandardCharsets.US_ASCII);

    private static final long PERM_CACHE_TTL_MS = 60_000L;
    private static final long ERROR_COOLDOWN_MS = 30_000L;
    private static final int MAX_CONSECUTIVE_ERRORS = 5;
    private static final int READ_TIMEOUT_MS = 600;
    private static final long MAX_SAFE_LONG = 900_000_000_000_000_000L;

    private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);
    // Accessed only while IN_FLIGHT is held (single reader at a time)
    private static final byte[] IO_BUF = new byte[8192];
    private static final byte[] LINE_BUF = new byte[256];
    private static StructPollfd[] pollFds;

    private static volatile IBinder cachedPowerService;
    private static volatile boolean dumpDenied = false;
    private static volatile boolean cachedPermGranted = false;
    private static volatile long permCheckedAtMs = -1L;
    private static volatile long errorCooldownUntilMs = 0L;
    private static final AtomicInteger consecutiveErrors = new AtomicInteger(0);
    private static volatile long totalDumpCalls = 0L;

    private PowerActivityProbe() {}

    public static void invalidatePermissionCache() {
        permCheckedAtMs = -1L;
        dumpDenied = false;
        errorCooldownUntilMs = 0L;
        consecutiveErrors.set(0);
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
        if (granted && !wasGranted) {
            dumpDenied = false;
            errorCooldownUntilMs = 0L;
            consecutiveErrors.set(0);
        }
        return granted;
    }

    public static boolean isDumpDenied() {
        return dumpDenied;
    }

    public static boolean isConfigured(Context ctx) {
        return hasDumpPermission(ctx) && !dumpDenied;
    }

    public static boolean isWorking(Context ctx) {
        return hasDumpPermission(ctx)
                && !dumpDenied
                && SystemClock.uptimeMillis() >= errorCooldownUntilMs;
    }

    public static long getTotalDumpCalls() {
        return totalDumpCalls;
    }

    public static String getHealthSummary(Context ctx) {
        boolean perm = hasDumpPermission(ctx);
        if (!perm) return "no-perm";
        if (dumpDenied) return "denied";
        long rem = errorCooldownUntilMs - SystemClock.uptimeMillis();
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
     * or -1 if DUMP permission is unavailable, timed out, or unreadable.
     */
    public static long readLastUserActivityUptimeMs(Context ctx) {
        if (!isWorking(ctx)) return -1L;
        if (!IN_FLIGHT.compareAndSet(false, true)) return -1L;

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

            long bestExcluding = -1L;
            long bestPlain = -1L;
            boolean sawDenied = false;
            int lineLen = 0;
            boolean lineOverflow = false;
            int linesSeen = 0;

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
                if (remaining <= 0) {
                    recordError();
                    return bestExcluding > 0 ? bestExcluding : bestPlain;
                }
                int ready;
                try {
                    ready = Os.poll(fds, remaining);
                } catch (ErrnoException ee) {
                    if (ee.errno == OsConstants.EINTR) continue;
                    throw ee;
                }
                if (ready <= 0) {
                    recordError();
                    return bestExcluding > 0 ? bestExcluding : bestPlain;
                }
                int n;
                try {
                    n = Os.read(rfd, IO_BUF, 0, IO_BUF.length);
                } catch (ErrnoException ee) {
                    if (ee.errno == OsConstants.EINTR) continue;
                    throw ee;
                }
                if (n <= 0) break;

                for (int i = 0; i < n; i++) {
                    byte b = IO_BUF[i];
                    if (b == '\n' || b == '\r') {
                        if (lineLen > 0) {
                            linesSeen++;
                            if (!lineOverflow) {
                                if (linesSeen <= 3 && containsBytes(LINE_BUF, lineLen, KEY_DENIED)) {
                                    sawDenied = true;
                                }
                                long ex = extractPositiveLong(LINE_BUF, lineLen, KEY_EXCLUDING);
                                if (ex > bestExcluding) {
                                    bestExcluding = ex;
                                } else {
                                    long pl = extractPositiveLong(LINE_BUF, lineLen, KEY_PLAIN);
                                    if (pl > bestPlain) bestPlain = pl;
                                }
                            }
                        }
                        lineLen = 0;
                        lineOverflow = false;
                    } else if (lineLen < LINE_BUF.length) {
                        LINE_BUF[lineLen++] = b;
                    } else {
                        lineOverflow = true;
                    }
                }
            }
            if (lineLen > 0 && !lineOverflow) {
                linesSeen++;
                if (linesSeen <= 3 && containsBytes(LINE_BUF, lineLen, KEY_DENIED)) {
                    sawDenied = true;
                }
                long ex = extractPositiveLong(LINE_BUF, lineLen, KEY_EXCLUDING);
                if (ex > bestExcluding) bestExcluding = ex;
                else {
                    long pl = extractPositiveLong(LINE_BUF, lineLen, KEY_PLAIN);
                    if (pl > bestPlain) bestPlain = pl;
                }
            }

            if (sawDenied) {
                dumpDenied = true;
                Log.w(TAG, "power.dumpAsync() permission denied; using ColorOS VRR mode");
                return -1L;
            }

            long best = bestExcluding > 0 ? bestExcluding : bestPlain;
            if (best > 0) {
                consecutiveErrors.set(0);
                return best;
            }
            recordError();
            return -1L;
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

    private static void recordError() {
        if (consecutiveErrors.incrementAndGet() >= MAX_CONSECUTIVE_ERRORS) {
            errorCooldownUntilMs = SystemClock.uptimeMillis() + ERROR_COOLDOWN_MS;
            consecutiveErrors.set(0);
        }
    }

    private static void closeQuietly(ParcelFileDescriptor pfd) {
        if (pfd != null) {
            try { pfd.close(); } catch (Throwable ignored) {}
        }
    }

    static boolean containsBytes(byte[] buf, int len, byte[] needle) {
        int limit = len - needle.length;
        for (int i = 0; i <= limit; i++) {
            int j = 0;
            while (j < needle.length && buf[i + j] == needle[j]) j++;
            if (j == needle.length) return true;
        }
        return false;
    }

    static long extractPositiveLong(byte[] line, int len, byte[] key) {
        int limit = len - key.length;
        for (int i = 0; i <= limit; i++) {
            int j = 0;
            while (j < key.length && line[i + j] == key[j]) j++;
            if (j == key.length) {
                // Ensure key isn't a suffix of another identifier (e.g. NoChangeLights)
                if (i > 0) {
                    byte prev = line[i - 1];
                    if ((prev >= 'A' && prev <= 'Z') || (prev >= 'a' && prev <= 'z') || prev == '_') {
                        continue;
                    }
                }
                int p = i + key.length;
                while (p < len && line[p] == ' ') p++;
                long val = 0;
                boolean hasDigit = false;
                while (p < len) {
                    byte c = line[p];
                    if (c >= '0' && c <= '9') {
                        hasDigit = true;
                        if (val > MAX_SAFE_LONG) return -1L;
                        val = val * 10 + (c - '0');
                        p++;
                    } else {
                        break;
                    }
                }
                return (hasDigit && val > 0) ? val : -1L;
            }
        }
        return -1L;
    }
}
