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

        // Expanded camera classification (case-insensitive GCam & pro cameras)
        check(Prefs.isCameraPackage("com.google.android.GoogleCamera"), "GCam mixed-case match");
        check(Prefs.isCameraPackage("com.google.android.GoogleCameraEng"), "GCamEng match");
        check(Prefs.isCameraPackage("org.codeaurora.snapcam"), "Snapcam match");
        check(Prefs.isCameraPackage("net.sourceforge.opencamera"), "OpenCamera match");
        check(Prefs.isCameraPackage("com.blackmagicdesign.android.blackmagiccam"), "Blackmagic Camera match");
        check(Prefs.isCameraPackage("com.riseupgames.proshot2"), "ProShot match");
        check(Prefs.isCameraPackage("com.motioncam.pro"), "MotionCam match");
        check(!Prefs.isCameraPackage("com.whatsapp"), "non-camera excluded");

        // Expanded Indian banking/UPI/brokerage/identity packages
        String[] extraPayments = {
            "com.nextbillion.groww", "com.zerodha.kite3", "com.zerodha.coin",
            "com.digilocker.android", "in.gov.uidai.mAadhaarPlus", "com.paytmmoney",
            "com.icici.direct", "com.kotak.neo", "in.upstox.app", "in.upstox.pro",
            "com.msf.angelmobile", "in.indwealth", "com.dhan.live", "com.sbi.yonobusiness",
            "com.infrasoft.uboi", "com.boi.ua.android", "com.iexceed.ib.indsmart",
            "com.fss.iob6", "com.snapwork.IDBI", "com.iexceed.appzillon.ippbMB",
            "com.federal.fedbook", "com.fss.pnbpsp", "org.altruist.BajajExperia",
            "com.jio.jiofinance", "com.tatadigital.tcp", "com.cheq.android",
            "com.popclub.android", "com.samsung.android.spaymini"
        };
        for (String p : extraPayments) check(Prefs.isPaymentPackage(p), "expanded payment pkg: " + p);

        // Component-level payment detection (WhatsApp Pay / NPCI UPI PIN inside non-banking apps)
        check(!Prefs.isPaymentComponent("com.whatsapp", "com.whatsapp.Conversation"),
                "WhatsApp chat stays eligible");
        check(Prefs.isPaymentComponent("com.whatsapp", "com.whatsapp.payments.ui.IndiaUpiSendPaymentActivity"),
                "WhatsApp Pay component protected");
        check(!Prefs.isPaymentComponent("in.amazon.mShop.android.shopping", "com.amazon.mShop.home.HomeActivity"),
                "Amazon shopping stays eligible");
        check(Prefs.isPaymentComponent("in.amazon.mShop.android.shopping",
                "org.npci.upi.security.pinactivitycomponent.GetCredential"),
                "NPCI UPI PIN component protected");
        check(Prefs.isPaymentComponent("com.flipkart.android", "com.flipkart.INDIAUPI.PinActivity"),
                "case-insensitive indiaupi component protected");
        check(Prefs.isPaymentComponent(BANK, null), "banking pkg without class still protected");

        // In-app UPI PIN inside WhatsApp triggers PaymentTracker without breaking chat
        tracker.beginQuery(84_000, 65_000);
        tracker.onEvent(ACTIVITY_RESUMED, "com.whatsapp", "com.whatsapp.Conversation", 83_100);
        check(!tracker.payments.hasActivePaymentActivity() && "com.whatsapp".equals(tracker.currentPackage()),
                "WhatsApp chat is not payment");
        tracker.onEvent(ACTIVITY_RESUMED, "com.whatsapp", "org.npci.upi.security.pinactivitycomponent.GetCredential", 83_200);
        check(tracker.payments.hasActivePaymentActivity(), "in-app NPCI UPI screen activates payment guard");
        tracker.onEvent(ACTIVITY_STOPPED, "com.whatsapp", "org.npci.upi.security.pinactivitycomponent.GetCredential", 83_300);
        check(!tracker.payments.hasActivePaymentActivity() && "com.whatsapp".equals(tracker.currentPackage()),
                "closing UPI screen restores WhatsApp chat");

        // ACTIVITY_DESTROYED (24) cleans up crashed activities in ForegroundTracker & PaymentTracker
        int destroyedEvent = ForegroundTracker.EVENT_ACTIVITY_DESTROYED;
        tracker.reset(85_000, 66_000);
        tracker.beginQuery(86_000, 67_000);
        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Main", 85_100);
        check(GAME.equals(tracker.currentPackage()), "resumed before crash");
        tracker.onEvent(destroyedEvent, GAME, "Main", 85_200);
        check(tracker.currentPackage().isEmpty(), "ACTIVITY_DESTROYED clears crashed foreground activity");
        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Main", 85_100);
        check(tracker.currentPackage().isEmpty(), "replayed resume cannot resurrect destroyed activity");
        // Tied timestamp: ACTIVITY_DESTROYED wins over ACTIVITY_RESUMED
        tracker.onEvent(ACTIVITY_RESUMED, GAME, "Main", 85_300);
        tracker.onEvent(destroyedEvent, GAME, "Main", 85_300);
        check(tracker.currentPackage().isEmpty(), "tied ACTIVITY_DESTROYED beats ACTIVITY_RESUMED");
        // Crashed payment component clears PaymentTracker
        tracker.onEvent(ACTIVITY_RESUMED, "com.whatsapp", "com.whatsapp.payments.ui.IndiaUpiPinActivity", 85_400);
        check(tracker.payments.hasActivePaymentActivity(), "payment active before crash");
        tracker.onEvent(destroyedEvent, "com.whatsapp", "com.whatsapp.payments.ui.IndiaUpiPinActivity", 85_500);
        check(!tracker.payments.hasActivePaymentActivity(), "ACTIVITY_DESTROYED clears crashed payment activity");
        tracker.onEvent(ACTIVITY_RESUMED, "com.whatsapp", "com.whatsapp.payments.ui.IndiaUpiPinActivity", 85_400);
        check(!tracker.payments.hasActivePaymentActivity(), "replayed resume cannot resurrect destroyed payment");

        System.out.println("ALL " + passed + " FOREGROUND TESTS PASSED!");
    }
}
