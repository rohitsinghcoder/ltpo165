package com.ltpo165.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import static android.view.ViewGroup.LayoutParams.*;

public class MainActivity extends Ui {
    private static final long[] DELAYS = {1000, 1500, 2000, 3000, 5000};
    private FrameLayout rate;
    private TextView status, appSummary, recording;
    private Ribbon dial;
    private View dot;
    private GradientDrawable dotBg;
    private int dotColor;
    private Toggle master, pill;
    private AlertDialog overlayDialog;
    private boolean pillRequested, awaitingUsage;
    private LtpoEngineService.StateListener stateListener;
    private final Runnable monitorListener = this::updateRecording;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        pillRequested = saved != null && saved.getBoolean("pillRequested");
        awaitingUsage = saved != null && saved.getBoolean("awaitingUsage");
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.ic_mark);
        header.addView(mark, dp(28), dp(28));
        TextView title = label("LTPO 165", 23, palette.ink, true);
        title.setPadding(dp(9), 0, 0, 0);
        header.addView(title, weight());
        header.addView(iconButton(R.drawable.ic_settings, "Settings",
                v -> startActivity(new Intent(this, SettingsActivity.class))));
        scroll();
        hero();
        section("Timing");
        controls();
        section("Preferences");
        LinearLayout rules = panel();
        recording = link(rules, R.drawable.ic_monitor, "Battery monitor", null,
                v -> startActivity(new Intent(this, MonitorActivity.class)));
        divider(rules, 52);
        appSummary = link(rules, R.drawable.ic_apps, "App rules", null,
                v -> startActivity(new Intent(this, AppsActivity.class)));
        divider(rules, 52);
        pill = toggle(rules, R.drawable.ic_pill, "Floating indicator", null, false, checked -> {
            if (checked && !Controller.usage(this)) {
                awaitingUsage = true;
                pill.setChecked(false);
                android.widget.Toast.makeText(this,
                        "Usage access helps hide the indicator in recognized payment apps.",
                        android.widget.Toast.LENGTH_LONG).show();
                Controller.usageSettings(this);
                return;
            }
            if (checked && !Settings.canDrawOverlays(this)) {
                pill.setChecked(false);
                promptOverlayPermission();
                return;
            }
            Prefs.setShowPill(this, checked);
            Controller.changed(this);
        });
        divider(rules, 52);
        toggle(rules, R.drawable.ic_moon, "Low light guard", "Use system refresh when dim",
                Prefs.isLowBrightGuard(this),
                checked -> { Prefs.setLowBrightGuard(this, checked); Controller.changed(this); });
        divider(rules, 52);
        link(rules, R.drawable.ic_motion, "Motion test", null,
                v -> startActivity(new Intent(this, MotionActivity.class)));
    }

    private void promptOverlayPermission() {
        if (overlayDialog != null) {
            overlayDialog.dismiss();
            overlayDialog = null;
        }
        overlayDialog = new AlertDialog.Builder(this)
                .setTitle("Allow floating indicator?")
                .setMessage("Showing the indicator requires the display-over-other-apps permission. Some banking, payment, or Play Integrity checks flag apps with overlay access, even though LTPO 165 hides the indicator in recognized payment apps.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Open settings", (d, i) -> {
                    pillRequested = true;
                    Controller.permission(this, Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
                })
                .show();
    }

    private void hero() {
        FrameLayout hero = new FrameLayout(this);
        hero.setBackground(surface(palette.hero, 22));
        hero.setClipToOutline(true);
        dial = new Ribbon(this, palette.light);
        hero.addView(dial, MATCH_PARENT, MATCH_PARENT);
        LinearLayout box = column();
        box.setPadding(dp(20), dp(10), dp(16), dp(20));
        LinearLayout top = row();
        top.setMinimumHeight(dp(50));
        top.addView(label("Dynamic refresh", 17, palette.ink, true), weight());
        master = attachToggle(top, "Dynamic refresh", false, checked -> {
            Prefs.setEnabled(this, checked);
            Controller.changed(this);
            update();
        });
        box.addView(top, full());
        gap(box, 4);
        LinearLayout figure = row();
        figure.setGravity(Gravity.BOTTOM);
        rate = new FrameLayout(this);
        float width = getResources().getConfiguration().screenWidthDp;
        for (String digits : new String[]{"144", "165"}) {
            TextView number = label(digits, 82, palette.ink, false);
            number.setTypeface(android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL));
            number.setLetterSpacing(-.065f);
            number.setSingleLine();
            number.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            number.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, Math.min(82, width * .19f));
            rate.addView(number, WRAP_CONTENT, WRAP_CONTENT);
        }
        figure.addView(rate, WRAP_CONTENT, WRAP_CONTENT);
        LinearLayout units = column();
        units.setPadding(dp(8), 0, 0, dp(Math.min(12, width * .028f)));
        TextView hz = label("Hz", 20, palette.ink, true);
        hz.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, Math.min(21, width * .05f));
        units.addView(hz);
        TextView peak = label("peak", 14, palette.secondary, false);
        peak.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, Math.min(14, width * .035f));
        units.addView(peak);
        units.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        figure.addView(units);
        box.addView(figure);
        gap(box, 6);
        LinearLayout line = row();
        dot = new View(this);
        dotColor = palette.secondary;
        dotBg = fill(dotColor, 4);
        dot.setBackground(dotBg);
        line.addView(dot, dp(8), dp(8));
        status = label("", 14, palette.icon, false);
        status.setPadding(dp(9), 0, 0, 0);
        // Reserve the right half for the dial.
        status.setMaxWidth(dp((Math.min(width - 32, 540) * .51f) - 30));
        line.addView(status);
        box.addView(line);
        hero.addView(box, MATCH_PARENT, WRAP_CONTENT);
        body.addView(hero, full());
    }

    private void controls() {
        LinearLayout tuning = panel();
        LinearLayout peak = item(tuning, R.drawable.ic_rate, "Peak rate", null);
        boolean small = getResources().getConfiguration().screenWidthDp < 380
                || getResources().getConfiguration().fontScale > 1.15;
        Choices rates = new Choices(new String[]{"144 Hz", "165 Hz"},
                Prefs.getPeakRateId(this) == Prefs.RATE_165 ? 1 : 0, index -> {
            Prefs.setPeakRateId(this, index == 1 ? Prefs.RATE_165 : Prefs.RATE_144);
            Controller.changed(this);
            showRate();
        });
        rates.follow((position, lift) -> {
            float p = Math.max(0, Math.min(1, position));
            for (int i = 0; i <= 1; i++) {
                View digits = rate.getChildAt(i);
                float offset = i - p;
                digits.setTranslationY(offset * rate.getHeight() * .85f);
                digits.setAlpha(1 - Math.abs(offset));
            }
            dial.turn(position, lift);
        });
        if (small) {
            choicesBelow(tuning, rates);
        } else {
            peak.addView(rates, dp(168), WRAP_CONTENT);
        }
        divider(tuning, 20);
        LinearLayout idle = item(tuning, R.drawable.ic_timer, "Idle delay", null);
        idle.setMinimumHeight(dp(49));
        int selected = 2;
        for (int i=0; i<DELAYS.length; i++) if (DELAYS[i] == Prefs.getIdleTimeoutMs(this)) selected = i;
        choicesBelow(tuning, new Choices(new String[]{"1 s","1.5 s","2 s","3 s","5 s"}, selected, i -> {
            Prefs.setIdleTimeoutMs(this, DELAYS[i]);
            Controller.changed(this);
        }));
    }

    private void choicesBelow(LinearLayout parent, Choices choices) {
        LinearLayout.LayoutParams lp = full();
        lp.setMargins(dp(14), 0, dp(14), dp(14));
        parent.addView(choices, lp);
    }

    @Override protected void onResume() {
        super.onResume();
        MonitorService.restore(this);
        updateRecording();
        MonitorService.addListener(monitorListener);
        stateListener = Controller.addListener(this::update);
        Controller.refreshPermissions();
        boolean overlay = Settings.canDrawOverlays(this);
        boolean usage = Controller.usage(this);
        boolean pillAllowed = overlay && usage;
        boolean pillChanged = false;
        if (awaitingUsage) {
            awaitingUsage = false;
            if (usage && !overlay) {
                promptOverlayPermission();
            } else {
                pillRequested = usage;
            }
        }
        if (pillRequested && pillAllowed) {
            Prefs.setShowPill(this, true);
            pillChanged = true;
            pillRequested = false;
        } else {
            pillRequested = false;
            if (Prefs.isShowPill(this) && !pillAllowed) {
                Prefs.setShowPill(this, false);
                pillChanged = true;
            }
        }
        pill.setChecked(pillAllowed && Prefs.isShowPill(this));
        if (pillChanged) {
            Controller.changed(this);
        } else {
            Controller.ensureRunning(this);
        }
        showRate();
        boolean all = Prefs.isAllApps(this);
        if (all) {
            int excluded = Prefs.getExcludedApps(this).size();
            appSummary.setText(excluded == 0 ? "All apps" : (usage ? excluded + " excluded" : "Set up"));
        } else {
            int armed = Prefs.getArmedApps(this).size();
            appSummary.setText(!usage ? "Set up" : (armed == 0 ? "0 · Test only" : armed + " selected"));
        }
        update();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putBoolean("pillRequested", pillRequested);
        out.putBoolean("awaitingUsage", awaitingUsage);
        super.onSaveInstanceState(out);
    }

    private void showRate() {
        String hz = String.valueOf(Prefs.rateIdToHz(Prefs.getPeakRateId(this)));
        rate.setContentDescription("Peak rate " + hz + " hertz");
    }

    private void updateRecording() {
        if (isDestroyed() || isFinishing()) return;
        String text = MonitorService.status(this);
        if (!text.contentEquals(recording.getText())) recording.setText(text);
    }

    @Override protected void onPause() {
        MonitorService.removeListener(monitorListener);
        Controller.removeListener(stateListener);
        stateListener = null;
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (overlayDialog != null) {
            overlayDialog.dismiss();
            overlayDialog = null;
        }
        super.onDestroy();
    }

    private void update() {
        if (isDestroyed() || isFinishing()) return;
        boolean on = Prefs.isEnabled(this);
        if (master.isChecked() != on) master.setChecked(on);
        String text = Controller.state(this);
        if (!text.contentEquals(status.getText())) status.setText(text);
        LtpoEngineService engine = LtpoEngineService.getInstance();
        boolean active = on && engine != null && engine.isHolding();
        int nextColor = active ? palette.accent : on && engine != null
                ? palette.idle : palette.secondary;
        if (nextColor != dotColor) {
            dotColor = nextColor;
            dotBg.setColor(nextColor);
        }
    }
}
