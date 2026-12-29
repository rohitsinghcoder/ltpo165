package com.ltpo165.app;

import android.os.PowerManager;
import java.util.function.IntSupplier;

/** One interactive session. A listener supersedes the worker's cached fallback reading. */
final class ThermalGuard {
    private final IntSupplier readStatus;
    private volatile int reported = -1;
    private volatile int cached;
    private long nextReadMs;

    ThermalGuard(IntSupplier readStatus) { this.readStatus = readStatus; }

    int status() {
        int value = reported;
        return value >= 0 ? value : cached;
    }

    boolean blocked() { return status() >= PowerManager.THERMAL_STATUS_SEVERE; }

    // Main thread. Ignore changes within the same side of the cutoff.
    boolean report(int value) {
        if (value < 0) return false;
        boolean before = blocked();
        reported = value;
        return before != blocked();
    }

    // Engine worker only. No IPC after the first listener callback.
    boolean check(long nowMs) {
        if (reported < 0 && nowMs >= nextReadMs) {
            nextReadMs = nowMs + 2_000L;
            try { cached = readStatus.getAsInt(); }
            catch (RuntimeException ignored) { /* keep last known status */ }
        }
        return blocked();
    }

    long delayWhileBlocked(boolean indicator, long watchMs) {
        if (indicator) return watchMs;
        return reported >= 0 ? 0L : 2_500L;
    }
}
