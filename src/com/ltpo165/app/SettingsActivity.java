package com.ltpo165.app;

import android.app.StatusBarManager;
import android.content.ComponentName;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class SettingsActivity extends Ui {
    private TextView access, state, stats, inputMode;
    private LinearLayout precisionCard;
    private LtpoEngineService.StateListener stateListener;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        page("Settings");
        scroll();
        LinearLayout theme = panel();
        theme.setPadding(dp(16), dp(16), dp(16), dp(16));
        theme.addView(label("Appearance", 18, palette.ink, true));
        gap(theme, 12);
        theme.addView(new Choices(new String[]{"Dark", "Light", "System"}, Appearance.mode(this), mode -> {
            Appearance.save(this, mode);
            Controller.appearanceChanged();
            if (palette.light != Appearance.light(this)) recreate();
        }), full());
        gap(body, 16);
        LinearLayout setup = panel();
        access = link(setup, R.drawable.ic_overlay, "Usage access", "Apply rules to specific apps",
                v -> Controller.usageSettings(this));
        divider(setup, 58);
        link(setup, R.drawable.ic_tileadd, "Quick Settings tile", "Switch refresh modes from the shade",
                v -> addTile());
        gap(body, 18);
        LinearLayout session = panel();
        session.setPadding(dp(20), dp(20), dp(20), dp(20));
        session.addView(label("Controller status", 18, palette.ink, true));
        gap(session, 12);
        state = label("", 16, palette.accent, true);
        session.addView(state);
        gap(session, 8);
        stats = label("", 14, palette.secondary, false);
        stats.setLineSpacing(dp(4), 1);
        session.addView(stats);
        gap(session, 10);
        session.addView(label("ColorOS display service  ·  " +
                (OplusRateBridge.isServiceReachable() ? "Available" : "Unavailable"), 14, palette.secondary, false));
        gap(session, 8);
        inputMode = label("", 14, palette.secondary, false);
        session.addView(inputMode);
        precisionCard = panel();
        ((LinearLayout.LayoutParams) precisionCard.getLayoutParams()).topMargin = dp(16);
        precisionCard.setPadding(dp(20), dp(16), dp(20), dp(16));
        precisionCard.addView(label("Precision mode", 17, palette.ink, true));
        gap(precisionCard, 8);
        precisionCard.addView(label("Optional. ColorOS VRR works without setup. For continuous drag and low-light touch precision, temporarily enable \"Disable system optimisation\" (or \"Disable permission monitoring\" on older ColorOS) in Developer Options, run once via ADB, then turn it and Developer Options back off for banking apps:", 14, palette.secondary, false));
        gap(precisionCard, 12);
        TextView command = label("adb shell pm grant com.ltpo165.app android.permission.DUMP", 13, palette.ink, false);
        command.setTypeface(android.graphics.Typeface.MONOSPACE);
        command.setTextIsSelectable(true);
        precisionCard.addView(command);
        gap(body, 14);
        note(body, "On touch, LTPO 165 requests your peak rate. After the idle delay, ColorOS takes over and can go as low as 1 Hz. The floating indicator shows the controller state.");
        try {
            note(body, "LTPO 165   /   " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName);
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
    }

    @Override protected void onResume() {
        super.onResume();
        Controller.refreshPermissions();
        stateListener = Controller.addListener(this::update);
        update();
    }

    @Override protected void onPause() {
        Controller.removeListener(stateListener);
        stateListener = null;
        super.onPause();
    }

    private void update() {
        if (isDestroyed() || isFinishing()) return;
        access.setText(Controller.usage(this) ? "Allowed" : "Optional");
        state.setText(Controller.state(this));
        stats.setText(Controller.session(this));
        boolean configured = PowerActivityProbe.isConfigured(this);
        boolean precision = PowerActivityProbe.isWorking(this);
        inputMode.setText("Input detection  ·  " + (precision ? "Precision" : (configured ? "Precision (recovering)" : "ColorOS VRR")));
        precisionCard.setVisibility(configured ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    private void addTile() {
        String manual = "Open Quick Settings, tap Edit and add LTPO 165.";
        StatusBarManager sbm = Build.VERSION.SDK_INT >= 33 ? getSystemService(StatusBarManager.class) : null;
        if (sbm != null) {
            sbm.requestAddTileService(
                    new ComponentName(this, LtpoTileService.class), "LTPO 165",
                    Icon.createWithResource(this, R.drawable.ic_tile), getMainExecutor(), result -> {
                        if (isDestroyed() || isFinishing()) return;
                        String text = result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
                                ? "Tile already added" : result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED
                                ? "Tile added" : manual;
                        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
                    });
        } else Toast.makeText(this, manual, Toast.LENGTH_LONG).show();
    }
}
