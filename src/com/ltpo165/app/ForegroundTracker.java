package com.ltpo165.app;

import android.app.usage.UsageEvents.Event;

import java.util.Arrays;
import java.util.Objects;

/** Engine-thread state for overlapping UsageEvents windows. No daily usage estimates. */
final class ForegroundTracker {
    /** Hidden {@code UsageEvents.Event.ACTIVITY_DESTROYED} (value 24). */
    static final int EVENT_ACTIVITY_DESTROYED = 24;
    private static final long HISTORY_MS = 30_000L;
    private static final long OVERLAP_MS = 1_000L;
    private final Component[] components = new Component[64];
    final PaymentTracker payments = new PaymentTracker();
    private int count;
    private boolean overflow;
    private long start, end, elapsed;

    private static final class Component {
        String pkg, cls;
        long timestamp;
        boolean visible;
    }

    // Never replay events from before a lock, permission loss or wall clock change.
    void reset(long wallMs, long elapsedMs) {
        payments.clear();
        invalidate(wallMs);
        end = wallMs;
        elapsed = elapsedMs;
    }

    // A failed query can't prove a previously visible payment window has closed.
    void invalidate(long since) {
        Arrays.fill(components, 0, count, null);
        count = 0;
        overflow = false;
        start = since;
    }

    long beginQuery(long wallMs, long elapsedMs) {
        if (end != 0 && (wallMs < end || Math.abs((wallMs - end) - (elapsedMs - elapsed)) > OVERLAP_MS)) {
            reset(wallMs, elapsedMs);
        } else if (end == 0 || wallMs - end > HISTORY_MS) {
            invalidate(wallMs - HISTORY_MS);
        } else {
            start = Math.max(start, end - OVERLAP_MS);
        }
        end = wallMs;
        elapsed = elapsedMs;
        // Retain STOPPED tombstones only while their earlier resumes could be replayed.
        for (int i = count - 1; i >= 0; i--) {
            Component c = components[i];
            if (!c.visible && c.timestamp < start) {
                components[i] = components[--count];
                components[count] = null;
            }
        }
        return start;
    }

    void onEvent(int type, String pkg, String cls, long timestamp) {
        if (timestamp < start || timestamp >= end) return;
        if (type == Event.SCREEN_NON_INTERACTIVE || type == Event.KEYGUARD_SHOWN
                || type == Event.DEVICE_SHUTDOWN || type == Event.DEVICE_STARTUP) {
            payments.clear();
            invalidate(timestamp + 1);
            return;
        }
        // A PAUSED activity can still be visible under a dialog or in split screen.
        boolean isResumed = (type == Event.ACTIVITY_RESUMED);
        boolean isStopped = (type == Event.ACTIVITY_STOPPED || type == EVENT_ACTIVITY_DESTROYED);
        if (!isResumed && !isStopped) return;
        if (pkg == null || pkg.isEmpty()) return;
        payments.onEvent(type, pkg, cls, timestamp);
        if (overflow) return;
        int i = 0;
        while (i < count && !(pkg.equals(components[i].pkg) && Objects.equals(cls, components[i].cls))) i++;
        if (i == count) {
            if (count == components.length) {
                overflow = true; // No safe eviction of a potentially visible window.
                return;
            }
            Component component = new Component();
            component.pkg = pkg;
            component.cls = cls;
            components[count++] = component;
        }
        Component c = components[i];
        if (timestamp > c.timestamp || (timestamp == c.timestamp && isStopped)) {
            c.timestamp = timestamp;
            c.visible = isResumed;
        }
    }

    String currentPackage() {
        if (overflow) return "";
        String pkg = "";
        for (int i = 0; i < count; i++) {
            Component c = components[i];
            if (!c.visible) continue;
            if (!pkg.isEmpty() && !pkg.equals(c.pkg)) return ""; // Ambiguous multi-window focus.
            pkg = c.pkg;
        }
        return pkg;
    }
}
