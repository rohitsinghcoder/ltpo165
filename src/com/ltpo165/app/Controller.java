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
        LtpoEngineService service = LtpoEngineService.getInstance();
        if ((Prefs.isEnabled(c) || LtpoEngineService.isReleasePending())
                && (service == null || service.isStopping())) {
            startFromUi(c);
        }
    }

    static void refreshPermissions() {
        LtpoEngineService service = LtpoEngineService.getInstance();
        if (service != null) {
            service.retryBrightnessObserver();
            service.refreshPermissionsNow();
        }
    }

    static void changed(Context c) {
        LtpoEngineService service = LtpoEngineService.getInstance();
        if (service != null && !service.isStopping()) service.onConfigChanged();
        else if (Prefs.isEnabled(c)) startFromUi(c);
        else if (service != null) service.onConfigChanged();
    }

    private static void startFromUi(Context c) {
        if (!LtpoEngineService.start(c)) {
            Prefs.setEnabled(c, false);
            Toast.makeText(c, "Android blocked startup. Try enabling dynamic refresh again.",
                    Toast.LENGTH_LONG).show();
        }
    }

    static String state(Context c) {
        LtpoEngineService service = LtpoEngineService.getInstance();
        if (LtpoEngineService.isReleasePending()) return "Release unconfirmed";
        if (!Prefs.isEnabled(c)) return service == null ? "Off · System" : "Stopping…";
        if (service == null || service.isStopping()) return "Waiting for service";
        switch (service.getCurrentState()) {
            case BOOSTED: return "Boost active";
            case PARKED_LTPO:
                if ("hold-failed".equals(service.getLastTrigger())) return "Boost failed";
                return "System refresh";
            case GAME_HOLD: return "Game boost";
            case SKIPPED_APP: return "App excluded";
            case DIM_GUARD: return "Low light guard";
            case THERMAL_GUARD: return "Thermal guard";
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
        return service.getSwitchCount() + " requests  ·  " + service.getInteractionCount()
                + " input estimates\nLast event  ·  " + service.getLastTrigger()
                + "\n" + service.brightnessSummary()
                + "\nScope  ·  " + scope
                + "\nForeground  ·  " + fg;
    }
}
