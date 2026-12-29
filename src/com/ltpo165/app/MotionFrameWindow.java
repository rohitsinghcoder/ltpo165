package com.ltpo165.app;

/** Attributes rendered frames to bounded scroll bursts using the frame clock. */
final class MotionFrameWindow {
    static final long FRAME_LEAD_NS = 32_000_000L;
    static final long AFTER_SCROLL_NS = 125_000_000L;
    private static final int HISTORY = 8;

    private final long[] starts = new long[HISTORY];
    private final long[] ends = new long[HISTORY];
    private int newest = -1;
    private int count;
    private long lastScrollNs;

    void scroll(long nowNs) {
        if (nowNs <= 0 || (lastScrollNs != 0 && nowNs < lastScrollNs)) return;
        long end = safeAdd(nowNs, AFTER_SCROLL_NS);
        if (count != 0 && nowNs <= ends[newest]) {
            ends[newest] = Math.max(ends[newest], end);
        } else {
            newest = (newest + 1) % HISTORY;
            starts[newest] = Math.max(0, nowNs - FRAME_LEAD_NS);
            ends[newest] = end;
            if (count < HISTORY) count++;
        }
        lastScrollNs = nowNs;
    }

    boolean contains(long intendedVsyncNs) {
        if (intendedVsyncNs <= 0) return false;
        for (int age = 0; age < count; age++) {
            int slot = (newest - age + HISTORY) % HISTORY;
            if (intendedVsyncNs >= starts[slot] && intendedVsyncNs <= ends[slot]) return true;
        }
        return false;
    }

    void clear() {
        newest = -1;
        count = 0;
        lastScrollNs = 0;
    }

    private static long safeAdd(long value, long delta) {
        return value > Long.MAX_VALUE - delta ? Long.MAX_VALUE : value + delta;
    }
}
