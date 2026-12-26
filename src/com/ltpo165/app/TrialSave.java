package com.ltpo165.app;

import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One-shot trial result. Only the main thread touches the activity callback. */
final class TrialSave {
    private Consumer<Boolean> result;

    TrialSave(Consumer<Boolean> result) { this.result = result; }

    void detach() { result = null; }

    void complete(boolean saved) {
        Consumer<Boolean> callback = result;
        detach();
        if (callback != null) callback.accept(saved);
    }

    // Run on the store's serial worker. Everyday writes have no trial to acknowledge.
    static void persist(BooleanSupplier insert, TrialSave trial, Executor main,
                        BooleanSupplier historyCurrent, Consumer<RuntimeException> failure) {
        boolean saved;
        try {
            saved = insert.getAsBoolean();
        } catch (RuntimeException e) {
            main.execute(() -> {
                if (historyCurrent.getAsBoolean()) failure.accept(e);
                if (trial != null) trial.complete(false);
            });
            return;
        }
        if (trial != null) main.execute(() -> trial.complete(saved && historyCurrent.getAsBoolean()));
    }
}
