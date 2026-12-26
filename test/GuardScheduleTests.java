package com.ltpo165.app;

public final class GuardScheduleTests {
    private static int passed;

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        passed++;
    }

    private static final class FakeScheduler implements GuardSchedule.Queue {
        long nowMs;
        long dueMs = -1L;
        int posts;

        public void cancel() { dueMs = -1L; }
        public void post(long delay) {
            if (dueMs != -1L || delay <= 0) throw new AssertionError("duplicate or busy loop");
            dueMs = nowMs + delay;
            posts++;
        }

        void schedule(long requestedMs, boolean destroyed, boolean screenOn,
                      boolean powerSaveMode, boolean enabled) {
            GuardSchedule.replace(this, requestedMs, destroyed, screenOn, powerSaveMode, enabled);
        }
    }

    public static void main(String[] args) {
        FakeScheduler scheduler = new FakeScheduler();
        scheduler.nowMs = 1_000L;
        scheduler.schedule(400L, false, true, false, true);
        check(scheduler.dueMs == 1_400L, "active engine schedules requested delay");

        scheduler.schedule(0L, false, true, false, true);
        check(scheduler.dueMs == -1L, "zero delay means event-driven sleep");
        scheduler.schedule(-1L, false, true, false, true);
        check(scheduler.dueMs == -1L, "negative delay cannot schedule");

        scheduler.schedule(400L, false, true, false, true);
        scheduler.schedule(400L, false, false, false, true);
        check(scheduler.dueMs == -1L, "screen-off cancels an existing poll");
        check(GuardSchedule.nextDelay(400L, false, true, false, false) == 0L,
                "master-off rejects a stale reschedule");
        check(GuardSchedule.nextDelay(400L, false, true, true, true) == 0L,
                "power saver rejects a stale reschedule");
        check(GuardSchedule.nextDelay(400L, true, true, false, true) == 0L,
                "destroyed service rejects a stale reschedule");

        check(GuardSchedule.limit(40, true, false, 250) == 0, "pending release suspends burst");
        check(GuardSchedule.limit(40, true, true, 250) == 250, "pending release keeps payment watch");
        check(GuardSchedule.limit(0, true, true, 250) == 0, "no watch on explicit sleep");
        check(GuardSchedule.limit(1000, true, false, 250) == 0, "dim skipped app sleeps");
        check(GuardSchedule.limit(40, false, false, 250) == 40, "normal cadence after recovery");
        check(GuardSchedule.watchDelay(false, 250L) == 0L,
                "dim guard sleeps completely when pill is off");
        check(GuardSchedule.watchDelay(true, 250L) == 250L,
                "visible pill keeps only its existing watch cadence");
        check(GuardSchedule.watchDelay(true, 0L) == 0L,
                "invalid pill cadence cannot create a busy loop");

        scheduler.schedule(GuardSchedule.watchDelay(true, 250L), false, true, false, true);
        check(scheduler.dueMs == 1_250L, "dim pill watch is scheduled deterministically");
        scheduler.schedule(GuardSchedule.watchDelay(true, 250L), false, false, false, true);
        check(scheduler.dueMs == -1L, "screen-off cancels dim pill watch");
        int posts = scheduler.posts;
        scheduler.nowMs += 60_000L;
        scheduler.schedule(GuardSchedule.watchDelay(false, 250L), false, true, false, true);
        check(scheduler.posts == posts && scheduler.dueMs == -1L, "unlock into dim stays asleep");
        scheduler.schedule(40L, false, true, false, true);
        check(scheduler.dueMs == 61_040L, "explicit recovery can resume normal cadence");
        scheduler.schedule(400L, false, true, false, true);
        check(scheduler.dueMs == 61_400L, "replace the earlier poll without duplication");
        for (int mask = 1; mask < 16; mask++) {
            scheduler.schedule(250L, false, true, false, true);
            posts = scheduler.posts;
            scheduler.schedule(250L, (mask & 1) != 0, (mask & 2) == 0,
                    (mask & 4) != 0, (mask & 8) == 0);
            check(scheduler.dueMs == -1L && scheduler.posts == posts,
                    "cancel without repost for inactive mask " + mask);
        }

        System.out.println("ALL " + passed + " GUARD SCHEDULE TESTS PASSED!");
    }
}
