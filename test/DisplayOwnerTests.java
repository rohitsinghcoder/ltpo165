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
        System.out.println("ALL " + passed + " DISPLAY OWNER TESTS PASSED!");
    }
}
