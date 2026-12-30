package com.ltpo165.app;

import java.util.Locale;

/** Pure interval arithmetic. Only boundaries in the same live recording can form a pair. */
final class MonitorStats {
    static final int EVERYDAY = 0, GRAY = 1, LIGHT = 2, WARMUP = -1;
    static final long TRIAL_MS = 60_000L;
    static final long MIN_DISPLAY_MS = TRIAL_MS - 500L;
    static final int UNKNOWN = -1, STOCK = 0;
    static final long HOUR = 3_600_000L;
    static final long DAY = HOUR * 24;
    static final long CHECKPOINT = 5 * 60_000L;

    /** Still display test picker lists Dark gray (0) and Light (1). */
    static int surfaceForTestChoice(int choice) {
        return choice == 1 ? LIGHT : GRAY;
    }

    static boolean hasDisplayableRate(Totals t) {
        return t != null && t.ms >= MIN_DISPLAY_MS;
    }

    static double maxDisplayDrain(Totals a, Totals b) {
        double da = hasDisplayableRate(a) ? a.drain() : 0;
        double db = hasDisplayableRate(b) ? b.drain() : 0;
        if (!Double.isFinite(da) || da < 0) da = 0;
        if (!Double.isFinite(db) || db < 0) db = 0;
        return Math.max(da, db);
    }

    static float barFraction(Totals t, double max) {
        if (!hasDisplayableRate(t) || max <= 0) return 0f;
        double drain = t.drain();
        if (!Double.isFinite(drain) || drain <= 0) return 0f;
        return (float) Math.min(1.0, drain / max);
    }

    static String formatDuration(long ms, Locale locale) {
        if (ms <= 0) return "0 min";
        if (ms < MIN_DISPLAY_MS) return "<1 min";
        if (ms < 60_000L) return "1 min";
        if (ms < HOUR) return (ms / 60_000L) + " min";
        return String.format(locale, "%d h %02d min", ms / HOUR, ms / 60_000L % 60);
    }

