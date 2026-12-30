package com.ltpo165.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static com.ltpo165.app.MonitorStats.*;

/** Private, time-bounded interval log. Database operations are serialized off the UI thread. */
final class MonitorStore extends SQLiteOpenHelper {
    static final int KEEP_DAYS = 90;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static MonitorStore instance;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    static synchronized MonitorStore get(Context c) {
        if (instance == null) instance = new MonitorStore(c.getApplicationContext());
        return instance;
    }

    private final Context app;
    private int historyGeneration;
    private long lastPruneElapsedMs = -1L;

    private MonitorStore(Context app) {
        super(app, "monitor.db", null, 2);
        this.app = app;
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE intervals (end_utc_ms INTEGER, duration_ms INTEGER, peak_hz INTEGER,"
                + " interactive INTEGER, quality TEXT, drain_uah INTEGER, cpu_ms INTEGER,"
                + " peak_ms INTEGER, boosts INTEGER, vote_errors INTEGER, false_wakes INTEGER,"
                + " power_probes INTEGER, battery_tenths_c INTEGER, brightness_raw INTEGER,"
                + " thermal_status INTEGER, battery_pct INTEGER, saver INTEGER, idle_ms INTEGER,"
                + " precision_mode INTEGER, frames INTEGER, late_frames INTEGER, frame_ns INTEGER,"
                + " lost_reports INTEGER, frame_bins TEXT)");
        db.execSQL("CREATE INDEX by_end ON intervals(end_utc_ms)");
        addConditions(db);
        ensureQueryIndex(db);
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) addConditions(db);
        ensureQueryIndex(db);
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.enableWriteAheadLogging();
        try {
            db.execSQL("PRAGMA synchronous=NORMAL");
        } catch (RuntimeException e) {
            Log.w("LTPO165", "Could not configure SQLite synchronous mode", e);
        }
    }

    @Override public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        if (!db.isReadOnly()) ensureQueryIndex(db);
    }

    private void addConditions(SQLiteDatabase db) {
        // Previous recordings were everyday use. Leave unmeasured context unknown.
        db.execSQL("ALTER TABLE intervals ADD COLUMN surface INTEGER NOT NULL DEFAULT 0");
        for (String field : new String[]{"dim_start", "dim_end", "brightness_end", "brightness_max",
                "auto_brightness", "auto_end", "night_mode", "low_light_guard", "indicator_enabled",
                "app_version_code", "all_apps", "hold_games", "skip_camera", "test_render_hz", "test_mode_hz"}) {
            db.execSQL("ALTER TABLE intervals ADD COLUMN " + field + " INTEGER");
        }
    }

    private void ensureQueryIndex(SQLiteDatabase db) {
        db.execSQL("CREATE INDEX IF NOT EXISTS by_query ON intervals(surface, interactive, peak_hz, end_utc_ms)");
    }

    private SQLiteDatabase openReadable() {
        return getReadableDatabase();
    }

    private SQLiteDatabase open() {
        return openReadable();
    }

    private SQLiteDatabase openWritable() {
        return getWritableDatabase();
    }

    private void pruneIfDue(SQLiteDatabase db) {
        long elapsed = SystemClock.elapsedRealtime();
        if (lastPruneElapsedMs >= 0L && elapsed - lastPruneElapsedMs < DAY) return;
        long now = System.currentTimeMillis();
        if (now <= KEEP_DAYS * DAY) return;
        long maxEndUtc = Long.MIN_VALUE;
        try (Cursor c = db.rawQuery("SELECT max(end_utc_ms) FROM intervals", null)) {
            if (c.moveToFirst() && !c.isNull(0)) maxEndUtc = c.getLong(0);
        }
        // Skip pruning if wall clock jumped forward more than 7 days past stored history.
        if (maxEndUtc != Long.MIN_VALUE && now - maxEndUtc > 7 * DAY) return;
        db.delete("intervals", "end_utc_ms < ?", new String[]{
                Long.toString(now - KEEP_DAYS * DAY)});
        lastPruneElapsedMs = elapsed;
    }

    void write(Reading a, Reading b, Totals t, TrialSave trial) {
        int generation = historyGeneration;
        IO.execute(() -> TrialSave.persist(() -> {
                Reason reason = classify(a, b);
                long duration = b.elapsed - a.elapsed;
                if (duration <= 0 || reason == Reason.POWER || a.surface == WARMUP) return false;
                ContentValues v = new ContentValues();
                v.put("end_utc_ms", b.wall);
                v.put("duration_ms", duration);
                v.put("peak_hz", a.mode);
                v.put("interactive", a.interactive);
                v.put("quality", reason.name());
                if (reason == Reason.VALID) v.put("drain_uah", a.charge - b.charge);
                v.put("cpu_ms", Math.max(0, b.cpu - a.cpu));
                v.put("peak_ms", Math.min(duration, t.peak));
                v.put("boosts", t.boosts);
                v.put("vote_errors", t.failures);
                v.put("false_wakes", t.falseWakes);
                v.put("power_probes", Math.max(0, b.dumps - a.dumps));
                if (a.temperature != Integer.MIN_VALUE) v.put("battery_tenths_c", a.temperature);
                if (a.brightness >= 0) v.put("brightness_raw", a.brightness);
                v.put("surface", a.surface);
                if (a.dim >= 0) v.put("dim_start", a.dim);
                if (b.dim >= 0) v.put("dim_end", b.dim);
                if (b.brightness >= 0) v.put("brightness_end", b.brightness);
                if (a.brightnessMax > 0) v.put("brightness_max", a.brightnessMax);
                if (a.autoBrightness >= 0) v.put("auto_brightness", a.autoBrightness);
                if (b.autoBrightness >= 0) v.put("auto_end", b.autoBrightness);
                if (a.night >= 0) v.put("night_mode", a.night);
                v.put("low_light_guard", a.guard);
                v.put("indicator_enabled", a.indicator);
                if (a.appVersion > 0) v.put("app_version_code", a.appVersion);
                v.put("all_apps", a.allApps);
                v.put("hold_games", a.holdGames);
                v.put("skip_camera", a.skipCamera);
                if (a.renderHz > 0) v.put("test_render_hz", a.renderHz);
                if (a.modeHz > 0) v.put("test_mode_hz", a.modeHz);
                v.put("thermal_status", a.thermal);
                v.put("battery_pct", a.level);
                v.put("saver", a.saver);
                v.put("idle_ms", a.idleMs);
                v.put("precision_mode", a.precision);
                v.put("frames", t.frames);
                v.put("late_frames", t.late);
                v.put("frame_ns", t.frameNanos);
                v.put("lost_reports", t.lost);
                if (t.frames > 0) v.put("frame_bins", t.histogram());
                SQLiteDatabase db = openWritable();
                pruneIfDue(db);
                long row = db.insertOrThrow("intervals", null, v);
                if (row == -1) throw new IllegalStateException("No monitor interval inserted");
                return reason == Reason.VALID;
            }, trial, MAIN::post, () -> generation == historyGeneration, e -> {
                Log.w("LTPO165", "Monitor write failed", e);
                MonitorService.storageFailure();
            }));
    }

    static final class Report {
        final Totals stock = new Totals(), dynamic = new Totals();
        long ignoredMs;
        int intervals;
    }

    void read(int days, int peak, boolean interactive, Filter filter, Consumer<Report> done) {
        IO.execute(() -> {
            try {
                Report r = new Report();
                String sql = "SELECT peak_hz, quality, count(*), sum(duration_ms), sum(drain_uah),"
                        + " sum(cpu_ms), sum(peak_ms), sum(boosts), sum(vote_errors), sum(false_wakes),"
                        + " sum(power_probes), sum(frames), sum(late_frames), sum(frame_ns), sum(lost_reports),"
                        + " sum(battery_tenths_c*duration_ms)*0.1/sum(CASE WHEN battery_tenths_c IS NOT NULL THEN duration_ms END),"
                        + " CASE WHEN min(CASE WHEN brightness_raw IS NOT NULL THEN coalesce(brightness_max,0) END)"
                        + " = max(CASE WHEN brightness_raw IS NOT NULL THEN brightness_max END)"
                        + " THEN sum(brightness_raw*duration_ms)*1.0/sum(CASE WHEN brightness_raw IS NOT NULL THEN duration_ms END) END,"
                        + " max(CASE WHEN brightness_raw IS NOT NULL THEN brightness_max END)"
                        + " FROM intervals WHERE end_utc_ms >= ? AND interactive = ? AND peak_hz IN (-1,0,?)"
                        + filter.clause() + " GROUP BY peak_hz, quality";
                String[] args = {Long.toString(System.currentTimeMillis() - days * DAY),
                        interactive ? "1" : "0", Integer.toString(peak)};
                SQLiteDatabase db = openReadable();
                try (Cursor c = db.rawQuery(sql, args)) {
                    while (c.moveToNext()) {
                        if (!"VALID".equals(c.getString(1))) {
                            r.ignoredMs += c.getLong(3);
                            continue;
                        }
                        int hz = c.getInt(0);
                        Totals t;
                        if (hz == STOCK) t = r.stock;
                        else if (hz == peak) t = r.dynamic;
                        else continue;
                        r.intervals += c.getInt(2);
                        t.ms = c.getLong(3);
                        t.uah = c.getLong(4);
                        t.cpu = c.getLong(5);
                        t.peak = c.getLong(6);
                        t.boosts = c.getLong(7);
                        t.failures = c.getLong(8);
                        t.falseWakes = c.getLong(9);
                        t.dumps = c.getLong(10);
                        t.frames = c.getLong(11);
                        t.late = c.getLong(12);
                        t.frameNanos = c.getLong(13);
                        t.lost = c.getLong(14);
                        t.temperature = c.isNull(15) ? Double.NaN : c.getDouble(15);
                        t.brightness = c.isNull(16) ? Double.NaN : c.getDouble(16);
                        t.brightnessMax = c.getInt(17);
                    }
                }
                if (r.stock.frames + r.dynamic.frames > 0) {
                    try (Cursor c = db.rawQuery("SELECT peak_hz, frame_bins FROM intervals"
                            + " WHERE end_utc_ms >= ? AND interactive = ? AND peak_hz IN (0,?)"
                            + " AND quality = 'VALID' AND frame_bins IS NOT NULL" + filter.clause(), args)) {
                        while (c.moveToNext()) {
                            int hz = c.getInt(0);
                            Totals t;
                            if (hz == STOCK) t = r.stock;
                            else if (hz == peak) t = r.dynamic;
                            else continue;
                            t.merge(c.getString(1));
                        }
                    }
                }
                MAIN.post(() -> done.accept(r));
            } catch (RuntimeException e) {
                Log.w("LTPO165", "Monitor read failed", e);
                MAIN.post(() -> done.accept(null));
            }
        });
    }

    void clear(Consumer<Boolean> done) {
        // The delete follows all queued writes. Invalidate their pending UI results now.
        historyGeneration++;
        IO.execute(() -> {
            try {
                getWritableDatabase().delete("intervals", null, null);
                lastPruneElapsedMs = -1L;
                MAIN.post(() -> done.accept(true));
            } catch (RuntimeException e) {
                Log.w("LTPO165", "Monitor clear failed", e);
                MAIN.post(() -> done.accept(false));
            }
        });
    }

    private OutputStream openExportStream(Uri uri) throws IOException {
        try {
            return app.getContentResolver().openOutputStream(uri, "wt");
        } catch (IllegalArgumentException | UnsupportedOperationException e) {
            return app.getContentResolver().openOutputStream(uri, "w");
        }
    }

    void export(Uri uri, Consumer<Boolean> done) {
        IO.execute(() -> {
            try (Cursor rows = open().rawQuery("SELECT * FROM intervals ORDER BY end_utc_ms, rowid", null);
                 OutputStream out = openExportStream(uri)) {
                if (out == null) throw new IOException("No output stream");
                try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8))) {
                    writer.write(String.join(",", rows.getColumnNames()));
                    writer.newLine();
                    int cols = rows.getColumnCount();
                    while (rows.moveToNext()) {
                        for (int i = 0; i < cols; i++) {
                            if (i > 0) writer.write(',');
                            int type = rows.getType(i);
                            if (type == Cursor.FIELD_TYPE_NULL || type == Cursor.FIELD_TYPE_BLOB) continue;
                            writer.write(escapeCsvCell(rows.getString(i), type == Cursor.FIELD_TYPE_STRING));
                        }
                        writer.newLine();
                    }
                }
                MAIN.post(() -> done.accept(true));
            } catch (IOException | RuntimeException e) {
                Log.w("LTPO165", "Monitor export failed", e);
                MAIN.post(() -> done.accept(false));
            }
        });
    }
}
