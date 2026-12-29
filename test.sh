#!/usr/bin/env bash
set -euo pipefail

PROJ="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}"
if [ -f "$SDK/platforms/android-36/android.jar" ]; then
  ANDROID_JAR="$SDK/platforms/android-36/android.jar"
else
  ANDROID_JAR="$(find "$SDK/platforms" -maxdepth 2 -name 'android.jar' 2>/dev/null | sort -V | tail -n 1)"
fi
[ -f "${ANDROID_JAR:-}" ] || { echo "ERROR: android.jar not found under $SDK/platforms" >&2; exit 1; }

OUT="$PROJ/build/unit_test"
rm -rf "$OUT"
mkdir -p "$OUT/src/com/ltpo165/app" "$OUT/classes"

cat > "$OUT/src/com/ltpo165/app/EngineUnitTests.java" << 'JAVA'
package com.ltpo165.app;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import android.app.usage.UsageEvents;
import static com.ltpo165.app.OplusRateBridge.*;

public final class EngineUnitTests {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void checkClose(float a, float b, String msg) {
        if (Math.abs(a - b) > 0.01f) {
            throw new AssertionError("FAIL: " + msg + " (expected " + b + ", got " + a + ")");
        }
        passed++;
    }

    public static void main(String[] args) {
        // 1. OplusVrrBridge.parseMiddleFloat & parseSnapshot
        checkClose(OplusVrrBridge.parseMiddleFloat("21_60.000000_120.000008"), 60f, "60Hz");
        checkClose(OplusVrrBridge.parseMiddleFloat("21_120.000000_120.000008"), 120f, "120Hz");
        checkClose(OplusVrrBridge.parseMiddleFloat("21_165.000000_165.000000"), 165f, "165Hz");
        checkClose(OplusVrrBridge.parseMiddleFloat("29_55.5_165.0"), 55.5f, "55.5Hz");
        check(OplusVrrBridge.parseMiddleFloat("bad") < 0f, "malformed");
        check(OplusVrrBridge.parseMiddleFloat("21_NaN_120") < 0f, "NaN");
        check(OplusVrrBridge.parseMiddleFloat("21_99999999_120") < 0f, "overflow");
        check(OplusVrrBridge.parseMiddleFloat("") < 0f, "empty");
        check(OplusVrrBridge.parseMiddleFloat(null) < 0f, "null");

        OplusVrrBridge.Snapshot snap = new OplusVrrBridge.Snapshot();
        check(OplusVrrBridge.parseSnapshot("29_120.000000_120.000008", snap), "snap 29");
        check(snap.reason == 29, "reason 29");
        checkClose(snap.renderHz, 120f, "snap render 120");
        checkClose(snap.modeHz, 120f, "snap mode 120");

        check(OplusVrrBridge.parseSnapshot("21_165.000000_165.000000", snap), "snap 21/165");
        check(snap.reason == 21, "reason 21");
        checkClose(snap.renderHz, 165f, "snap render 165");
        checkClose(snap.modeHz, 165f, "snap mode 165");

        check(!OplusVrrBridge.parseSnapshot("21_0.0_120.0", snap), "reject zero renderHz");
        check(!OplusVrrBridge.parseSnapshot("_120.0_120.0", snap), "reject missing reason");

        // 2. PowerActivityProbe byte-level extraction & denial check
        byte[] exLine = "    mLastUserActivityTime(excludingAttention)=123456789 (120 ms ago)"
                .getBytes(StandardCharsets.US_ASCII);
        check(PowerActivityProbe.extractPositiveLong(exLine, exLine.length, PowerActivityProbe.KEY_EXCLUDING) == 123456789L,
                "extract excludingAttention");

        byte[] plainLine = "    mLastUserActivityTime=987654321".getBytes(StandardCharsets.US_ASCII);
        check(PowerActivityProbe.extractPositiveLong(plainLine, plainLine.length, PowerActivityProbe.KEY_PLAIN) == 987654321L,
                "extract plain");

        byte[] noChangeLine = "    mLastUserActivityTimeNoChangeLights=555555".getBytes(StandardCharsets.US_ASCII);
        check(PowerActivityProbe.extractPositiveLong(noChangeLine, noChangeLine.length, PowerActivityProbe.KEY_PLAIN) == -1L,
                "ignore NoChangeLights");

        byte[] suffixLine = "    foo_mLastUserActivityTime=555555".getBytes(StandardCharsets.US_ASCII);
        check(PowerActivityProbe.extractPositiveLong(suffixLine, suffixLine.length, PowerActivityProbe.KEY_PLAIN) == -1L,
                "ignore identifier suffix");

        byte[] zeroLine = "    mLastUserActivityTime(excludingAttention)=0".getBytes(StandardCharsets.US_ASCII);
        check(PowerActivityProbe.extractPositiveLong(zeroLine, zeroLine.length, PowerActivityProbe.KEY_EXCLUDING) == -1L,
                "reject zero");

        byte[] overflowLine = "    mLastUserActivityTime=999999999999999999999999".getBytes(StandardCharsets.US_ASCII);
        check(PowerActivityProbe.extractPositiveLong(overflowLine, overflowLine.length, PowerActivityProbe.KEY_PLAIN) == -1L,
                "reject overflow");

        byte[] deniedLine = "Permission Denial: can't dump PowerManager from pid=1234".getBytes(StandardCharsets.US_ASCII);
        check(PowerActivityProbe.containsBytes(deniedLine, deniedLine.length, PowerActivityProbe.KEY_DENIED),
                "detect Permission Denial");

        // 3. Prefs payment & camera classification
        String[] payments = {
            "com.google.android.apps.nbu.paisa.user",
            "com.axis.mobile",
            "com.axis.netsecure",
            "com.snapwork.hdfc",
            "com.sbi.lotusintouch",
            "com.sbicard.android",
            "com.csam.icici.bank.imobile",
            "com.msf.kbank.mobile",
            "com.phonepe.app",
            "com.phonepe.app.business",
            "net.one97.paytm",
            "com.revolut.revolut",
            "com.some.randombank.app"
        };
        for (String p : payments) check(Prefs.isPaymentPackage(p), "payment: " + p);

        String[] nonPayments = {
            "com.android.chrome",
            "com.instagram.android",
            "com.google.android.youtube",
            "com.whatsapp",
            "com.ltpo165.app",
            "",
            null
        };
        for (String p : nonPayments) check(!Prefs.isPaymentPackage(p), "non-payment: " + p);

        check(Prefs.isCameraPackage("com.oplus.camera"), "oplus camera");
        check(Prefs.isCameraPackage("com.oneplus.camera"), "oneplus camera");
        check(!Prefs.isCameraPackage("com.instagram.android"), "non-camera");

        // 4. PaymentTracker split-screen & overlap-window idempotency
        PaymentTracker pt = new PaymentTracker();
        check(!pt.hasActivePaymentActivity(), "initially empty");
        pt.onResumed("com.axis.mobile", "MainActivity", 1000L);
        check(pt.hasActivePaymentActivity(), "active on resume");
        // Another non-payment app opens in split-screen / OTP overlay -> bank still active!
        pt.onResumed("com.google.android.apps.messaging", "OtpDialog", 1500L);
        check(pt.hasActivePaymentActivity(), "stays active across non-payment resume");
        // Bank stops at 2000L
        pt.onStopped("com.axis.mobile", "MainActivity", 2000L);
        check(!pt.hasActivePaymentActivity(), "inactive after stop");
        // Overlap-window replays older RESUMED (1000L) AFTER STOP (2000L): must remain inactive!
        pt.onResumed("com.axis.mobile", "MainActivity", 1000L);
        check(!pt.hasActivePaymentActivity(), "idempotent against replayed older resume");
        // Fresh resume at 3000L re-activates
        pt.onResumed("com.google.android.apps.nbu.paisa.user", "Home", 3000L);
        check(pt.hasActivePaymentActivity(), "fresh resume activates");
        pt.clear();
        check(!pt.hasActivePaymentActivity(), "clear resets on screen-off");

        // Resume, pause (still visible under a dialog), then disappear.
        pt.onEvent(UsageEvents.Event.ACTIVITY_RESUMED, "com.axis.mobile", "Pay", 4000L);
        pt.onEvent(UsageEvents.Event.ACTIVITY_PAUSED, "com.axis.mobile", "Pay", 4100L);
        pt.onEvent(UsageEvents.Event.ACTIVITY_RESUMED, "com.android.systemui", "Auth", 4200L);
        check(pt.hasActivePaymentActivity(), "pause is not proof of invisibility");
        pt.onEvent(UsageEvents.Event.ACTIVITY_STOPPED, "com.axis.mobile", "Pay", 4300L);
        check(!pt.hasActivePaymentActivity(), "stop clears visible guard");
        pt.onEvent(UsageEvents.Event.ACTIVITY_RESUMED, "com.axis.mobile", "Pay", 4000L);
        check(!pt.hasActivePaymentActivity(), "overlap remains idempotent");

        Set<String> none = Set.of(), camera = Set.of("com.oplus.camera");
        check(Prefs.eligible("", "self", false, true, true, none, none), "unrestricted without usage");
        check(!Prefs.eligible("", "self", false, true, true, camera, none), "honor exclusions without usage");
        check(!Prefs.eligible("", "self", false, false, false, none, none), "selected needs usage");
        check(Prefs.eligible("self", "self", false, true, false, none, none), "test app");
        check(!Prefs.eligible("com.oplus.camera", "self", false, true, false, none, camera), "skip priority");
        check(Prefs.eligible("com.oplus.camera", "self", false, false, false, none, camera), "camera allowed");
        check(!Prefs.eligible("other", "self", true, false, true, none, none), "payment overlay wins");

        class FakeTransport implements DisplayVote.Transport {
            int highResult = 1, standardResult = 1;
            final int[] replies;
            int count;
            String calls = "";
            FakeTransport(int... replies) { this.replies = replies; }
            public int request(boolean high, boolean enable, int rate) {
                calls += (high ? "H" : "S") + (enable ? rate : "-");
                if (replies.length != 0) return replies[count++];
                return high ? highResult : standardResult;
            }
        }
        FakeTransport fake = new FakeTransport();
        DisplayVote vote = new DisplayVote(fake);
        check(vote.release() && fake.calls.isEmpty(), "no unknown vote released");
        check(vote.hold(7), "high priority hold");
        fake.highResult = -1;
        check(!vote.hold(4) && fake.calls.equals("H7H4"), "failed in-place change keeps route");
        check(!vote.release(), "IPC failure needs retry");
        fake.highResult = 0;
        check(!vote.release(), "refusal needs retry");
        fake.highResult = 1;
        check(vote.release() && fake.calls.equals("H7H4H-H-H-"), "release retries same route");
        fake.calls = "";
        fake.highResult = 0;
        check(vote.hold(7) && fake.calls.equals("H7S7"), "denial falls back");
        check(vote.hold(4) && fake.calls.equals("H7S7S4"), "legacy rate change stays legacy");
        fake.standardResult = 0;
        check(!vote.release(), "legacy refusal needs retry");
        fake.standardResult = 1;
        check(vote.release() && fake.calls.equals("H7S7S4S-S-"), "retry legacy release");
        fake.calls = "";
        check(vote.hold(7) && fake.calls.equals("S7"), "remember high priority denial");
        check(vote.release() && vote.release() && fake.calls.equals("S7S-"), "idempotent release");

        fake.calls = "";
        fake.highResult = -1;
        vote = new DisplayVote(fake);
        check(!vote.hold(7) && fake.calls.equals("H7"), "lost reply must not open a second vote");
        fake.highResult = 1;
        check(vote.release() && fake.calls.equals("H7H-"), "clean up possible high vote");
        fake.calls = "";
        fake.highResult = 0;
        fake.standardResult = -1;
        check(!vote.hold(7) && fake.calls.equals("H7S7"), "lost legacy reply");
        fake.standardResult = 1;
        check(vote.release() && fake.calls.equals("H7S7S-"), "clean up possible legacy vote");

        int missing = transact(null, null, true, true, 7);
        check(missing == RESULT_NOT_SENT, "null lookup never reaches Binder");
        fake = new FakeTransport(missing, RESULT_OK, missing, missing, RESULT_OK);
        vote = withRetry(fake);
        check(!vote.hold(7) && vote.release() && fake.calls.equals("H7"),
                "unsent hold needs neither fallback nor cleanup");
        check(vote.hold(7) && !vote.hold(4), "unsent rate change fails");
        check(!vote.release() && vote.release() && fake.calls.equals("H7H7H4H-H-"),
                "missing service cannot clear a previous hold");

        fake = new FakeTransport(RESULT_IPC_ERROR, RESULT_REFUSED, RESULT_OK);
        vote = withRetry(fake);
        check(!vote.hold(7) && fake.calls.equals("H7H7"), "retry denial cannot permit fallback");
        check(vote.release() && fake.calls.equals("H7H7H-"), "release uncertain high vote");

        fake = new FakeTransport(RESULT_REFUSED, missing, RESULT_IPC_ERROR, missing, RESULT_OK);
        vote = withRetry(fake);
        check(!vote.hold(7) && vote.release() && fake.calls.equals("H7S7"), "unsent legacy hold");
        check(!vote.hold(4) && vote.release() && fake.calls.equals("H7S7S4S4S-"),
                "missing retry cannot clear an uncertain legacy hold");

        fake = new FakeTransport(RESULT_IPC_ERROR, RESULT_OK, RESULT_IPC_ERROR, RESULT_REFUSED, RESULT_OK);
        vote = withRetry(fake);
        check(vote.hold(7) && !vote.release() && vote.release() && fake.calls.equals("H7H7H-H-H-"),
                "only a confirmed retry resolves uncertainty");

        System.out.println("ALL " + passed + " ENGINE UNIT TESTS PASSED!");
    }
}
JAVA

