package com.ltpo165.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

import static com.ltpo165.app.MonitorStats.*;

/** Recording and display control deliberately have different switches. */
public final class MonitorActivity extends Ui {
    private static final int EXPORT = 24, TEST = 25;
    private static final int[] DELAYS = {0, 1000, 1500, 2000, 3000, 5000};
    private static final String[] DELAY_LABELS = {"Any", "1", "1.5", "2", "3", "5"};
    private static final String[] SURFACES = {"Everyday", "Gray test", "Light test"};
    private int surface, brightness, night, delay, auto;
    private TextView summary;
    private Choices states, peaks;
    private static final int[] WINDOWS = {7, 28, 90};
    private int window, peak, generation;
    private boolean interactive, resumed;
    private Toggle recorder, dynamic;
    private TextView status, insight, guidance, coverage;
    private final TextView[] names = new TextView[2], rates = new TextView[2], hours = new TextView[2];
    private final Bar[] bars = new Bar[2];
    private LinearLayout detail;
    private AlertDialog dialog;
    private LtpoEngineService.StateListener controller;
    private final Runnable monitorListener = this::refresh;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Uri pendingExport;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        page("Battery monitor");
        scroll();
        window = saved == null ? 1 : saved.getInt("window", 1);
        peak = saved == null ? Prefs.rateIdToHz(Prefs.getPeakRateId(this)) : saved.getInt("peak");
        interactive = saved == null || saved.getBoolean("interactive", true);

        if (saved != null) {
            auto = saved.getInt("auto");
            surface = saved.getInt("surface");
            brightness = saved.getInt("brightness");
            night = saved.getInt("night");
            delay = saved.getInt("delay");
        }
        LinearLayout controls = panel();
        recorder = toggle(controls, R.drawable.ic_monitor, "Record usage", null,
                MonitorService.wanted(this), this::toggleRecording);
        status = label("", 14, palette.secondary, false);
        status.setPadding(dp(18), 0, dp(18), dp(15));
        controls.addView(status, full());
        divider(controls, 18);
        dynamic = toggle(controls, R.drawable.ic_rate, "Dynamic refresh", "Switch off for a stock baseline",
                Prefs.isEnabled(this), checked -> {
                    Prefs.setEnabled(this, checked);
                    Controller.changed(this);
                    refresh();
                });

