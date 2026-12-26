package com.ltpo165.app;

/** Small synchronized state machine for denial, timeout cooldown, and recovery. */
final class PowerProbeHealth {
    static final int MAX_CONSECUTIVE_ERRORS = 5;
    static final long ERROR_COOLDOWN_MS = 30_000L;

    private boolean denied;
    private int errors;
    private long cooldownUntilMs;

    synchronized void reset() {
        denied = false;
        errors = 0;
        cooldownUntilMs = 0;
    }

    synchronized void recordDenied() {
        denied = true;
    }

    synchronized void recordError(long nowMs) {
        if (++errors >= MAX_CONSECUTIVE_ERRORS) {
            cooldownUntilMs = safeAdd(nowMs, ERROR_COOLDOWN_MS);
            errors = 0;
        }
    }

    synchronized void recordSuccess() {
        errors = 0;
    }

    synchronized boolean denied() {
        return denied;
    }

    synchronized boolean working(long nowMs) {
        return !denied && nowMs >= cooldownUntilMs;
    }

    synchronized long cooldownRemaining(long nowMs) {
        return Math.max(0, cooldownUntilMs - nowMs);
    }

    private static long safeAdd(long value, long delta) {
        return value > Long.MAX_VALUE - delta ? Long.MAX_VALUE : value + delta;
    }
}