javac --release 11 -cp "$ANDROID_JAR" -d "$OUT/classes" \
  "$PROJ/src/com/ltpo165/app/DisplayVote.java" \
  "$PROJ/src/com/ltpo165/app/DisplayOwner.java" \
  "$PROJ/test/DisplayOwnerTests.java" \
  "$PROJ/src/com/ltpo165/app/TileRecovery.java" \
  "$PROJ/test/TileRecoveryTests.java" \
  "$PROJ/src/com/ltpo165/app/OplusRateBridge.java" \
  "$PROJ/src/com/ltpo165/app/OplusVrrBridge.java" \
  "$PROJ/src/com/ltpo165/app/OplusOifaceBridge.java" \
  "$PROJ/test/TelemetryTests.java" \
  "$PROJ/src/com/ltpo165/app/BrightnessScale.java" \
  "$PROJ/src/com/ltpo165/app/ParkedGpu.java" \
  "$PROJ/src/com/ltpo165/app/ThermalGuard.java" \
  "$PROJ/test/DisplayGuardTests.java" \
  "$PROJ/src/com/ltpo165/app/PowerDumpParser.java" \
  "$PROJ/src/com/ltpo165/app/PowerProbeHealth.java" \
  "$PROJ/src/com/ltpo165/app/PowerActivityProbe.java" \
  "$PROJ/test/PowerDumpTests.java" \
  "$PROJ/src/com/ltpo165/app/Prefs.java" \
  "$PROJ/src/com/ltpo165/app/PaymentTracker.java" \
  "$PROJ/src/com/ltpo165/app/ForegroundTracker.java" \
  "$PROJ/test/ForegroundTests.java" \
  "$OUT/src/com/ltpo165/app/EngineUnitTests.java"

