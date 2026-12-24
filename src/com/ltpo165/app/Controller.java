package com.ltpo165.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.widget.Toast;

final class Controller {
    static LtpoEngineService.StateListener addListener(Runnable callback) {
        if (callback == null) return null;
        LtpoEngineService.StateListener listener = callback::run;
        LtpoEngineService.addStateListener(listener);
        return listener;
    }

    static void removeListener(LtpoEngineService.StateListener listener) {
        if (listener != null) LtpoEngineService.removeStateListener(listener);
    }

    static boolean usage(Context c) { return LtpoEngineService.hasUsageAccess(c); }

    static void permission(Activity a, String action) {
        Intent screen = new Intent(action, android.net.Uri.parse("package:" + a.getPackageName()));
        try {
            a.startActivity(screen);
        } catch (android.content.ActivityNotFoundException | SecurityException e) {
            try {
                a.startActivity(new Intent(action));
            } catch (android.content.ActivityNotFoundException | SecurityException ignored) {
                Toast.makeText(a, "Open Special app access in Settings and select LTPO 165.",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    static void usageSettings(Activity a) { permission(a, Settings.ACTION_USAGE_ACCESS_SETTINGS); }

    static void appearanceChanged() {
        LtpoEngineService service = LtpoEngineService.getInstance();
        if (service != null) service.updatePillUi();
    }

    static void ensureRunning(Context c) {
        if (Prefs.isEnabled(c) && LtpoEngineService.getInstance() == null) {
            LtpoEngineService.start(c);
        }
    }

    static void refreshPermissions() {
        LtpoEngineService service = LtpoEngineService.getInstance();
        if (service != null) service.refreshPermissionsNow();
    }

    static void changed(Context c) {
        LtpoEngineService service = LtpoEngineService.getInstance();
        if (service != null) service.onConfigChanged();
        else if (Prefs.isEnabled(c)) LtpoEngineService.start(c);
    }

    static String state(Context c) {
        if (!Prefs.isEnabled(c)) return "Off · System default";
        LtpoEngineService service = LtpoEngineService.getInstance();
        if (service == null) return "Starting";
        switch (service.getCurrentState()) {
            case BOOSTED: return "Boost active";
            case PARKED_LTPO: return "Idle · Auto LTPO";
            case GAME_HOLD: return "Game boost";
            case SKIPPED_APP: return "App excluded";
            case DIM_GUARD: return "Low light guard";
            default: return "Standby";
        }
    }

    static String session(Context c) {
        LtpoEngineService service = LtpoEngineService.getInstance();
        if (service == null) return "No active session";
        String pkg = service.getCurrentPkg();
        String fg = (pkg != null && !pkg.isEmpty())
                ? pkg
                : (usage(c) ? "Waiting…" : "Needs usage access");
        String scope = Prefs.isAllApps(c)
                ? "All apps"
                : ("Selected only (" + Prefs.getArmedApps(c).size() + ")");
        return service.getSwitchCount() + " rate changes  ·  " + service.getInteractionCount()
                + " interactions\nLast event  ·  " + service.getLastTrigger()
                + "\nScope  ·  " + scope
                + "\nForeground  ·  " + fg;
    }
}
