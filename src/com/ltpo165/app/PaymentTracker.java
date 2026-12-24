package com.ltpo165.app;

import android.app.usage.UsageEvents;

import java.util.HashMap;
import java.util.Iterator;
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

    // A paused activity can remain on screen under a dialog or in split screen.
    void onEvent(int type, String pkg, String cls, long wallTs) {
        if (type == UsageEvents.Event.ACTIVITY_RESUMED) onResumed(pkg, cls, wallTs);
        else if (type == UsageEvents.Event.ACTIVITY_STOPPED) onStopped(pkg, cls, wallTs);
    }

    synchronized void onResumed(String pkg, String cls, long wallTs) {
        if (!Prefs.isPaymentPackage(pkg)) return;
        String key = componentKey(pkg, cls);
        Long prev = resumedTs.get(key);
        if (prev == null || wallTs > prev) {
            resumedTs.put(key, wallTs);
        }
        pruneIfNeeded();
    }

    synchronized void onStopped(String pkg, String cls, long wallTs) {
        if (!Prefs.isPaymentPackage(pkg)) return;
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
        if (resumedTs.isEmpty()) return false;
        Iterator<Map.Entry<String, Long>> it = resumedTs.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> e = it.next();
            Long stop = stoppedTs.get(e.getKey());
            if (stop != null && stop >= e.getValue()) {
                it.remove();
            } else {
                return true;
            }
        }
        return false;
    }

    synchronized int activeCount() {
        int count = 0;
        for (Map.Entry<String, Long> e : resumedTs.entrySet()) {
            Long stop = stoppedTs.get(e.getKey());
            if (stop == null || stop < e.getValue()) count++;
        }
        return count;
    }

    synchronized void clear() {
        resumedTs.clear();
        stoppedTs.clear();
    }

    private static String componentKey(String pkg, String cls) {
        return (cls != null && !cls.isEmpty()) ? (pkg + "/" + cls) : pkg;
    }

    private void pruneIfNeeded() {
        if (stoppedTs.size() > MAX_ENTRIES) stoppedTs.clear();
        if (resumedTs.size() > MAX_ENTRIES) resumedTs.clear();
    }
}
