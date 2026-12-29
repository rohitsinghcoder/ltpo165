package com.ltpo165.app;

public final class MotionFrameWindowTests {
    private static int passed;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        passed++;
    }

    public static void main(String[] args) {
        MotionFrameWindow window = new MotionFrameWindow();
        check(!window.contains(1_000_000_000L), "empty window rejects frame");
        check(!window.contains(-1), "missing timestamp rejected");

        window.scroll(1_000_000_000L);
        check(window.contains(1_050_000_000L), "delayed callback keeps in-window frame");
        check(!window.contains(900_000_000L), "pre-scroll frame not claimed by later callback");
        check(window.contains(968_000_000L), "frame leading scroll callback is included");
        check(!window.contains(967_999_999L), "lead allowance remains bounded");
        check(window.contains(1_125_000_000L), "tail endpoint included");
        check(!window.contains(1_125_000_001L), "frame after tail rejected");

        window.scroll(1_100_000_000L);
        check(window.contains(1_225_000_000L), "continuous scroll extends current burst");
        window.scroll(2_000_000_000L);
        check(window.contains(1_050_000_000L), "delayed prior-burst frame retained");
        check(window.contains(2_050_000_000L), "new burst accepted");

        window.scroll(1_900_000_000L);
        check(!window.contains(1_900_000_000L), "out-of-order scroll cannot rewrite history");
        window.clear();
        check(!window.contains(2_050_000_000L), "pause clears attribution history");

        for (int i = 1; i <= 9; i++) window.scroll(i * 1_000_000_000L);
        check(!window.contains(1_050_000_000L), "history is bounded");
        check(window.contains(9_050_000_000L), "newest burst retained");

        window.clear();
        window.scroll(Long.MAX_VALUE - 10);
        check(window.contains(Long.MAX_VALUE), "tail addition saturates safely");

        System.out.println("ALL " + passed + " MOTION FRAME WINDOW TESTS PASSED!");
    }
}
