package com.ltpo165.app;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.util.Log;

import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Zero-Accessibility, zero-Overlay, zero-String-allocation reader for PowerManagerService's
 * kernel-driven `mLastUserActivityTime(excludingAttention)=<uptimeMillis>` via `IBinder.dumpAsync`.
 *
 * Optimizations & safety:
 * - Uses `IBinder.dumpAsync()` (one-way IPC) + `Os.poll()` with a hard 300 ms timeout:
 *   zero helper threads, zero deadlock possibility, clean FD closing in `finally`.
 * - Scans raw ASCII bytes in a reusable 4 KB buffer (zero BufferedReader/InputStreamReader/String GC).
 * - Prefers `mLastUserActivityTime(excludingAttention)=` over `mLastUserActivityTime=` (ignoring
 *   `NoChangeLights` and zero entries from inactive PowerGroups).
 * - Caches `DUMP` permission check with a 60 s TTL and backs off automatically on repeated errors.
 */
public final class PowerActivityProbe {
    private static final String TAG = "LTPO165";
    private static final String[] EMPTY_ARGS = new String[0];
    private static final byte[] KEY_EXCLUDING =
            "mLastUserActivityTime(excludingAttention)=".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] KEY_PLAIN =
            "mLastUserActivityTime=".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] KEY_DENIED =
            "Permission Denial".getBytes(StandardCharsets.US_ASCII);

    private static final long PERM_CACHE_TTL_MS = 60_000L;
    private static final long ERROR_COOLDOWN_MS = 30_000L;
    private static final int MAX_CONSECUTIVE_ERRORS = 5;
    private static final int READ_TIMEOUT_MS = 300;

    private static final AtomicBoolean IN_FLIGHT = new AtomicBoolean(false);
    // Accessed only while IN_FLIGHT is held (single reader at a time)
    private static final byte[] IO_BUF = new byte[4096];
    private static final byte[] LINE_BUF = new byte[256];

    private static volatile IBinder cachedPowerService;
    private static volatile boolean dumpDenied = false;
    private static volatile boolean cachedPermGranted = false;
    private static volatile long permCheckedAtMs = -1L;
    private static volatile long errorCooldownUntilMs = 0L;
    private static volatile int consecutiveErrors = 0;

    private PowerActivityProbe() {}

    public static void invalidatePermissionCache() {
        permCheckedAtMs = -1L;
        dumpDenied = false;
        errorCooldownUntilMs = 0L;
        consecutiveErrors = 0;
    }

    public static boolean hasDumpPermission(Context ctx) {
        long now = SystemClock.uptimeMillis();
        if (permCheckedAtMs >= 0L && (now - permCheckedAtMs) < PERM_CACHE_TTL_MS) {
            return cachedPermGranted;
        }
        boolean granted = ctx.checkSelfPermission("android.permission.DUMP")
                == PackageManager.PERMISSION_GRANTED;
        cachedPermGranted = granted;
        permCheckedAtMs = now;
        if (granted) dumpDenied = false;
        return granted;
    }

    public static boolean isWorking(Context ctx) {
        return hasDumpPermission(ctx)
                && !dumpDenied
                && SystemClock.uptimeMillis() >= errorCooldownUntilMs;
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
            boolean checkedFirstBytes = false;

            FileDescriptor rfd = readEnd.getFileDescriptor();
            StructPollfd[] fds = new StructPollfd[]{ new StructPollfd() };
            fds[0].fd = rfd;
            fds[0].events = (short) OsConstants.POLLIN;

            long deadline = SystemClock.uptimeMillis() + READ_TIMEOUT_MS;
            FileInputStream fis = new FileInputStream(rfd);
            while (true) {
                int remaining = (int) (deadline - SystemClock.uptimeMillis());
                if (remaining <= 0) {
                    recordError();
                    return bestExcluding > 0 ? bestExcluding : bestPlain;
                }
                int ready = Os.poll(fds, remaining);
                if (ready <= 0) {
                    recordError();
                    return bestExcluding > 0 ? bestExcluding : bestPlain;
                }
                int n = fis.read(IO_BUF);
                if (n <= 0) break;

                if (!checkedFirstBytes) {
                    checkedFirstBytes = true;
                    if (containsBytes(IO_BUF, n, KEY_DENIED)) {
                        sawDenied = true;
                    }
                }

                for (int i = 0; i < n; i++) {
                    byte b = IO_BUF[i];
                    if (b == '\n' || b == '\r') {
                        if (lineLen > 0 && !lineOverflow) {
                            long ex = extractPositiveLong(LINE_BUF, lineLen, KEY_EXCLUDING);
                            if (ex > bestExcluding) {
                                bestExcluding = ex;
                            } else {
                                long pl = extractPositiveLong(LINE_BUF, lineLen, KEY_PLAIN);
                                if (pl > bestPlain) bestPlain = pl;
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
                consecutiveErrors = 0;
                return best;
            }
            recordError();
            return -1L;
        } catch (Throwable t) {
            recordError();
            Log.w(TAG, "readLastUserActivityUptimeMs failed", t);
            return -1L;
        } finally {
            closeQuietly(writeEnd);
            closeQuietly(readEnd);
            IN_FLIGHT.set(false);
        }
    }

    private static void recordError() {
        if (++consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
            errorCooldownUntilMs = SystemClock.uptimeMillis() + ERROR_COOLDOWN_MS;
            consecutiveErrors = 0;
        }
    }

    private static void closeQuietly(ParcelFileDescriptor pfd) {
        if (pfd != null) {
            try { pfd.close(); } catch (Throwable ignored) {}
        }
    }

    private static boolean containsBytes(byte[] buf, int len, byte[] needle) {
        int limit = len - needle.length;
        for (int i = 0; i <= limit; i++) {
            int j = 0;
            while (j < needle.length && buf[i + j] == needle[j]) j++;
            if (j == needle.length) return true;
        }
        return false;
    }

    private static long extractPositiveLong(byte[] line, int len, byte[] key) {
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
