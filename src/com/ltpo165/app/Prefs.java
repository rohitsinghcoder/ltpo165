package com.ltpo165.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class Prefs {
    public static final String FILE = "ltpo165_prefs";

    public static final int RATE_120 = 3;
    public static final int RATE_144 = 4;
    public static final int RATE_165 = 7;

    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_ALL_APPS = "all_apps";
    private static final String KEY_PEAK_RATE = "peak_rate_id";
    private static final String KEY_IDLE_MS = "idle_timeout_ms";
    private static final String KEY_SHOW_PILL = "show_pill";
    private static final String KEY_NEVER_PARK_GAMES = "never_park_games";
    private static final String KEY_SKIP_CAMERA = "skip_camera";
    private static final String KEY_LOW_BRIGHT_GUARD = "low_bright_guard";
    private static final String KEY_LOW_BRIGHT_LEVEL = "low_bright_level";
    private static final String KEY_ARMED_APPS = "armed_apps";
    private static final String KEY_EXCLUDED_APPS = "excluded_apps";

    private Prefs() {}

    public static SharedPreferences sp(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context ctx) {
        return sp(ctx).getBoolean(KEY_ENABLED, true);
    }

    public static void setEnabled(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(KEY_ENABLED, v).apply();
    }

    public static boolean isAllApps(Context ctx) {
        return sp(ctx).getBoolean(KEY_ALL_APPS, true);
    }

    public static void setAllApps(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(KEY_ALL_APPS, v).apply();
    }

    public static int getPeakRateId(Context ctx) {
        int id = sp(ctx).getInt(KEY_PEAK_RATE, RATE_165);
        return (id == RATE_144 || id == RATE_165) ? id : RATE_165;
    }

    public static void setPeakRateId(Context ctx, int rateId) {
        sp(ctx).edit().putInt(KEY_PEAK_RATE, rateId).apply();
    }

    public static int rateIdToHz(int rateId) {
        if (rateId == RATE_144) return 144;
        if (rateId == RATE_120) return 120;
        return 165;
    }

    public static long getIdleTimeoutMs(Context ctx) {
        return sp(ctx).getLong(KEY_IDLE_MS, 2000L);
    }

    public static void setIdleTimeoutMs(Context ctx, long ms) {
        sp(ctx).edit().putLong(KEY_IDLE_MS, ms).apply();
    }

    public static boolean isShowPill(Context ctx) {
        return sp(ctx).getBoolean(KEY_SHOW_PILL, true);
    }

    public static void setShowPill(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(KEY_SHOW_PILL, v).apply();
    }

    public static boolean isNeverParkGames(Context ctx) {
        return sp(ctx).getBoolean(KEY_NEVER_PARK_GAMES, true);
    }

    public static void setNeverParkGames(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(KEY_NEVER_PARK_GAMES, v).apply();
    }

    public static boolean isSkipCamera(Context ctx) {
        return sp(ctx).getBoolean(KEY_SKIP_CAMERA, true);
    }

    public static void setSkipCamera(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(KEY_SKIP_CAMERA, v).apply();
    }

    public static boolean isLowBrightGuard(Context ctx) {
        return sp(ctx).getBoolean(KEY_LOW_BRIGHT_GUARD, false);
    }

    public static void setLowBrightGuard(Context ctx, boolean v) {
        sp(ctx).edit().putBoolean(KEY_LOW_BRIGHT_GUARD, v).apply();
    }

    public static int getLowBrightThreshold(Context ctx) {
        return sp(ctx).getInt(KEY_LOW_BRIGHT_LEVEL, 35);
    }

    public static Set<String> getArmedApps(Context ctx) {
        Set<String> s = sp(ctx).getStringSet(KEY_ARMED_APPS, null);
        if (s == null) return new HashSet<>();
        return new HashSet<>(s);
    }

    public static void setArmedApps(Context ctx, Set<String> pkgs) {
        sp(ctx).edit().putStringSet(KEY_ARMED_APPS, new HashSet<>(pkgs)).apply();
    }

    public static Set<String> getExcludedApps(Context ctx) {
        Set<String> s = sp(ctx).getStringSet(KEY_EXCLUDED_APPS, null);
        if (s == null) return new HashSet<>();
        return new HashSet<>(s);
    }

    public static void setExcludedApps(Context ctx, Set<String> pkgs) {
        sp(ctx).edit().putStringSet(KEY_EXCLUDED_APPS, new HashSet<>(pkgs)).apply();
    }

    public static boolean isCameraPackage(String pkg) {
        if (pkg == null) return false;
        return pkg.equals("com.oplus.camera")
                || pkg.equals("com.oneplus.camera")
                || pkg.equals("com.android.camera")
                || pkg.equals("com.android.camera2")
                || pkg.contains(".camera");
    }
}
