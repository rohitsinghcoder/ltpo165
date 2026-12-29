package com.ltpo165.app;

/** Pure Quick Settings decision table; Android side effects stay in the tile service. */
final class TileRecovery {
    enum Action {
        RETRY_RUNNING,
        START_RECOVERY,
        DISABLE_RUNNING,
        ENABLE_RUNNING,
        START_ENABLED,
        ENABLE_AND_START
    }

    private TileRecovery() {}

    static Action choose(boolean enabled, boolean running, boolean releasePending) {
        if (releasePending) return running ? Action.RETRY_RUNNING : Action.START_RECOVERY;
        if (running) return enabled ? Action.DISABLE_RUNNING : Action.ENABLE_RUNNING;
        return enabled ? Action.START_ENABLED : Action.ENABLE_AND_START;
    }
}
