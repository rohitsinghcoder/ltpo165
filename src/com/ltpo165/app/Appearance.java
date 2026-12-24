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
    final int selection, switchOff, switchOn, pillBackground, pillBorder, idle, dim;

    Appearance(boolean light) {
        this.light = light;
        page = light ? 0xfff5f4f0 : 0xff101110;
        panel = light ? 0xfffffefa : 0xff1c1d1c;
        well = light ? 0xffefeee9 : 0xff131413;
        selection = light ? 0xffffffff : 0xff373835;
        ink = light ? 0xff21221f : 0xfff4f3ed;
        secondary = light ? 0xff66665f : 0xffafb0aa;
        accent = light ? 0xffaf431b : 0xffff9469;
        divider = light ? 0x2029251e : 0x1cfff9ed;
        ripple = light ? 0x14000000 : 0x1affffff;
        icon = light ? 0xff51524c : 0xffc5c6bf;
        hero = light ? 0xfffffbf3 : 0xff21201e;
        switchOff = light ? 0xff898981 : 0xff5c5d58;
        switchOn = light ? 0xffcd5124 : 0xfff57644;
        pillBackground = light ? 0xfffffaf6 : 0xff171815;
        pillBorder = light ? 0x44201d1a : 0x48ffffff;
        idle = light ? 0xff16704d : 0xff84d7ad;
        dim = light ? 0xff245ba9 : 0xff92bcff;
    }
}
