package com.ltpo165.app;

import android.content.Intent;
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
    private TextView rate, status, appSummary;
    private View dot;
    private Toggle master, pill;
    private boolean pillRequested;
    private LtpoEngineService.StateListener stateListener;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        pillRequested = saved != null && saved.getBoolean("pillRequested");
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.ic_mark);
        header.addView(mark, dp(32), dp(32));
        TextView title = label("LTPO 165", 23, palette.ink, true);
        title.setPadding(dp(10), 0, 0, 0);
        header.addView(title, weight());
        header.addView(iconButton(R.drawable.ic_settings, "Settings",
                v -> startActivity(new Intent(this, SettingsActivity.class))));
        scroll();
        hero();
        gap(body, 14);
        controls();
        gap(body, 14);
        LinearLayout rules = panel();
        appSummary = link(rules, R.drawable.ic_apps, "App rules", null,
                v -> startActivity(new Intent(this, AppsActivity.class)));
        divider(rules, 58);
        pill = toggle(rules, R.drawable.ic_pill, "Floating indicator", null, false, checked -> {
            if (checked && !Settings.canDrawOverlays(this)) {
                pillRequested = true;
                pill.setChecked(false);
                Controller.permission(this, Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
                return;
            }
            if (checked && !Controller.usage(this)) {
                pillRequested = true;
                pill.setChecked(false);
                android.widget.Toast.makeText(this,
                        "Allow Usage access so the indicator auto-hides over banking & UPI apps.",
                        android.widget.Toast.LENGTH_LONG).show();
                Controller.usageSettings(this);
                return;
            }
            Prefs.setShowPill(this, checked);
            Controller.changed(this);
        });
        divider(rules, 58);
        toggle(rules, R.drawable.ic_moon, "Low light guard", "Use system refresh when dim",
                Prefs.isLowBrightGuard(this),
                checked -> { Prefs.setLowBrightGuard(this, checked); Controller.changed(this); });
        gap(body, 14);
        link(panel(), R.drawable.ic_motion, "Motion test", "Swipe to test the idle delay",
                v -> startActivity(new Intent(this, MotionActivity.class)));
    }

    private void hero() {
        FrameLayout hero = new FrameLayout(this);
        hero.setBackground(fill(palette.hero, 28));
        hero.setClipToOutline(true);
        hero.addView(new Ribbon(this, palette.light), MATCH_PARENT, MATCH_PARENT);
        LinearLayout box = column();
        box.setPadding(dp(22), dp(12), dp(22), dp(22));
        LinearLayout top = row();
        top.setMinimumHeight(dp(50));
        top.addView(label("Dynamic refresh", 18, palette.ink, true), weight());
        master = attachToggle(top, "Dynamic refresh", false, checked -> {
            Prefs.setEnabled(this, checked);
            Controller.changed(this);
            update();
        });
        box.addView(top, full());
        gap(box, 8);
        LinearLayout figure = row();
        figure.setGravity(Gravity.BOTTOM);
        rate = label("", 92, palette.ink, false);
        rate.setLetterSpacing(-.07f);
        rate.setSingleLine();
        float width = getResources().getConfiguration().screenWidthDp;
        rate.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, Math.min(92, width * .225f));
        figure.addView(rate, WRAP_CONTENT, WRAP_CONTENT);
        TextView units = label("Hz", 26, palette.ink, false);
        units.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, Math.min(26, width * .065f));
        units.setPadding(dp(10), 0, 0, dp(13));
        figure.addView(units);
        box.addView(figure);
        gap(box, 6);
        LinearLayout line = row();
        dot = new View(this);
        line.addView(dot, dp(8), dp(8));
        status = label("", 14, palette.icon, true);
        status.setPadding(dp(9), 0, 0, 0);
        // Wrap larger accessibility text before the wave reaches the status line.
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
        if (small) {
            choicesBelow(tuning, rates);
        } else {
            peak.addView(rates, dp(178), WRAP_CONTENT);
        }
        divider(tuning, 20);
        LinearLayout idle = item(tuning, R.drawable.ic_timer, "Idle delay", null);
        idle.setMinimumHeight(dp(54));
        int selected = 2;
        for (int i=0; i<DELAYS.length; i++) if (DELAYS[i] == Prefs.getIdleTimeoutMs(this)) selected = i;
        choicesBelow(tuning, new Choices(new String[]{"1 s","1.5 s","2 s","3 s","5 s"}, selected, i -> {
            Prefs.setIdleTimeoutMs(this, DELAYS[i]);
            Controller.changed(this);
        }));
    }

    private void choicesBelow(LinearLayout parent, Choices choices) {
        LinearLayout.LayoutParams lp = full();
        lp.setMargins(dp(16), 0, dp(16), dp(16));
        parent.addView(choices, lp);
    }

    @Override protected void onResume() {
        super.onResume();
        Controller.refreshPermissions();
        stateListener = Controller.addListener(this::update);
        boolean overlay = Settings.canDrawOverlays(this);
        boolean usage = Controller.usage(this);
        boolean pillAllowed = overlay && usage;
        boolean pillChanged = false;
        if (pillRequested && pillAllowed) {
            Prefs.setShowPill(this, true);
            pillChanged = true;
            pillRequested = false;
        } else if (pillRequested && overlay && !usage) {
            // Keep pillRequested while guiding user through the second permission step.
            pill.setChecked(false);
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
        super.onSaveInstanceState(out);
    }

    private void showRate() {
        String hz = String.valueOf(Prefs.rateIdToHz(Prefs.getPeakRateId(this)));
        rate.setText(hz);
        rate.setContentDescription("Peak rate " + hz);
    }

    @Override protected void onPause() {
        Controller.removeListener(stateListener);
        stateListener = null;
        super.onPause();
    }

    private void update() {
        if (isDestroyed() || isFinishing()) return;
        boolean on = Prefs.isEnabled(this);
        if (master.isChecked() != on) master.setChecked(on);
        String text = Controller.state(this);
        if (!text.contentEquals(status.getText())) {
            status.setText(text);
            dot.setBackground(fill(on ? palette.accent : palette.secondary, 4));
        }
    }
}
