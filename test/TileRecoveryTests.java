package com.ltpo165.app;

import static com.ltpo165.app.TileRecovery.Action.*;

public final class TileRecoveryTests {
    private static int passed;

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
        passed++;
    }

    public static void main(String[] args) {
        check(TileRecovery.choose(true, true, true) == RETRY_RUNNING,
                "running pending release retries without toggling");
        check(TileRecovery.choose(false, true, true) == RETRY_RUNNING,
                "pending shutdown retry must not enable the master");
        check(TileRecovery.choose(false, false, true) == START_RECOVERY,
                "stopped pending release starts recovery while disabled");
        check(TileRecovery.choose(true, false, true) == START_RECOVERY,
                "pending release overrides enabled preference");
        check(TileRecovery.choose(true, true, false) == DISABLE_RUNNING,
                "active tile disables running controller");
        check(TileRecovery.choose(false, true, false) == ENABLE_RUNNING,
                "stopping controller can be re-enabled in place");
        check(TileRecovery.choose(true, false, false) == START_ENABLED,
                "OEM-killed enabled service restarts instead of disabling");
        check(TileRecovery.choose(false, false, false) == ENABLE_AND_START,
                "inactive tile enables and starts controller");
        System.out.println("ALL " + passed + " TILE RECOVERY TESTS PASSED!");
    }
}
