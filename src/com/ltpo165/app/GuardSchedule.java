package com.ltpo165.app;

/** Pure scheduling gates for screen, master, power-save and dim-guard transitions. */
final class GuardSchedule {
    private GuardSchedule() {}

    interface Queue {
        void cancel();
        void post(long delayMs);
    }

    static void replace(Queue queue, long delayMs, boolean destroyed, boolean screenOn,
                        boolean powerSaveMode, boolean enabled) {
        queue.cancel();
        long delay = nextDelay(delayMs, destroyed, screenOn, powerSaveMode, enabled);
        if (delay > 0) queue.post(delay);
    }

    static long nextDelay(long requestedMs, boolean destroyed, boolean screenOn,
                          boolean powerSaveMode, boolean enabled) {
        if (requestedMs <= 0L || destroyed || !screenOn || powerSaveMode || !enabled) return 0L;
        return requestedMs;
    }

    static long limit(long requestedMs, boolean blocked, boolean showPill, long pillWatchMs) {
        if (requestedMs <= 0L) return 0L;
        return blocked ? watchDelay(showPill, pillWatchMs) : requestedMs;
    }

    static long watchDelay(boolean showPill, long pillWatchMs) {
        return showPill && pillWatchMs > 0L ? pillWatchMs : 0L;
    }
}