java -cp "$OUT/classes:$ANDROID_JAR" com.ltpo165.app.EngineUnitTests
java -cp "$OUT/classes:$ANDROID_JAR" com.ltpo165.app.PowerDumpTests
java -cp "$OUT/classes:$ANDROID_JAR" com.ltpo165.app.DisplayOwnerTests
java -cp "$OUT/classes:$ANDROID_JAR" com.ltpo165.app.ForegroundTests
java -cp "$OUT/classes:$ANDROID_JAR" com.ltpo165.app.TileRecoveryTests
java -cp "$OUT/classes:$ANDROID_JAR" com.ltpo165.app.TelemetryTests
java -cp "$OUT/classes:$ANDROID_JAR" com.ltpo165.app.DisplayGuardTests
python3 "$PROJ/test/monitor_history_tests.py"

javac --release 11 -d "$OUT/classes" \
  "$PROJ/src/com/ltpo165/app/MonitorStats.java" \
  "$PROJ/src/com/ltpo165/app/GuardSchedule.java" \
  "$PROJ/test/GuardScheduleTests.java" \
  "$PROJ/src/com/ltpo165/app/TrialSave.java" \
  "$PROJ/test/TrialSaveTests.java" \
  "$PROJ/test/MonitorTests.java"
java -cp "$OUT/classes" com.ltpo165.app.GuardScheduleTests
java -cp "$OUT/classes" com.ltpo165.app.MonitorTests
java -cp "$OUT/classes" com.ltpo165.app.TrialSaveTests

bash "$PROJ/test/engine_fixture.sh" > "$OUT/src/com/ltpo165/app/EngineProbe.java"
javac --release 11 -cp "$OUT/classes:$ANDROID_JAR" -d "$OUT/classes" "$OUT/src/com/ltpo165/app/EngineProbe.java"
java -cp "$OUT/classes:$ANDROID_JAR" com.ltpo165.app.EngineProbe

javac --release 11 -d "$OUT/classes" \
  "$PROJ/src/com/ltpo165/app/MotionFrameWindow.java" \
  "$PROJ/src/com/ltpo165/app/SelectionMotion.java" \
  "$PROJ/test/MotionFrameWindowTests.java" \
  "$PROJ/test/SelectionTests.java"
java -cp "$OUT/classes" com.ltpo165.app.MotionFrameWindowTests
java -cp "$OUT/classes" com.ltpo165.app.SelectionTests