    /** RFC 4180 CSV escaping with spreadsheet formula neutralization for text cells only. */
    static String escapeCsvCell(String value, boolean isText) {
        if (value == null || value.isEmpty()) return "";
        String s = value;
        if (isText) {
            char first = s.charAt(0);
            if (first == '=' || first == '+' || first == '-' || first == '@'
                    || first == '\t' || first == '\r') {
                s = "'" + s;
            }
        }
        boolean quote = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ',' || c == '"' || c == '\n' || c == '\r') {
                quote = true;
                break;
            }
        }
        if (!quote) return s;
        StringBuilder out = new StringBuilder(s.length() + 4);
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') out.append("\"\"");
            else out.append(c);
        }
        out.append('"');
        return out.toString();
    }

    static final class Reading {
        long wall, elapsed, cpu, dumps, appVersion, releaseEpoch;
        boolean stopping;
        int mode, charge, level, brightness, temperature, thermal, idleMs;
        boolean interactive, unplugged, saver, precision, guard, indicator;
        int surface, autoBrightness = -1, night = -1, dim = -1, brightnessMax;
        boolean allApps, holdGames, skipCamera;
        int renderHz, modeHz;
    }

    /** Filters describe past intervals. Stock has no configured delay. */
    static final class Filter {
        final int surface, dim, night, delay, auto;
        Filter(int surface, int dim, int night, int delay, int auto) {
            this.auto = auto;
            this.surface = surface;
            this.dim = dim;
            this.night = night;
            this.delay = delay;
        }

        /** The dialog lists Any, Dim, Higher. The recorder writes 1 below the cutoff. */
        static int dimForChoice(int choice) {
            switch (choice) {
                case 1: return 1;
                case 2: return 0;
                default: return -1;
            }
        }

        String clause() {
            String where = " AND surface=" + surface;
            if (dim >= 0) where += " AND dim_start=" + dim + " AND dim_end=" + dim;
            if (auto >= 0) where += " AND auto_brightness=" + auto + " AND auto_end=" + auto;
            if (night >= 0) where += " AND night_mode=" + night;
            if (delay > 0) where += " AND (peak_hz<=0 OR idle_ms=" + delay + ")";
            return where;
        }
    }

    enum Reason { VALID, POWER, UNKNOWN_MODE, GAP, COUNTER, INTERRUPTED, BRIGHTNESS_SCALE }

    static Reason classify(Reading a, Reading b) {
        if (!a.unplugged || !b.unplugged) return Reason.POWER;
        if (a.mode == UNKNOWN || a.releaseEpoch != b.releaseEpoch || (a.releaseEpoch & 1L) != 0
                || (b.mode == UNKNOWN && !(b.stopping && a.mode > 0))) return Reason.UNKNOWN_MODE;
        if (a.brightnessMax != b.brightnessMax) return Reason.BRIGHTNESS_SCALE;
        long duration = b.elapsed - a.elapsed;
        if (a.surface > 0 && (duration < MIN_DISPLAY_MS || duration > TRIAL_MS + 2_000L
                || !a.interactive || !b.interactive || a.mode != b.mode || a.idleMs != b.idleMs
                || a.autoBrightness != b.autoBrightness || a.night != b.night || a.saver != b.saver
                || a.brightness < 0 || b.brightness < 0 || a.brightness != b.brightness))
            return Reason.INTERRUPTED;
        if (duration <= 0 || duration > (a.interactive ? 2 * CHECKPOINT : 2 * DAY)
                || Math.abs(b.wall - a.wall - duration) > 60_000L) return Reason.GAP;
        // Some gauges update in steps. Keep flat intervals in the denominator.
        if (a.charge <= 0 || b.charge <= 0 || b.charge > a.charge
                || a.charge - b.charge > 25_000L + duration * 4L) return Reason.COUNTER;
        return Reason.VALID;
    }

    static final class Totals {
        long ms, uah, cpu, peak, boosts, failures, falseWakes, dumps;
        long frames, late, frameNanos, lost;
        double temperature = Double.NaN, brightness = Double.NaN;
        int brightnessMax;
        // Half-millisecond upper bounds, last bucket holds everything above 127.5 ms.
        private final long[] bins = new long[257];

        double p95() {
            if (frames == 0) return Double.NaN;
            long target = (frames * 95 + 99) / 100;
            for (int i = 1; i < bins.length; i++) {
                target -= bins[i];
                if (target <= 0) return i / 2.0;
            }
            return Double.NaN;
        }

        String histogram() {
            StringBuilder s = new StringBuilder();
            for (int i = 1; i < bins.length; i++) {
                if (bins[i] == 0) continue;
                if (s.length() != 0) s.append(' ');
                s.append(i).append('=').append(bins[i]);
            }
            return s.toString();
        }

        void merge(String histogram) {
            if (histogram == null || histogram.isEmpty()) return;
            for (String pair : histogram.split(" ")) {
                int at = pair.indexOf('=');
                if (at <= 0 || at >= pair.length() - 1) continue;
                try {
                    int bin = Integer.parseInt(pair.substring(0, at));
                    long count = Long.parseLong(pair.substring(at + 1));
                    if (bin >= 1 && bin < bins.length && count > 0) {
                        bins[bin] += count;
                    }
                } catch (NumberFormatException ignored) {}
            }
        }

        double drain() { return ms > 0 ? uah * 3600.0 / ms : Double.NaN; }
        double cpuSecondsPerHour() { return ms > 0 ? cpu * 3600.0 / ms : Double.NaN; }
        double peakPercent() { return ms > 0 ? 100.0 * peak / ms : Double.NaN; }
        double frameMs() { return frames > 0 ? frameNanos / (1e6 * frames) : Double.NaN; }
        double missedPercent() { return frames > 0 ? late * 100.0 / frames : Double.NaN; }
    }

    static double delta(Totals stock, Totals dynamic) {
        if (stock.ms < HOUR || dynamic.ms < HOUR || stock.uah <= 0 || dynamic.uah <= 0)
            return Double.NaN;
        return 100.0 * (dynamic.drain() / stock.drain() - 1);
    }

    // Engine transitions run on its worker. Boundary snapshots and frame reports run on main.
    private long heldSince = -1;
    private Totals counters = new Totals();

    synchronized void hold(long now) {
        if (heldSince < 0) {
            heldSince = now;
            counters.boosts++;
        }
    }

    synchronized void release(long now, boolean falseWake) {
        if (heldSince >= 0) counters.peak += Math.max(0, now - heldSince);
        heldSince = -1;
        if (falseWake) counters.falseWakes++;
    }

    synchronized void failure() { counters.failures++; }

    synchronized void frame(long nanos, long deadline, int lost) {
        if (nanos <= 0 || deadline <= 0) return;
        counters.frameNanos += nanos;
        counters.frames++;
        counters.bins[(int) Math.min(256L, (nanos - 1) / 500_000L + 1)]++;
        if (nanos > deadline) counters.late++;
        counters.lost += Math.max(0, lost);
    }

    synchronized Totals close(long now) {
        if (heldSince >= 0) {
            counters.peak += Math.max(0, now - heldSince);
            heldSince = Math.max(now, heldSince);
        }
        Totals t = counters;
        counters = new Totals();
        return t;
    }
}
