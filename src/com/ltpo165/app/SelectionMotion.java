package com.ltpo165.app;

/** The highlight travels in option units. Each tap starts at the last rendered pose. */
final class SelectionMotion {
    float position, lift, stretch;
    private float start, startLift, startStretch, target;

    void snap(float index) {
        position = target = index;
        lift = stretch = 0;
    }

    long aim(int index) {
        start = position;
        startLift = lift;
        startStretch = stretch;
        target = index;
        return 295L + Math.round(24f * Math.min(3f, Math.abs(index - position)));
    }

    private static float smooth(float t) {
        t = Math.min(1, Math.max(0, t));
        return t * t * (3 - 2 * t);
    }

    void at(float t) {
        if (t >= 1) {
            snap(target);
            return;
        }
        float distance = target - start;
        float travel = smooth(t / .78f);
        float settle = smooth((t - .78f) / .22f);
        float amplitude = Math.min(1f, Math.abs(distance));
        float overshoot = Math.max(-.021f, Math.min(.021f, distance * .021f));
        position = start + distance * travel + overshoot * (travel - settle);
        // Rise before the midpoint, compress briefly at contact, then settle.
        float rise = smooth(t / .32f);
        float drop = smooth((t - .32f) / .46f);
        float release = 1 - smooth(t / .38f);
        lift = startLift * (1 - rise) + amplitude * (rise - drop - .12f * (drop - settle));
        stretch = startStretch * release + amplitude * (smooth(t / .38f) - drop - .28f * (drop - settle));
    }
}
