package com.ltpo165.app;

/** One display token, serialized by the engine's rateLock. */
final class DisplayVote {
    interface Transport {
        int request(boolean highPriority, boolean enable, int rate);
    }

    private enum Route { NONE, HIGH, STANDARD }
    private final Transport transport;
    private volatile Route active = Route.NONE;
    private volatile boolean highDisabled;

    DisplayVote(Transport transport) {
        this.transport = transport;
    }

    boolean hasRoute() { return active != Route.NONE; }

    String describe() {
        if (active == Route.HIGH) return "tx16(prio140)";
        if (active == Route.STANDARD) return "tx13(prio70)";
        return highDisabled ? "idle(tx13)" : "idle(tx16)";
    }

    boolean hold(int rate) {
        // A failed rate change must leave the original route available for release.
        if (active != Route.NONE) {
            return transport.request(active == Route.HIGH, true, rate) == OplusRateBridge.RESULT_OK;
        }
        if (!highDisabled) {
            int result = transport.request(true, true, rate);
            if (result == OplusRateBridge.RESULT_NOT_SENT) return false;
            if (result == OplusRateBridge.RESULT_OK) {
                active = Route.HIGH;
                return true;
            }
            if (result != OplusRateBridge.RESULT_REFUSED) {
                // Lost reply means unknown delivery. Clean up before trying another route.
                active = Route.HIGH;
                return false;
            }
            highDisabled = true;
        }
        int result = transport.request(false, true, rate);
        if (result != OplusRateBridge.RESULT_REFUSED && result != OplusRateBridge.RESULT_NOT_SENT) {
            active = Route.STANDARD;
        }
        return result == OplusRateBridge.RESULT_OK;
    }

    boolean release() {
        if (active == Route.NONE) return true;
        int result = transport.request(active == Route.HIGH, false, 0);
        if (result != OplusRateBridge.RESULT_OK) return false;
        active = Route.NONE;
        return true;
    }
}
