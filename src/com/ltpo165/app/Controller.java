package com.ltpo165.app;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.widget.Toast;

final class Controller {
    static final String SETUP = "Enable LTPO 165 in Accessibility";
    static final String ACCESS = "Accessibility";

    static void listen(Runnable callback) {
        LtpoAccessibilityService.setStateListener(callback == null ? null : callback::run);
    }

    static void resume(Context c) {}

    static boolean ready(Context c) { return LtpoAccessibilityService.getInstance() != null; }

    static void setup(Activity a) {
        try {
            a.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(a, SETUP, Toast.LENGTH_LONG).show();
        }
    }

    static void appearanceChanged() {
        LtpoAccessibilityService service = LtpoAccessibilityService.getInstance();
        if (service != null) service.updatePillUi();
    }

    static void changed(Context c) {
        LtpoAccessibilityService service = LtpoAccessibilityService.getInstance();
        if (service != null) service.onConfigChanged();
    }

    static String state(Context c) {
        if (!ready(c) || !Prefs.isEnabled(c)) return "Off · System default";
        LtpoAccessibilityService service = LtpoAccessibilityService.getInstance();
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

    static String session() {
        LtpoAccessibilityService service = LtpoAccessibilityService.getInstance();
        if (service == null) return "No active session";
        return service.getSwitchCount() + " rate changes  ·  " + service.getTouchEventCount()
                + " touches\nLast event  ·  " + service.getLastTrigger()
                + "\nForeground  ·  " + service.getCurrentPkg();
    }
}
