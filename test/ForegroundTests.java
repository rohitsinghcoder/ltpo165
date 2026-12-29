package com.ltpo165.app;

import static android.app.usage.UsageEvents.Event.*;

import java.util.Set;

public final class ForegroundTests {
    private static final String GAME = "example.game", BANK = "com.axis.mobile", OTHER = "example.other";
    private static int passed;

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        passed++;
    }

    public static void main(String[] args) {
        ForegroundTracker tracker = new ForegroundTracker();
        check(tracker.beginQuery(40_000, 10_000) == 10_000, "bounded startup history");
        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Main", 123);
        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Main", 40_000);
        check(tracker.currentPackage().isEmpty(), "no identity outside query window");

        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Main", 39_200);
        tracker.onEvent(ACTIVITY_PAUSED, GAME, "Main", 39_300);
        check(GAME.equals(tracker.currentPackage()), "pause alone leaves a visible app");
        tracker.onEvent(ACTIVITY_STOPPED, GAME, "Main", 39_400);
        String unknown = tracker.currentPackage();
        check(unknown.isEmpty(), "last stop drops game without replacement");
        check(!Prefs.eligible(unknown, "self", false, false, false, Set.of(), Set.of(GAME)),
                "stopped game loses selected-only eligibility");
        check(!Prefs.eligible(unknown, "self", false, false, true, Set.of(OTHER), Set.of()),
                "exclusions wait for known identity");
        check(Prefs.eligible(unknown, "self", false, true, true, Set.of(), Set.of()),
                "unrestricted mode still works without usage access");

        check(tracker.beginQuery(40_500, 10_500) == 39_000, "overlap on an empty result");
        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Main", 39_200);
        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Main", 39_400);
        check(tracker.currentPackage().isEmpty(), "old or tied replay cannot resurrect game");
        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Main", 40_100);
        tracker.onEvent(ACTIVITY_STOPPED, GAME, "Main", 39_999);
        check(GAME.equals(tracker.currentPackage()), "late stop doesn't override newer resume");
        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Level", 40_200);
        tracker.onEvent(ACTIVITY_STOPPED, GAME, "Main", 40_300);
        check(GAME.equals(tracker.currentPackage()), "second component still visible");
        tracker.onEvent(ACTIVITY_RESUMED, OTHER, "Floating", 40_310);
        check(tracker.currentPackage().isEmpty(), "ambiguous split screen hides identity");
        tracker.onEvent(ACTIVITY_STOPPED, OTHER, "Floating", 40_320);
        check(GAME.equals(tracker.currentPackage()), "remaining split-screen component restored");
        tracker.onEvent(ACTIVITY_RESUMED, BANK, "Pay", 40_330);
        tracker.onEvent(ACTIVITY_PAUSED, BANK, "Pay", 40_340);
        tracker.onEvent(ACTIVITY_RESUMED, OTHER, "Dialog", 40_350);
        check(tracker.payments.hasActivePaymentActivity(), "guard survives dialog and pause");
        tracker.invalidate(40_500);
        check(tracker.currentPackage().isEmpty() && tracker.payments.hasActivePaymentActivity(),
                "failed query loses eligibility but keeps payment guard");
        tracker.beginQuery(41_000, 11_000);
        tracker.onEvent(ACTIVITY_STOPPED, BANK, "Pay", 40_600);
        tracker.onEvent(ACTIVITY_RESUMED, BANK, "Pay", 40_550);
        check(!tracker.payments.hasActivePaymentActivity(), "stop survives delayed payment replay");

        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Main", 40_700);
        tracker.onEvent(KEYGUARD_SHOWN, null, null, 40_750);
        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Main", 40_700);
        check(tracker.currentPackage().isEmpty(), "lock prevents pre-lock replay");
        tracker.onEvent(ACTIVITY_RESUMED, OTHER, "Main", 40_800);
        check(OTHER.equals(tracker.currentPackage()), "fresh resume after unlock");
        tracker.reset(41_000, 11_000);
        tracker.beginQuery(41_100, 11_100);
        tracker.onEvent(ACTIVITY_RESUMED, OTHER, "Main", 40_800);
        check(tracker.currentPackage().isEmpty(), "permission reset cannot replay old identity");
        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Main", 41_050);
        tracker.beginQuery(49_100, 19_100);
        check(GAME.equals(tracker.currentPackage()), "long-running app survives normal empty poll");
        tracker.beginQuery(90_000, 60_000);
        check(tracker.currentPackage().isEmpty(), "missed interval loses stale app");
        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Main", 89_900);
        check(tracker.beginQuery(70_000, 60_100) == 70_000 && tracker.currentPackage().isEmpty(),
                "backward clock jump invalidates old state");
        tracker.beginQuery(70_200, 60_300);
        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Main", 70_100);
        check(tracker.beginQuery(80_000, 60_400) == 80_000 && tracker.currentPackage().isEmpty(),
                "forward clock jump invalidates old state");
        tracker.beginQuery(81_000, 61_400);
        for (int i = 0; i < 65; i++) tracker.onEvent(ACTIVITY_RESUMED, GAME, "Window" + i, 80_100 + i);
        check(tracker.currentPackage().isEmpty(), "component overflow pauses explicit rules");
        tracker.onEvent(ACTIVITY_RESUMED, BANK, "Pay", 80_500);
        check(tracker.payments.hasActivePaymentActivity(), "overflow still tracks payment windows");
        tracker.payments.clear();
        for (int i = 0; i < 65; i++)
            tracker.payments.onResumed(BANK, "Payment" + i, 81_000 + i);
        check(tracker.payments.hasActivePaymentActivity(), "capacity cannot prove all payments closed");
        tracker.payments.onStopped(BANK, "Payment64", 82_000);
        check(tracker.payments.hasActivePaymentActivity(), "one stop cannot resolve an overflow");
        tracker.reset(83_000, 64_000);
        check(!tracker.payments.hasActivePaymentActivity(), "session reset clears overflow");
        System.out.println("ALL " + passed + " FOREGROUND TESTS PASSED!");
    }
}
