package com.ltpo165.app;

/**
 * One token for the process lifetime, even if the recorder outlives the engine.
 * Only workers take rateLock. The short state lock never spans a Binder call.
 */
final class DisplayOwner {
    final Object rateLock = new Object();
    private final DisplayVote vote;
    private Object session;
    private boolean mayHold;
    // Odd during uncertainty. A complete failure/recovery between samples changes it twice.
    private volatile long epoch;

    DisplayOwner(DisplayVote vote) { this.vote = vote; }

    long epoch() { return epoch; }
    boolean pending() { return (epoch & 1L) != 0; }
    String describe() { return vote.describe(); }

    synchronized void attach(Object next) {
        session = next;
        if (mayHold && !pending()) epoch++;
    }

    synchronized void detach(Object previous) {
        if (session != previous) return;
        session = null;
        if (mayHold && !pending()) epoch++;
    }

    boolean hold(Object caller, int rate) {
        synchronized (rateLock) {
            synchronized (this) {
                if (caller != session || pending()) return false;
                mayHold = true;
            }
            boolean ok = vote.hold(rate);
            synchronized (this) {
                mayHold = vote.hasRoute();
                if (!ok && mayHold && !pending()) epoch++;
                return ok && session == caller;
            }
        }
    }

    boolean release(Object caller) {
        synchronized (rateLock) {
            synchronized (this) {
                // A late shutdown must never release a replacement engine's vote.
                if (session != null && session != caller) return false;
            }
            boolean ok = vote.release();
            synchronized (this) {
                mayHold = !ok;
                if (pending() != mayHold) epoch++;
            }
            return ok;
        }
    }
}
