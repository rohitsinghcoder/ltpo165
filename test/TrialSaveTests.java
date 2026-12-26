package com.ltpo165.app;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

public final class TrialSaveTests {
    private static int passed;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        passed++;
    }

    public static void main(String[] args) {
        ArrayDeque<Runnable> main = new ArrayDeque<>();
        List<Boolean> results = new ArrayList<>();
        List<RuntimeException> errors = new ArrayList<>();
        TrialSave success = new TrialSave(results::add);
        TrialSave.persist(() -> {
            check(results.isEmpty() && main.isEmpty(), "no success before the insert returns");
            return true;
        }, success, main::add, () -> true, errors::add);
        check(results.isEmpty(), "worker must post the result to main");
        main.remove().run();
        success.complete(false);
        check(results.equals(List.of(true)), "deliver the committed result exactly once");

        results.clear();
        RuntimeException full = new RuntimeException("disk full");
        TrialSave.persist(() -> { throw full; }, new TrialSave(results::add),
                main::add, () -> true, errors::add);
        main.remove().run();
        check(errors.equals(List.of(full)) && results.equals(List.of(false)), "disk full stops recording and fails the trial");

        results.clear();
        errors.clear();
        TrialSave.persist(() -> false, new TrialSave(results::add), main::add, () -> true, errors::add);
        main.remove().run();
        check(results.equals(List.of(false)) && errors.isEmpty(), "excluded interval is not a storage error");

        results.clear();
        TrialSave cancelled = new TrialSave(results::add);
        TrialSave.persist(() -> true, cancelled, main::add, () -> true, errors::add);
        cancelled.detach();
        main.remove().run();
        check(results.isEmpty(), "no result after dismissal or activity destruction");

        boolean[] current = {true};
        TrialSave.persist(() -> true, new TrialSave(results::add), main::add, () -> current[0], errors::add);
        TrialSave.persist(() -> { throw full; }, null, main::add, () -> current[0], errors::add);
        current[0] = false;
        main.remove().run();
        main.remove().run();
        check(results.equals(List.of(false)), "clear invalidates undelivered success");
        check(errors.isEmpty(), "a stale storage error cannot stop recording after clear");

        TrialSave.persist(() -> true, null, main::add, () -> true, errors::add);
        check(main.isEmpty(), "everyday success has no callback");
        TrialSave.persist(() -> { throw full; }, null, main::add, () -> true, errors::add);
        main.remove().run();
        check(errors.equals(List.of(full)), "everyday write failure still stops recording");
        System.out.println("ALL " + passed + " TRIAL SAVE TESTS PASSED!");
    }
}
