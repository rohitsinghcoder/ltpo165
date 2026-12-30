package com.ltpo165.app;

public final class DisplayGuardTests {
    private static int passed;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        passed++;
    }

    // Fixed 120 Hz render hint, no push callback, standard mode, 40 ms engine ticks.
    private static void replay(int rise, int expected, int readCount) {
        ParkedGpu detector = new ParkedGpu();
        detector.reset(true);
        int reads = 0, wake = -1;
        for (int t = 40; t <= 1000; t += 40) {
            if (!detector.shouldRead(t)) continue;
            reads++;
            if (detector.risingEdge(t, t >= rise ? 0.20f : 0.01f)) {
                wake = t;
                break;
            }
        }
        check(wake == expected, "unexpected wake at " + wake + " ms for rise " + rise);
        check(reads == readCount, "unexpected GPU read count " + reads);
    }

    public static void main(String[] args) {
        BrightnessScale scale = new BrightnessScale(255);
        check(scale.observe(72) == 255 && BrightnessScale.dim(72, 255, 50) == 0, "app units");
        check(BrightnessScale.dim(49, 255, 50) == 1, "dim below threshold");
        check(BrightnessScale.dim(50, 255, 50) == 0, "threshold is exclusive");
        check(BrightnessScale.dim(-1, 255, 50) == -1, "unknown reading");
        check(new BrightnessScale(0).maximum() == 4095, "fallback ceiling");
        check(scale.observe(255) == 255 && scale.observe(256) == 4095, "first promotion");
        check(scale.observe(-1) == 4095 && scale.observe(72) == 4095, "no demotion");
        check(BrightnessScale.cutoff(4095, 50) == 803, "scaled cutoff");
        check(BrightnessScale.dim(802, 4095, 50) == 1 && BrightnessScale.dim(803, 4095, 50) == 0,
                "same classification on either side of scaled cutoff");
        check(scale.observe(4096) == 8191 && scale.observe(8192) == 8192, "larger vendor scales");
        check(BrightnessScale.cutoff(Integer.MAX_VALUE, 255) == Integer.MAX_VALUE, "overflow-safe");
        check(new BrightnessScale(1023).observe(1000) == 1023, "custom vendor maximum");

        replay(100, 200, 2);
        replay(220, 240, 3);
        replay(300, 320, 5);
        replay(1001, -1, 22); // stationary for 1 s
        replay(0, -1, 22);    // already high, no rising edge
        ParkedGpu gpu = new ParkedGpu();
        gpu.reset(false);
        check(!gpu.shouldRead(100), "no early sample on a guard transition");
        gpu.reset(true);
        check(!gpu.shouldRead(79) && gpu.shouldRead(80), "baseline window");
        check(!gpu.risingEdge(80, 0.01f) && !gpu.shouldRead(120), "at most one early sample");
        check(!gpu.risingEdge(179, 0.8f), "no early boost");
        check(gpu.risingEdge(180, 0.14f) && !gpu.risingEdge(220, 0.2f), "edge is consumed");
        gpu.risingEdge(260, 0f);
        gpu.reset(false);
        check(!gpu.risingEdge(300, 1f), "stale low after reset");
        gpu.risingEdge(340, 0f);
        check(!gpu.risingEdge(380, -1f) && !gpu.risingEdge(420, 1f), "invalid sample breaks edge");

        int[] calls = {0};
        ThermalGuard guard = new ThermalGuard(() -> {
            if (++calls[0] == 1) return android.os.PowerManager.THERMAL_STATUS_SEVERE;
            throw new IllegalStateException("thermal service unavailable");
        });
        check(guard.check(0) && guard.check(1999) && calls[0] == 1, "cache until first callback");
        check(guard.delayWhileBlocked(true, 250) == 250, "keep payment checks during severe heat");
        check(guard.delayWhileBlocked(false, 250) == 2500, "fallback without listener");
        check(guard.check(2000) && calls[0] == 2, "read failure preserves last severe status");
        check(guard.report(0) && !guard.blocked(), "cooling unblocks engine");
        check(!guard.report(1) && !guard.report(2), "minor changes do not wake the engine");
        check(guard.report(3) && guard.blocked(), "severe heat blocks a late boost");
        check(guard.delayWhileBlocked(false, 250) == 0, "wait for cooling callback without timer");
        check(guard.delayWhileBlocked(true, 250) == 250, "listener preserves payment watch");
        check(!guard.report(-1) && guard.check(10_000) && calls[0] == 2, "no more polls after callback");
        check(guard.report(2) && !guard.check(15_000) && calls[0] == 2, "recovery without IPC");

        // GCam / pro camera skip-camera guard integration with Prefs.eligible
        java.util.Set<String> empty = java.util.Set.of();
        check(!Prefs.eligible("com.google.android.GoogleCamera", "com.ltpo165.app", false, true, true, empty, empty),
                "skipCamera blocks GCam");
        check(Prefs.eligible("com.google.android.GoogleCamera", "com.ltpo165.app", false, false, true, empty, empty),
                "disabling skipCamera allows GCam");
        check(!Prefs.eligible("com.blackmagicdesign.android.blackmagiccam", "com.ltpo165.app", false, true, true, empty, empty),
                "skipCamera blocks Blackmagic Camera");
        check(!Prefs.eligible("com.whatsapp", "com.ltpo165.app", true, true, true, empty, empty),
                "in-app payment flag blocks WhatsApp during UPI PIN");
        check(Prefs.eligible("com.whatsapp", "com.ltpo165.app", false, true, true, empty, empty),
                "WhatsApp remains eligible outside UPI PIN");

        System.out.println("ALL " + passed + " DISPLAY GUARD TESTS PASSED!");
    }
}
