package com.ltpo165.app;

import android.app.StatusBarManager;
import android.content.ComponentName;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public class SettingsActivity extends Ui {
    private final ExecutorService probeExecutor = Executors.newSingleThreadExecutor();
    private TextView access, state, stats, displayService, inputMode;
    private LinearLayout precisionCard;
    private LtpoEngineService.StateListener stateListener;
    private boolean usage;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        page("Settings");
        scroll();
        section("Appearance");
        body.addView(new Choices(new String[]{"Dark", "Light", "System"}, Appearance.mode(this), mode -> {
            Appearance.save(this, mode);
            Controller.appearanceChanged();
            if (palette.light != Appearance.light(this)) recreate();
        }), full());
        section("System");
        LinearLayout setup = panel();
        access = link(setup, R.drawable.ic_overlay, "Usage access", "Apply rules to specific apps",
                v -> Controller.usageSettings(this));
        divider(setup, 52);
        link(setup, R.drawable.ic_tileadd, "Quick Settings tile", "Turn dynamic refresh on or off",
                v -> addTile());
        section("Current session");
        LinearLayout session = panel();
        session.setPadding(dp(20), dp(20), dp(20), dp(20));
        state = label("", 18, palette.accent, true);
        session.addView(state);
        gap(session, 8);
        stats = label("", 14, palette.secondary, false);
        stats.setLineSpacing(dp(4), 1);
        session.addView(stats);
        gap(session, 10);
        displayService = label("ColorOS display service  ·  Checking…", 14, palette.secondary, false);
        session.addView(displayService);
        gap(session, 8);
        inputMode = label("", 14, palette.secondary, false);
        session.addView(inputMode);
        precisionCard = panel();
        ((LinearLayout.LayoutParams) precisionCard.getLayoutParams()).topMargin = dp(16);
        LinearLayout steps = column();
        steps.setPadding(dp(18), 0, dp(18), dp(18));
        steps.setVisibility(android.view.View.GONE);
        LinearLayout disclosure = item(precisionCard, R.drawable.ic_motion, "Precision mode",
                "Optional input timing via ADB");
        android.widget.ImageView arrow = icon(R.drawable.ic_chevron, palette.secondary);
        disclosure.addView(arrow, dp(18), dp(18));
        action(disclosure, 0, 0, v -> {
            boolean open = steps.getVisibility() == android.view.View.VISIBLE;
            steps.setVisibility(open ? android.view.View.GONE : android.view.View.VISIBLE);
            arrow.setRotation(open ? 0 : 90);
        });
        precisionCard.addView(steps, full());
        steps.addView(label("The default mode needs no setup. Precision mode reads system diagnostics to detect long drags. DUMP grants broad diagnostic access. Only grant it if you trust this build.", 14, palette.secondary, false));
        gap(steps, 12);
        steps.addView(label("From an authorized ADB connection, run", 14, palette.secondary, false));
        gap(steps, 8);
        TextView command = label("adb shell pm grant com.ltpo165.app android.permission.DUMP", 13, palette.ink, false);
        command.setTypeface(android.graphics.Typeface.MONOSPACE);
        command.setTextIsSelectable(true);
        command.setBackground(fill(palette.well, 12));
        command.setPadding(dp(12), dp(12), dp(12), dp(12));
        steps.addView(command, full());
        gap(steps, 10);
        steps.addView(label("Replace grant with revoke to remove access. Turn debugging off when done.", 14, palette.secondary, false));
        note(body, "The displayed peak is a request. ColorOS chooses the actual rate and can stay above 1 Hz at low brightness.");
        try {
            note(body, "LTPO 165   /   " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName);
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {}
    }

    @Override protected void onResume() {
        super.onResume();
        usage = Controller.usage(this);
        stateListener = Controller.addListener(this::update);
        Controller.refreshPermissions();
        refreshDisplayService();
        update();
    }

    @Override protected void onPause() {
        Controller.removeListener(stateListener);
        stateListener = null;
        super.onPause();
    }

    @Override protected void onDestroy() {
        probeExecutor.shutdownNow();
        super.onDestroy();
    }

    private void refreshDisplayService() {
        if (probeExecutor.isShutdown()) return;
        try {
            probeExecutor.execute(() -> {
                boolean reachable = OplusRateBridge.isServiceReachable();
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    String text = "ColorOS display service  ·  " + (reachable ? "Available" : "Unavailable");
                    if (!text.contentEquals(displayService.getText())) displayService.setText(text);
                });
            });
        } catch (RejectedExecutionException ignored) {}
    }

    private String sessionSummary() {
        LtpoEngineService service = LtpoEngineService.getInstance();
        if (service == null) return "No active session";
        String pkg = service.getCurrentPkg();
        String fg = (pkg != null && !pkg.isEmpty())
                ? pkg
                : (usage ? "Waiting…" : "Needs usage access");
        String scope = Prefs.isAllApps(this)
                ? "All apps"
                : ("Selected only (" + Prefs.getArmedApps(this).size() + ")");
        return service.getSwitchCount() + " requests  ·  " + service.getInteractionCount()
                + " input estimates\nLast event  ·  " + service.getLastTrigger()
                + "\n" + service.brightnessSummary()
                + "\nScope  ·  " + scope
                + "\nForeground  ·  " + fg;
    }

    private static void setIfChanged(TextView view, String text) {
        if (!text.contentEquals(view.getText())) view.setText(text);
    }

    private void update() {
        if (isDestroyed() || isFinishing()) return;
        setIfChanged(access, usage ? "Allowed" : "Optional");
        setIfChanged(state, Controller.state(this));
        setIfChanged(stats, sessionSummary());
        boolean configured = PowerActivityProbe.isConfigured(this);
        boolean precision = PowerActivityProbe.isWorking(this);
        setIfChanged(inputMode, "Input detection  ·  " + (precision ? "Precision" : (configured ? "Precision (recovering)" : "ColorOS VRR")));
        int visibility = configured ? android.view.View.GONE : android.view.View.VISIBLE;
        if (precisionCard.getVisibility() != visibility) precisionCard.setVisibility(visibility);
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
