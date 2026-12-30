package com.ltpo165.app;

import android.app.usage.UsageEvents;

import java.util.HashMap;
import java.util.Map;

/**
 * Idempotent tracker for visible payment/banking activities across overlapping `UsageEvents` windows.
 *
 * Handles ColorOS split-screen / Flexible Window and translucent OTP/biometric dialogs where a
 * non-payment package fires `ACTIVITY_RESUMED` while the banking activity has not yet fired
 * `ACTIVITY_STOPPED`. Because each component tracks max(`resumedTs`) vs max(`stoppedTs`),
 * replaying events inside a 1-second overlap window is strictly idempotent.
 */
final class PaymentTracker {
    private static final int MAX_ENTRIES = 64;
    private final Map<String, Long> resumedTs = new HashMap<>();
    private final Map<String, Long> stoppedTs = new HashMap<>();
    private boolean overflow;

    // A paused activity can remain on screen under a dialog or in split screen.
    void onEvent(int type, String pkg, String cls, long wallTs) {
        if (type == UsageEvents.Event.ACTIVITY_RESUMED) onResumed(pkg, cls, wallTs);
        else if (type == UsageEvents.Event.ACTIVITY_STOPPED
                || type == ForegroundTracker.EVENT_ACTIVITY_DESTROYED) {
            onStopped(pkg, cls, wallTs);
        }
    }

    synchronized void onResumed(String pkg, String cls, long wallTs) {
        if (overflow || !Prefs.isPaymentComponent(pkg, cls)) return;
        String key = componentKey(pkg, cls);
        Long stop = stoppedTs.get(key);
        if (stop != null && wallTs <= stop) return;
        Long prev = resumedTs.get(key);
        if (prev == null || wallTs > prev) {
            resumedTs.put(key, wallTs);
        }
        pruneIfNeeded();
    }

    synchronized void onStopped(String pkg, String cls, long wallTs) {
        if (overflow || !Prefs.isPaymentComponent(pkg, cls)) return;
        String key = componentKey(pkg, cls);
        Long prev = stoppedTs.get(key);
        if (prev == null || wallTs > prev) {
            stoppedTs.put(key, wallTs);
        }
        Long res = resumedTs.get(key);
        if (res != null && wallTs >= res) {
            resumedTs.remove(key);
        }
        pruneIfNeeded();
    }

    synchronized boolean hasActivePaymentActivity() {
        return overflow || !resumedTs.isEmpty();
    }

    synchronized int activeCount() {
        return resumedTs.size();
    }

    synchronized void clear() {
        overflow = false;
        resumedTs.clear();
        stoppedTs.clear();
    }

    private static String componentKey(String pkg, String cls) {
        return (cls != null && !cls.isEmpty()) ? (pkg + "/" + cls) : pkg;
    }

    private void pruneIfNeeded() {
        if (stoppedTs.size() > MAX_ENTRIES) stoppedTs.clear();
        // Losing a possibly visible payment window must never re-enable the pill.
        // Freeze the bounded snapshot until the next session reset.
        if (resumedTs.size() > MAX_ENTRIES) overflow = true;
    }
}
