package com.ltpo165.app;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class DisplayOwnerTests {
    private static int passed;

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        Object first = new Object(), second = new Object();
        class Fake implements DisplayVote.Transport {
            String calls = "";
            boolean failRelease = true;
            public int request(boolean high, boolean enable, int rate) {
                calls += (high ? "H" : "S") + (enable ? rate : "-");
                if (high) return OplusRateBridge.RESULT_REFUSED;
                if (!enable && failRelease) return OplusRateBridge.RESULT_IPC_ERROR;
                return OplusRateBridge.RESULT_OK;
            }
        }
        Fake fake = new Fake();
        DisplayOwner owner = new DisplayOwner(new DisplayVote(fake));
        owner.attach(first);
        check(owner.hold(first, 7), "initial legacy vote");
        check(!owner.release(first) && owner.pending(), "release failure retained");
        long epoch = owner.epoch();
        for (int i = 0; i < 5; i++) check(!owner.release(first), "retry failure");
        owner.detach(first);
        check(owner.pending() && owner.epoch() == epoch, "teardown preserves uncertainty");
        owner.attach(second);
        check(!owner.hold(second, 4), "no second vote");
        check(!owner.release(first), "old cleanup cannot act for a replacement");
        check(fake.calls.equals("H7S7S-S-S-S-S-S-"), "retries use original route");
        fake.failRelease = false;
        check(owner.release(second) && !owner.pending() && owner.epoch() == epoch + 1, "recover");
        check(owner.hold(second, 4) && !owner.hold(first, 7), "only current worker can hold");
        check(!owner.release(first) && fake.calls.endsWith("S4"), "stale cleanup ignored");
        check(owner.release(second) && fake.calls.endsWith("S4S-"), "replacement releases");
        owner.detach(second);
        check(!owner.pending(), "normal teardown stays confirmed");

        CountDownLatch entered = new CountDownLatch(1), resume = new CountDownLatch(1);
        DisplayOwner slow = new DisplayOwner(new DisplayVote((high, enable, rate) -> {
            if (enable) {
                entered.countDown();
                try { resume.await(); }
                catch (InterruptedException e) { throw new AssertionError(e); }
            }
            return OplusRateBridge.RESULT_OK;
        }));
        slow.attach(first);
        AtomicBoolean result = new AtomicBoolean(true);
        Thread worker = new Thread(() -> result.set(slow.hold(first, 7)));
        Thread shutdown = new Thread(() -> {
            slow.detach(first);
            slow.attach(second);
        });
        worker.start();
        try {
            check(entered.await(3, TimeUnit.SECONDS), "worker entered transport");
            shutdown.start();
            shutdown.join(2000);
            check(!shutdown.isAlive() && worker.isAlive(), "lifecycle never waits on transport");
            check(slow.pending(), "blocked call cannot look like stock");
        } finally {
            resume.countDown();
            worker.join(3000);
            shutdown.join(3000);
        }
        check(!result.get() && slow.pending(), "late success belongs to stopped session");
        check(!slow.hold(second, 4), "must recover before changing rate");
        check(slow.release(second) && !slow.pending(), "replacement recovers blocked vote");
        check(slow.hold(second, 4) && slow.release(second), "normal operation resumes");

        class SlowRelease implements DisplayVote.Transport {
            final CountDownLatch entered = new CountDownLatch(1), resumeRelease = new CountDownLatch(1);
            volatile int result = OplusRateBridge.RESULT_OK;
            public int request(boolean high, boolean enable, int rate) {
                if (enable) return OplusRateBridge.RESULT_OK;
                entered.countDown();
                try {
                    if (!resumeRelease.await(8, TimeUnit.SECONDS))
                        throw new AssertionError("release fixture timed out");
                }
                catch (InterruptedException e) { throw new AssertionError(e); }
                return result;
            }
        }

        SlowRelease slowSuccess = new SlowRelease();
        DisplayOwner replacing = new DisplayOwner(new DisplayVote(slowSuccess));
        replacing.attach(first);
        check(replacing.hold(first, 7), "vote before slow shutdown");
        AtomicBoolean released = new AtomicBoolean(false);
        Thread slowShutdown = new Thread(() -> released.set(replacing.release(first)));
        slowShutdown.start();
        Thread restart = new Thread(() -> {
            replacing.detach(first);
            replacing.attach(second);
        });
        try {
            check(slowSuccess.entered.await(3, TimeUnit.SECONDS), "slow release entered transport");
            restart.start();
            restart.join(2_000);
            check(!restart.isAlive() && slowShutdown.isAlive(), "restart never waits for slow release");
            check(replacing.pending(), "replacement reports in-flight release uncertainty");
        } finally {
            slowSuccess.resumeRelease.countDown();
            slowShutdown.join(3_000);
            restart.join(3_000);
        }
        check(released.get() && !replacing.pending(), "late release success resolves replacement state");
        check(replacing.hold(second, 4) && replacing.release(second),
                "replacement can resume after late success");

        SlowRelease slowFailure = new SlowRelease();
        slowFailure.result = OplusRateBridge.RESULT_IPC_ERROR;
        DisplayOwner retrying = new DisplayOwner(new DisplayVote(slowFailure));
        retrying.attach(first);
        check(retrying.hold(first, 7), "vote before failed slow shutdown");
        AtomicBoolean failedRelease = new AtomicBoolean(false);
        Thread failedShutdown = new Thread(() -> failedRelease.set(!retrying.release(first)));
        failedShutdown.start();
        try {
            check(slowFailure.entered.await(3, TimeUnit.SECONDS), "failed release entered transport");
            retrying.detach(first);
            retrying.attach(second);
        } finally {
            slowFailure.resumeRelease.countDown();
            failedShutdown.join(3_000);
        }
        check(failedRelease.get(), "slow release failure returned");
        check(retrying.pending(), "failed late release remains owned by replacement");
        check(!retrying.hold(second, 4), "failed late release prevents an overlapping vote");
        slowFailure.result = OplusRateBridge.RESULT_OK;
        check(retrying.release(second) && !retrying.pending(), "replacement retry clears slow failure");

        // C2: OTA signature drift exceptions classify as RESULT_REFUSED (never wedge pending=true)
        check(OplusRateBridge.classifyException(new IllegalArgumentException("bad arg"), true)
                == OplusRateBridge.RESULT_REFUSED, "IAE is RESULT_REFUSED");
        check(OplusRateBridge.classifyException(new UnsupportedOperationException("removed"), true)
                == OplusRateBridge.RESULT_REFUSED, "UOE is RESULT_REFUSED");
        check(OplusRateBridge.classifyException(new SecurityException("denied"), true)
                == OplusRateBridge.RESULT_REFUSED, "SE is RESULT_REFUSED");
        check(OplusRateBridge.classifyException(new RuntimeException("dead binder"), true)
                == OplusRateBridge.RESULT_IPC_ERROR, "generic RuntimeException is RESULT_IPC_ERROR");
        check(OplusRateBridge.classifyException(new IllegalArgumentException("pre-tx"), false)
                == OplusRateBridge.RESULT_NOT_SENT, "unattempted exception is RESULT_NOT_SENT");

        // tx 16 throwing OTA drift exception falls back cleanly to tx 13 without pending=true
        StringBuilder otaCalls = new StringBuilder();
        DisplayOwner otaFallback = new DisplayOwner(OplusRateBridge.withRetry((high, enable, rate) -> {
            otaCalls.append(high ? "H" : "S").append(enable ? rate : "-");
            if (high) return OplusRateBridge.classifyException(new IllegalArgumentException("ota tx16 drift"), true);
            return OplusRateBridge.RESULT_OK;
        }));
        otaFallback.attach(first);
        check(otaFallback.hold(first, 7) && !otaFallback.pending(), "OTA drift on tx16 falls back to tx13");
        check(otaFallback.describe().equals("tx13(prio70)"), "active route is tx13 after tx16 drift");
        check(otaFallback.release(first) && !otaFallback.pending(), "tx13 releases cleanly");
        check(otaFallback.hold(first, 4) && otaFallback.release(first), "remembers tx16 disabled");
        check(otaCalls.toString().equals("H7S7S-S4S-"), "exact fallback sequence: " + otaCalls);

        // Both tx 16 and tx 13 refusing (e.g. UOE) never wedges pending=true
        DisplayOwner bothRefused = new DisplayOwner(OplusRateBridge.withRetry((high, enable, rate) ->
                OplusRateBridge.classifyException(new UnsupportedOperationException("ota removed"), true)));
        bothRefused.attach(first);
        check(!bothRefused.hold(first, 7) && !bothRefused.pending(), "both routes refused never wedges pending");

        System.out.println("ALL " + passed + " DISPLAY OWNER TESTS PASSED!");
    }
}
