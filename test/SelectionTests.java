package com.ltpo165.app;

public final class SelectionTests {
    private static int passed;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        passed++;
    }

    public static void main(String[] args) {
        SelectionMotion m = new SelectionMotion();
        m.snap(2);
        long adjacent = m.aim(1);
        m.at(0);
        check(m.position == 2 && m.lift == 0, "stationary at takeoff");
        m.at(.32f);
        check(m.position < 2 && m.position > 1 && m.lift > .95f, "rises during travel");
        float x = m.position, h = m.lift, w = m.stretch;
        long across = m.aim(4);
        m.at(0);
        check(m.position == x && m.lift == h && m.stretch == w, "retarget without jumping");
        check(across > adjacent && across < 400, "travel duration bounded");
        m.at(.78f);
        check(m.position > 4 && m.position < 4.03f && m.lift < 0, "brief landing compression");
        m.at(1);
        check(m.position == 4 && m.stretch == 0 && m.lift == 0, "exact landing");
        m.snap(1);
        m.lift = .8f;
        m.aim(1);
        m.at(.2f);
        check(m.position == 1 && m.lift < .8f && m.lift > 0, "settle after drag");
        m.at(1);
        check(m.position == 1 && m.lift == 0, "drag lands");
        System.out.println("ALL " + passed + " SELECTION TESTS PASSED!");
    }
}
