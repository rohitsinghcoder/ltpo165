package com.ltpo165.app;

public final class TelemetryTests {
    private static int passed;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        passed++;
    }

    public static void main(String[] args) {
        OplusVrrBridge.Snapshot snap = new OplusVrrBridge.Snapshot();
        check(OplusVrrBridge.parseSnapshot("21_60.000000_120.000008", snap)
                && snap.reason == 21 && snap.renderHz == 60f && snap.modeHz == 120.000008f,
                "ColorOS idle sample");
        check(OplusVrrBridge.parseSnapshot("0_55.5_165_extra_fields", snap)
                && snap.reason == 0 && snap.renderHz == 55.5f && snap.modeHz == 165f,
                "zero reason, fractional render rate and vendor suffix");
        check(!OplusVrrBridge.parseSnapshot("21_120_120", null), "missing destination");

        for (String raw : new String[] {
                "bad_120_broken", "bad_120_120", "_120_120", "-1_120_120", "100001_120_120",
                "21__120", "21_0_120", "21_1.2.3_120", "21_NaN_120", "21_120", "21_120_",
                "21_120__extra", "21_120_broken", "21_120_0", "21_120_-1", "21_120_120Hz_extra",
                "21_120_10001", "21_120_Infinity", "", null
        }) {
            check(OplusVrrBridge.parseSnapshot("21_120_120", snap), "reuse after failure");
            check(!OplusVrrBridge.parseSnapshot(raw, snap), "accepted " + raw);
            check(snap.reason == -1 && snap.renderHz == -1f && snap.modeHz == -1f,
                    "stale or partial snapshot for " + raw);
            check(OplusVrrBridge.parseMiddleFloat(raw) == -1f, "trusted render rate in " + raw);
        }

        for (float load : new float[] { 0f, 0.03f, 0.14f, 1f }) {
            check(OplusOifaceBridge.isValidGpuLoad(load), "rejected normalized load " + load);
        }
        for (float load : new float[] {
                -1f, -Float.MIN_VALUE, Math.nextUp(1f), 100f,
                Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY
        }) {
            check(!OplusOifaceBridge.isValidGpuLoad(load), "accepted invalid load " + load);
        }

        System.out.println("ALL " + passed + " TELEMETRY TESTS PASSED!");
    }
}