        section("Compare");
        body.addView(new Choices(new String[]{"7 days", "28 days", "90 days"}, window, i -> {
            window = i;
            load();
        }), full());
        gap(body, 10);
        LinearLayout comparison = panel();
        comparison.setPadding(dp(16), dp(16), dp(16), dp(16));
        states = new Choices(new String[]{"Screen on", "Screen off"}, interactive ? 0 : 1,
                i -> { interactive = i == 0; load(); });
        comparison.addView(states, full());
        gap(comparison, 18);
        insight = label("Reading history…", 23, palette.ink, true);
        comparison.addView(insight, full());
        guidance = label("", 14, palette.secondary, false);
        guidance.setPadding(0, dp(5), 0, dp(4));
        comparison.addView(guidance, full());
        for (int i = 0; i < 2; i++) {
            gap(comparison, 16);
            LinearLayout line = row();
            names[i] = label("", 15, palette.ink, true);
            rates[i] = label("—", 15, palette.ink, true);
            rates[i].setGravity(Gravity.END);
            line.addView(names[i], weight());
            line.addView(rates[i]);
            comparison.addView(line, full());
            gap(comparison, 8);
            bars[i] = new Bar(i == 0 ? palette.secondary : palette.accent);
            comparison.addView(bars[i], -1, dp(8));
            gap(comparison, 6);
            hours[i] = label("", 13, palette.secondary, false);
            comparison.addView(hours[i], full());
        }
        gap(comparison, 16);
        divider(comparison, 0);
        gap(comparison, 12);
        comparison.addView(label("Compare stock with", 14, palette.secondary, false));
        gap(comparison, 8);
        peaks = new Choices(new String[]{"144 Hz", "165 Hz"}, peak == 144 ? 0 : 1,
                i -> { peak = i == 0 ? 144 : 165; load(); });
        comparison.addView(peaks, full());
        coverage = label("", 13, palette.secondary, false);
        coverage.setPadding(0, dp(12), 0, 0);
        comparison.addView(coverage, full());
        gap(body, 12);
        LinearLayout context = panel();
        summary = label("", 14, palette.secondary, false);
        summary.setPadding(dp(18), 0, dp(18), dp(14));
        link(context, R.drawable.ic_settings, "Match conditions", null, v -> filterDialog());
        context.addView(summary, full());
        summarize();
        divider(context, 18);
        link(context, R.drawable.ic_moon, "Still display test", "Compare dark gray and light backgrounds",
                v -> startTest());
        section("Performance");
        detail = panel();
        detail.setPadding(dp(16), dp(16), dp(16), dp(16));
        gap(body, 12);
        link(panel(), R.drawable.ic_motion, "Motion test", "Swipe to compare frame timing",
                v -> startActivity(new Intent(this, MotionActivity.class)));
        section("Study guide");
        note(body, "Leave recording on for four weeks. Use stock for week 1, dynamic for weeks 2 and 3, then stock for week 4. Switch manually and keep brightness, phone use and idle delay similar.");
        note(body, "Drain covers the whole phone while unplugged. Screen on means Android is interactive. CPU time includes this app’s UI, controller and monitor. Peak time tracks how long a boost was requested.");
        section("Local history");
        LinearLayout history = panel();
        link(history, R.drawable.ic_tileadd, "Export CSV", "All intervals from the last 90 days", v -> export());
        divider(history, 52);
        link(history, R.drawable.ic_timer, "Clear history", "Stop recording and remove local samples", v -> clear());
        note(body, "History stays on this phone. The monitor saves no app names or screen content. Old intervals expire after 90 days when history is next accessed.");
    }

    private void toggleRecording(boolean enabled) {
        if (enabled) {
            MonitorService.enable(this);
            if (Build.VERSION.SDK_INT >= 33 && MonitorService.wanted(this)
                    && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
        } else MonitorService.disable(this);
        refresh();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        controller = Controller.addListener(this::updateControls);
        MonitorService.restore(this);
        MonitorService.boundary();
        MonitorService.addListener(monitorListener);
        runPendingExport();
        refresh();
    }

    @Override protected void onPause() {
        resumed = false;
        generation++;
        MonitorService.removeListener(monitorListener);
        Controller.removeListener(controller);
        controller = null;
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putInt("auto", auto);
        out.putInt("surface", surface);
        out.putInt("brightness", brightness);
        out.putInt("night", night);
        out.putInt("delay", delay);
        out.putInt("window", window);
        out.putInt("peak", peak);
        out.putBoolean("interactive", interactive);
        super.onSaveInstanceState(out);
    }

    private void showDialog(AlertDialog.Builder builder) {
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
        dialog = builder.show();
    }

    private void runPendingExport() {
        Uri uri = pendingExport;
        if (uri == null) return;
        pendingExport = null;
        // Post on main so export queues on MonitorStore IO right after the async boundary write.
        main.post(() -> MonitorStore.get(this).export(uri,
                ok -> toast(ok ? "CSV saved" : "Could not save CSV")));
    }

    private void updateControls() {
        if (!resumed) return;
        dynamic.setChecked(Prefs.isEnabled(this));
        recorder.setChecked(MonitorService.wanted(this));
        String description = MonitorService.status(this);
        if (!MonitorService.wanted(this)) description = "Compare both modes while unplugged.";
        else if (MonitorService.recording()) description = "Recording enabled · " + description;
        else description = "Waiting for Android · Toggle recording to retry.";
        if (!description.contentEquals(status.getText())) status.setText(description);
    }

    private void refresh() {
        if (!resumed) return;
        updateControls();
        load();
    }

    private void load() {
        int request = ++generation;
        summarize();
        Filter filter = new Filter(interactive ? surface : EVERYDAY,
                interactive ? Filter.dimForChoice(brightness) : -1, night - 1, DELAYS[delay],
                interactive ? auto - 1 : -1);
        MonitorStore.get(this).read(WINDOWS[window], peak, interactive, filter, report -> {
            if (resumed && generation == request) render(report);
        });
    }

    private void render(MonitorStore.Report report) {
        boolean failed = report == null;
        if (failed) report = new MonitorStore.Report();
        Totals a = report.stock, b = report.dynamic;
        double diff = delta(a, b);
        String mode = peak + " Hz";
        if (failed) {
            insight.setText("History unavailable");
            guidance.setText("Check available storage and reopen this screen.");
        } else if (interactive && surface != EVERYDAY) {
            insight.setText(SURFACES[surface]);
            guidance.setText("One-minute runs are sensitive to battery gauge rounding. Compare repeated tests at the same brightness.");
        } else if (!Double.isFinite(diff)) {
            insight.setText(a.ms == 0 && b.ms == 0 && !MonitorService.recording()
                    ? "Start a comparison" : "Building a baseline");
            guidance.setText("Collect at least an hour of measured drain in each mode. Lower mAh/h means less battery used.");
        } else {
            insight.setText(Math.abs(diff) < .05 ? "Similar drain" :
                    fmt("%.1f%% %s drain", Math.abs(diff), diff < 0 ? "less" : "more"));
            guidance.setText(mode + " compared with stock. Different workloads can change this result.");
        }
        double max = maxDisplayDrain(a, b);
        for (int i = 0; i < 2; i++) {
            Totals t = i == 0 ? a : b;
            names[i].setText(i == 0 ? "Stock" : mode);
            rates[i].setText(!hasDisplayableRate(t) ? "—" : fmt("%.1f mAh/h", t.drain()));
            hours[i].setText(t.ms == 0 ? "No samples yet" : duration(t.ms) + fmt("  ·  %.1f mAh", t.uah / 1000.0));
            bars[i].set(barFraction(t, max));
        }
        coverage.setText(report.intervals + (report.intervals == 1 ? " valid interval · " : " valid intervals · ") + duration(report.ignoredMs)
                + " excluded\nThis filter only changes the comparison.");
        detail.removeAllViews();
        metric("", "Stock", mode);
        metric("App CPU", measure(a.cpuSecondsPerHour(), " s/h"), measure(b.cpuSecondsPerHour(), " s/h"));
        metric("Battery temp", measure(a.temperature, " °C"), measure(b.temperature, " °C"));
        if (interactive) {
            metric("Brightness¹", raw(a), raw(b));
            metric("Peak time", "—", measure(b.peakPercent(), "%"));
            metric("Boosts", "—", count(b, b.boosts));
            metric("False wakes", "—", count(b, b.falseWakes));
            metric("Request errors", "—", count(b, b.failures));
            if (b.failures > 0) note(detail, "Some display requests failed. Compare peak time and check controller status before judging this setting.");
            metric("Power probes", "—", count(b, b.dumps));
            note(detail, "¹ Average Android setting / scale maximum. A dash means the scale changed or data is missing.");
            if (surface != EVERYDAY) return;
            divider(detail, 0);
            gap(detail, 8);
            metric("Test frames", count(a, a.frames), count(b, b.frames));
            metric("Mean frame", measure(a.frameMs(), " ms"), measure(b.frameMs(), " ms"));
            metric("95th percentile", tail(a), tail(b));
            metric("Past deadline", measure(a.missedPercent(), "%"), measure(b.missedPercent(), "%"));
            metric("Lost reports", count(a, a.lost), count(b, b.lost));
            note(detail, "Frame timing covers scrolling in Motion test on Android 12 or later. Glitches in other apps are outside this measurement. Lost timing reports are separate from dropped frames.");
        }
    }

    private static String raw(Totals t) {
        return Double.isFinite(t.brightness) && t.brightnessMax > 0
                ? fmt("%.0f/%d", t.brightness, t.brightnessMax) : "—";
    }

    private static String tail(Totals t) {
        double p95 = t.p95();
        return p95 >= 128 ? ">127.5 ms" : measure(p95, " ms");
    }

    private static String fmt(String format, Object... args) {
        return String.format(Locale.getDefault(), format, args);
    }

    private static String duration(long ms) {
        return formatDuration(ms, Locale.getDefault());
    }

    private static String count(Totals t, long value) { return t.ms == 0 ? "—" : String.valueOf(value); }
    private static String measure(double value, String suffix) {
        return Double.isFinite(value) ? fmt("%.1f", value) + suffix : "—";
    }

    private void metric(String name, String a, String b) {
        LinearLayout line = row();
        line.setPadding(0, dp(7), 0, dp(7));
        LinearLayout.LayoutParams left = weight();
        left.weight = 1.35f;
        line.addView(label(name, 14, palette.secondary, false), left);
        for (String text : new String[]{a, b}) {
            TextView value = label(text, 14, palette.ink, true);
            value.setGravity(Gravity.END);
            line.addView(value, weight());
        }
        detail.addView(line, full());
    }

    private class Bar extends View {
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final int color;
        float amount;
        Bar(int color) { super(MonitorActivity.this); this.color = color; }
        void set(float amount) { this.amount = amount; invalidate(); }
        @Override protected void onDraw(Canvas canvas) {
            float radius = getHeight() / 2f;
            paint.setColor(palette.divider);
            canvas.drawRoundRect(0, 0, getWidth(), getHeight(), radius, radius, paint);
            paint.setColor(color);
            canvas.drawRoundRect(0, 0, getWidth() * amount, getHeight(), radius, radius, paint);
        }
    }

    private void summarize() {
        String text = interactive ? SURFACES[surface] : "Screen off";
        if (interactive && brightness != 0) text += brightness == 1 ? " · Dim" : " · Higher brightness";
        if (interactive && auto != 0) text += auto == 1 ? " · Manual" : " · Auto";
        if (night != 0) text += night == 1 ? " · Light mode" : " · Dark mode";
        if (delay != 0) text += " · " + DELAY_LABELS[delay] + " s delay";
        if ((!interactive || (brightness == 0 && auto == 0)) && night == 0 && delay == 0) text += " · All settings";
        summary.setText(text);
    }

    private void filterDialog() {
        int[] values = {surface, brightness, night, delay, auto};
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        LinearLayout content = column();
        content.setPadding(dp(16), dp(4), dp(16), dp(12));
        scroll.addView(content);
        if (interactive) {
            note(content, "Background");
            content.addView(new Choices(SURFACES, surface, i -> values[0] = i), full());
            note(content, "Brightness at both ends of the interval");
            content.addView(new Choices(new String[]{"Any", "Dim", "Higher"}, brightness,
                    i -> values[1] = i), full());
            note(content, "Dim uses the low light guard threshold. Auto brightness can change the actual light output.");
            note(content, "Brightness control");
            content.addView(new Choices(new String[]{"Any", "Manual", "Auto"}, auto,
                    i -> values[4] = i), full());
        }
        note(content, "System theme");
        content.addView(new Choices(new String[]{"Any", "Light", "Dark"}, night, i -> values[2] = i), full());
        note(content, "System theme cannot identify the color of another app’s screen.");
        note(content, "Dynamic idle delay in seconds");
        content.addView(new Choices(DELAY_LABELS, delay, i -> values[3] = i), full());
        showDialog(new AlertDialog.Builder(this).setTitle("Match conditions").setView(scroll)
                .setNegativeButton("Cancel", null)
                .setNeutralButton("Reset", (d, i) -> {
                    surface = brightness = night = delay = auto = 0;
                    load();
                }).setPositiveButton("Apply", (d, i) -> {
                    surface = values[0];
                    brightness = values[1];
                    night = values[2];
                    delay = values[3];
                    auto = values[4];
                    load();
                }));
    }

    private void startTest() {
        if (!MonitorService.recording()) { toast("Turn on Record usage first."); return; }
        if (MonitorService.pluggedIn()) { toast("Unplug the phone first."); return; }
        if (Prefs.isShowPill(this)) { toast("Turn off the floating indicator for this test."); return; }
        int[] choice = {GRAY};
        LinearLayout content = column();
        content.setPadding(dp(18), dp(12), dp(18), dp(8));
        content.addView(new Choices(new String[]{"Dark gray", "Light"}, 0,
                i -> choice[0] = MonitorStats.surfaceForTestChoice(i)), full());
        note(content, "Unplug the phone and set a comfortable fixed brightness. For 70 seconds the screen stays on with just the selected color. Tap to stop early.");
        note(content, "The first 10 seconds let refresh settle. Repeat with the other color at the same brightness. This measures battery drain and samples ColorOS rates. Physical panel Hz remains unknown.");
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(content);
        showDialog(new AlertDialog.Builder(this).setTitle("Still display test").setView(scroll)
                .setNegativeButton("Cancel", null).setPositiveButton("Start test", (d, i) ->
                        startActivityForResult(new Intent(this, SurfaceTestActivity.class)
                                .putExtra("surface", choice[0]), TEST)));
    }

    private void export() {
        Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/csv")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, "LTPO165-history.csv");
        try { startActivityForResult(save, EXPORT); }
        catch (android.content.ActivityNotFoundException e) { toast("No file picker available"); }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == TEST && result == RESULT_OK && data != null) {
            surface = data.getIntExtra("surface", EVERYDAY);
            if (surface < 0 || surface >= SURFACES.length) surface = EVERYDAY;
            brightness = night = delay = auto = 0;
            interactive = true;
            states.select(0);
            int testedPeak = data.getIntExtra("peak", 0);
            if (testedPeak > 0) {
                peak = testedPeak;
                peaks.select(peak == 144 ? 0 : 1);
            }
            int render = data.getIntExtra("render", 0), mode = data.getIntExtra("mode", 0);
            int setting = data.getIntExtra("brightness", -1);
            String message = (setting >= 0 ? "Brightness setting " + setting + ". " : "")
                    + (render > 0 && mode > 0 ? "ColorOS reported " + render + " Hz rendering in a "
                    + mode + " Hz mode. " : "ColorOS rates unavailable. ")
                    + "The panel’s physical refresh can be lower. The comparison now shows this background.";
            showDialog(new AlertDialog.Builder(this).setTitle(SURFACES[surface] + " complete")
                    .setMessage(message).setPositiveButton("Done", null));
            if (resumed) load();
        }
        if (code == EXPORT && result == RESULT_OK && data != null && data.getData() != null) {
            pendingExport = data.getData();
            if (resumed) {
                MonitorService.boundary();
                runPendingExport();
            }
        }
    }

    private void clear() {
        showDialog(new AlertDialog.Builder(this).setTitle("Clear monitor history?")
                .setMessage("This stops recording and deletes local measurements. Your refresh settings and exported files stay unchanged.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear history", (d, i) -> {
                    MonitorService.disable(this);
                    MonitorStore.get(this).clear(ok -> {
                        toast(ok ? "History cleared" : "Could not clear history");
                        refresh();
                    });
                }));
    }

    private void toast(String message) {
        Toast.makeText(getApplicationContext(), message, Toast.LENGTH_SHORT).show();
    }
}
