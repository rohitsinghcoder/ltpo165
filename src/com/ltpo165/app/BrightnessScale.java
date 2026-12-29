package com.ltpo165.app;

import android.content.res.Resources;

/** Shared by the controller and the independent recorder. Values are Settings units, not nits. */
final class BrightnessScale {
    private static BrightnessScale device;
    private volatile int maximum;

    static synchronized BrightnessScale forDevice(Resources resources) {
        if (device == null) {
            int configured = 0;
            try {
                int id = resources.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android");
                if (id != 0) configured = resources.getInteger(id);
            } catch (RuntimeException ignored) {}
            device = new BrightnessScale(configured);
        }
        return device;
    }

    BrightnessScale(int configured) {
        maximum = configured > 0 ? configured : 4095;
    }

    int maximum() { return maximum; }

    // Serialize promotions so a late, smaller observation cannot shrink the other service's scale.
    synchronized int observe(int reading) {
        if (reading > maximum) {
            maximum = reading <= 4095 ? 4095 : reading <= 8191 ? 8191 : reading;
        }
        return maximum;
    }

    static int cutoff(int maximum, int threshold) {
        int level = Math.max(0, Math.min(255, threshold));
        return (int) ((maximum * (long) level + 127L) / 255L);
    }

    static int dim(int reading, int maximum, int threshold) {
        if (reading < 0) return -1;
        return reading < cutoff(maximum, threshold) ? 1 : 0;
    }
}
