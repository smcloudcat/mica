package com.mica.browser.proxy;

/**
 * Process-wide ordering for routing intent and its asynchronous commits.
 * A token must be captured before starting work, not when that work completes.
 * This cannot revoke a network/controller operation that has already been submitted.
 */
public final class RoutingEpoch {
    private long epoch;

    public synchronized long begin() {
        return ++epoch;
    }

    public synchronized long current() {
        return epoch;
    }

    public synchronized boolean isCurrent(long token) {
        return token == epoch;
    }

    /** Serialize the check and side effect against a newer routing intent. */
    public synchronized boolean commit(long token, Runnable effect) {
        if (token != epoch) return false;
        effect.run();
        return true;
    }
}
