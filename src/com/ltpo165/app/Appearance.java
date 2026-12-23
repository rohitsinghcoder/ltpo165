package com.ltpo165.app;

import android.content.Context;
import android.content.res.Configuration;

/** The activity and overlay service share the same preference, even in separate windows. */
final class Appearance {
    static final int DARK = 0, LIGHT = 1, SYSTEM = 2;
    private static final String KEY = "appearance";

    static int mode(Context context) {
        return Prefs.sp(context).getInt(KEY, DARK);
    }

    static void save(Context context, int mode) {
        Prefs.sp(context).edit().putInt(KEY, mode).apply();
    }

    static boolean light(Context context) {
        int mode = mode(context);
        int night = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == LIGHT || (mode == SYSTEM && night == Configuration.UI_MODE_NIGHT_NO);
    }

    final boolean light;
    final int page, panel, well, ink, secondary, accent, divider, ripple, icon, hero;
    final int switchOff, switchOn, pillBackground, pillBorder, idle, dim;

    Appearance(boolean light) {
        this.light = light;
        page = light ? 0xfff3f3f5 : 0xff0a0a0b;
        panel = light ? 0xffffffff : 0xff1a1a1d;
        well = light ? 0xffeeeef1 : 0xff101012;
        ink = light ? 0xff17171a : 0xfffaf9f7;
        secondary = light ? 0xff5b5b64 : 0xffaeafb6;
        accent = light ? 0xffbd3915 : 0xffff7049;
        divider = light ? 0x1b111119 : 0x19ffffff;
        ripple = light ? 0x17000000 : 0x24ffffff;
        icon = light ? 0xff39393f : 0xffe0dfe3;
        hero = light ? 0xfffffaf6 : 0xff1f1f22;
        switchOff = light ? 0xff87878f : 0xff515158;
        switchOn = light ? 0xffdc441a : 0xffff6036;
        pillBackground = light ? 0xfffffaf6 : 0xff17171a;
        pillBorder = light ? 0x44201d1a : 0x48ffffff;
        idle = light ? 0xff006c49 : 0xff65d9a2;
        dim = light ? 0xff245ba9 : 0xff92bcff;
    }
}
