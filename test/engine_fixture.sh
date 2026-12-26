#!/usr/bin/env bash
# Insert the real controller methods into the fake Android environment for JVM testing.
set -euo pipefail
cd "$(dirname "$0")"
service=../src/com/ltpo165/app/LtpoEngineService.java
sed '/^    \/\/ METHODS/,$d' EngineProbe.template
sed -nE '
    /private static final (long|float|int) [A-Z_0-9]+ =/p
    /^    private (boolean|long) (engineTick|recheckAfterProbe)\(/,/^    }$/p
    /^    private (void|boolean) (boostNow|boostNowSpeculative|freshInput)\(/,/^    }$/p
    /^    private static boolean isLauncherOrSearch\(/,/^    }$/p
    /^    private static long (parkedVrrDelay|parked120Delay|parked120HeartbeatMs)\(/,/^    }$/p
    /public enum State \{/,/^    }/p
    /private final Runnable retryReleaseRunnable =/,/^    };/p
    /private final GuardSchedule.Queue loopQueue =/,/^    };/p
    /^    private long limitPolling\(/,/^    }$/p
    /^    private (long|void|boolean) (scheduleLoop|scheduleReleaseRetry|recoverDisplay|attemptReleaseToken|attemptReleaseTokenLocked|acquireHold|releaseHold|syncBrightnessObserver|unregisterBrightnessObserver|isBlockedByLowBrightness|evaluateForegroundAndMaybeBoost|checkAppEligibleBeforeWake|afterRejectedWake)\(/,/^    }$/p
  ' "$service"
sed '1,/^    \/\/ METHODS/d' EngineProbe.template
