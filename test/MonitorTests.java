package com.ltpo165.app;

import static com.ltpo165.app.MonitorStats.*;

public final class MonitorTests {
    private static int passed;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        passed++;
    }

    private static Reading reading(long elapsed, int charge) {
        Reading r = new Reading();
        r.elapsed = r.wall = elapsed;
        r.mode = STOCK;
        r.charge = charge;
        r.unplugged = true;
        r.interactive = true;
        return r;
    }

    public static void main(String[] args) {
        Reading a = reading(0, 4_000_000);
        Reading b = reading(CHECKPOINT, 3_980_000);
        check(classify(a, b) == Reason.VALID, "valid unplugged interval");
        b.interactive = false;
        b.mode = 165;
        check(classify(a, b) == Reason.VALID, "end event closes previous mode");
        b.unplugged = false;
        check(classify(a, b) == Reason.POWER, "exclude plug boundary");
        a.unplugged = false;
        b.unplugged = true;
        check(classify(a, b) == Reason.POWER, "exclude unplug boundary");
        a.unplugged = true;
        a.mode = UNKNOWN;
        check(classify(a, b) == Reason.UNKNOWN_MODE, "startup and release uncertainty");
        a.mode = 144;
        b.charge = a.charge;
        check(classify(a, b) == Reason.VALID, "flat samples contribute duration");
        b.charge++;
        check(classify(a, b) == Reason.COUNTER, "counter increasing");
        check(classify(a, reading(1000, 3_000_000)) == Reason.COUNTER, "downward reset");
        check(classify(a, reading(1000, Integer.MIN_VALUE)) == Reason.COUNTER, "unsupported hardware");
        check(classify(a, reading(0, a.charge)) == Reason.GAP, "duplicate timestamp");
        check(classify(a, reading(-1, a.charge)) == Reason.GAP, "uptime reversal");
        check(classify(a, reading(HOUR, a.charge)) == Reason.GAP, "missing awake checkpoints");
        a.interactive = false;
        check(classify(a, reading(8 * HOUR, 3_950_000)) == Reason.VALID, "overnight sleep");
        check(classify(a, reading(3 * DAY, 3_950_000)) == Reason.GAP, "unreasonably long sleep");
        b.wall += HOUR;
        check(classify(a, b) == Reason.GAP, "clock adjustment");

        Reading trial = reading(0, 3_800_000);
        trial.surface = GRAY;
        Reading end = reading(TRIAL_MS, 3_796_000);
        check(classify(trial, end) == Reason.VALID, "complete gray trial");
        trial.surface = LIGHT;
        check(classify(trial, end) == Reason.VALID, "complete light trial");
        check(classify(trial, reading(30_000, trial.charge)) == Reason.INTERRUPTED, "early stop");
        check(classify(trial, reading(65_000, trial.charge)) == Reason.INTERRUPTED, "stalled test");
        end.mode = 144;
        check(classify(trial, end) == Reason.INTERRUPTED, "mode change");
        end.mode = STOCK;
        end.interactive = false;
        check(classify(trial, end) == Reason.INTERRUPTED, "screen off");
        end.interactive = true;
        end.brightness = 900;
        check(classify(trial, end) == Reason.INTERRUPTED, "brightness drift");
        trial.brightness = 900;
        trial.autoBrightness = 1;
        check(classify(trial, end) == Reason.INTERRUPTED, "auto brightness change");
        trial.surface = EVERYDAY;
        check(classify(trial, end) == Reason.VALID, "everyday use allows changes");

        Totals stock = new Totals(), active = new Totals();
        check(Double.isNaN(stock.drain()), "avoid zero denominator");
        stock.ms = HOUR;
        stock.uah = 200_000;
        stock.cpu = 3_000;
        check(stock.drain() == 200 && stock.cpuSecondsPerHour() == 3, "unit conversion");
        active.ms = HOUR - 1;
        active.uah = 180_000;
        check(Double.isNaN(delta(stock, active)), "suppress premature comparisons");
        active.ms = 2 * HOUR;
        active.uah = 360_000;
        check(Math.abs(delta(stock, active) + 10) < .0001, "normalize different durations");
        stock.uah = 0;
        check(Double.isNaN(delta(stock, active)), "zero-drain baseline");
        stock.uah = 150_000;
        check(Math.abs(delta(stock, active) - 20) < .0001, "positive means more drain");

        MonitorStats metrics = new MonitorStats();
        metrics.hold(10);
        metrics.hold(15);
        Totals first = metrics.close(30);
        check(first.peak == 20 && first.boosts == 1, "count one continuous hold");
        metrics.failure();
        metrics.release(35, true);
        metrics.release(40, false);
        Totals second = metrics.close(50);
        check(second.peak == 5 && second.boosts == 0, "hold spans boundary");
        check(second.failures == 1 && second.falseWakes == 1, "errors and false triggers");
        check(metrics.close(80).peak == 0, "released vote contributes no additional time");
        metrics.frame(-1, 5, 0);
        metrics.frame(10, -1, 0);
        check(metrics.close(90).frames == 0, "missing frame metrics");
        for (int i = 0; i < 95; i++) metrics.frame(5_200_000, 6_000_000, 0);
        Totals batch1 = metrics.close(100);
        for (int i = 0; i < 5; i++) metrics.frame(10_000_000, 6_000_000, 2);
        Totals batch2 = metrics.close(110);
        check(batch1.late == 0 && batch2.late == 5 && batch2.lost == 10, "lost vs late");
        check(batch1.frameMs() == 5.2 && batch2.missedPercent() == 100, "frame units");
        Totals combined = new Totals();
        combined.merge(batch1.histogram());
        combined.merge(batch2.histogram());
        combined.frames = 100;
        check(combined.p95() == 5.5, "merge distributions before taking percentile");
        metrics.frame(500_000_000, 8_000_000, 0);
        check(metrics.close(120).p95() == 128, "overflow bin");

        System.out.println("ALL " + passed + " MONITOR UNIT TESTS PASSED!");
    }
}
