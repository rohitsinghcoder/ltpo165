package com.ltpo165.app;

/** Rising-edge detection for the standard (non-Precision) high-render fallback. */
final class ParkedGpu {
    static final long GRACE_MS = 180L;
    private static final long BASELINE_MS = 80L;
    private boolean baselineDue, low;

    void reset(boolean afterIdle) {
        baselineDue = afterIdle;
        low = false;
    }

    boolean shouldRead(long sinceRelease) {
        return sinceRelease >= GRACE_MS || (baselineDue && sinceRelease >= BASELINE_MS);
    }

    boolean risingEdge(long sinceRelease, float load) {
        // One sample on an existing tick can arm the detector, never boost during the grace period.
        baselineDue = false;
        if (!(load >= 0f && load <= 1f)) {
            low = false;
        } else if (load < 0.03f) {
            low = true;
        } else if (low && load >= 0.14f && sinceRelease >= GRACE_MS) {
            low = false;
            return true;
        }
        return false;
    }
}
