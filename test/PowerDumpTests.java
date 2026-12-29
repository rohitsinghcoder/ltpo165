package com.ltpo165.app;

import java.nio.charset.StandardCharsets;

public final class PowerDumpTests {
    private static int passed;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        passed++;
    }

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }

    public static void main(String[] args) {
        PowerDumpParser parser = new PowerDumpParser();
        parser.reset();
        byte[] first = ascii("mLastUserActivityTime=100\nmLastUserActivityTime(excl");
        byte[] second = ascii("udingAttention)=220\n");
        parser.feed(first, first.length);
        parser.feed(second, second.length);
        parser.finish(false);
        check(parser.value() == 220, "chunked excluding-attention value wins");
        check(parser.valueAt(219) == -1, "a future preferred timestamp cannot extend the deadline");
        check(parser.valueAt(220) == 220, "activity at completion is valid");
        check(!parser.denied(), "normal stream is not denied");

        parser.reset();
        byte[] partial = ascii("mLastUserActivityTime(excludingAttention)=321");
        parser.feed(partial, partial.length);
        parser.finish(false);
        check(parser.value() == 321, "EOF finalizes an unterminated valid line");

        parser.reset();
        parser.feed(partial, partial.length);
        parser.finish(true);
        check(parser.value() == -1, "timeout cannot confirm the last digit");

        parser.reset();
        byte[] split = ascii("mLastUserActivityTime=789\nmLastUserActivityTime(excludingAttention)=12");
        parser.feed(split, split.length);
        parser.finish(true);
        check(parser.value() == 789, "timeout retains only complete timestamps");
        check(parser.valueAt(788) == -1, "timeout cannot promote a future plain timestamp");

        parser.reset();
        byte[] denied = ascii("Permission Denial: synthetic");
        parser.feed(denied, denied.length);
        parser.finish(true);
        check(parser.denied(), "timeout preserves a parsed denial before EOF");
        check(parser.value() < 0, "denial has no activity value");

        parser.reset();
        byte[] lateDenial = ascii("one\ntwo\nthree\nPermission Denial\n");
        parser.feed(lateDenial, lateDenial.length);
        parser.finish(false);
        check(!parser.denied(), "denial scan remains bounded to first three lines");

        parser.reset();
        byte[] ignored = ascii("mLastUserActivityTimeNoChangeLights=999\n"
                + "mLastUserActivityTime=444\n");
        parser.feed(ignored, ignored.length);
        parser.finish(false);
        check(parser.value() == 444, "identifier suffix is ignored");

        parser.reset();
        byte[] overflow = new byte[300];
        for (int i = 0; i < overflow.length; i++) overflow[i] = 'x';
        parser.feed(overflow, overflow.length);
        byte[] recoveryLine = ascii("\nmLastUserActivityTime=555\n");
        parser.feed(recoveryLine, recoveryLine.length);
        parser.finish(false);
        check(parser.value() == 555, "overflowed line cannot poison the next line");

        PowerProbeHealth health = new PowerProbeHealth();
        check(health.working(0), "fresh probe works");
        for (int i = 0; i < 4; i++) health.recordError(1_000 + i);
        check(health.working(2_000), "four timeouts do not enter cooldown");
        health.recordError(2_000);
        check(!health.working(31_999), "fifth timeout enters bounded cooldown");
        check(health.cooldownRemaining(31_999) == 1, "cooldown exposes exact remainder");
        check(health.working(32_000), "probe recovers at cooldown boundary");

        for (int i = 0; i < 4; i++) health.recordError(40_000 + i);
        health.recordSuccess();
        health.recordError(50_000);
        check(health.working(50_000), "success resets the error streak");
        health.recordDenied();
        check(health.denied() && !health.working(90_000), "denial latches independently of time");
        health.reset();
        check(!health.denied() && health.working(90_000), "permission refresh recovers denial");

        health.reset();
        for (int i = 0; i < 5; i++) health.recordError(Long.MAX_VALUE - 10);
        check(!health.working(Long.MAX_VALUE - 1), "cooldown deadline saturates safely");

        System.out.println("ALL " + passed + " POWER DUMP TESTS PASSED!");
    }
}
