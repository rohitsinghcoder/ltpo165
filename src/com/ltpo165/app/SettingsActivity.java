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
    private TextView access, state, stats;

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
        access = link(setup, R.drawable.ic_overlay, Controller.ACCESS, "Detect touches to trigger boost",
                v -> Controller.setup(this));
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
        gap(body, 14);
        note(body, "On touch, LTPO 165 requests your peak rate. After the idle delay, ColorOS takes over and can go as low as 1 Hz. The floating indicator shows the controller state.");
        try {
            note(body, "LTPO 165   /   " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName);
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
    }

    @Override protected void onResume() {
        super.onResume();
        Controller.listen(this::update);
        update();
    }

    @Override protected void onPause() {
        Controller.listen(null);
        super.onPause();
    }

    private void update() {
        access.setText(Controller.ready(this) ? "Allowed" : "Set up");
        state.setText(Controller.state(this));
        stats.setText(Controller.session());
    }

    private void addTile() {
        String manual = "Open Quick Settings, tap Edit and add LTPO 165.";
        if (Build.VERSION.SDK_INT >= 33) {
            getSystemService(StatusBarManager.class).requestAddTileService(
                    new ComponentName(this, LtpoTileService.class), "LTPO 165",
                    Icon.createWithResource(this, R.drawable.ic_tile), getMainExecutor(), result -> {
                        String text = result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
                                ? "Tile already added" : result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED
                                ? "Tile added" : manual;
                        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
                    });
        } else Toast.makeText(this, manual, Toast.LENGTH_LONG).show();
    }
}
