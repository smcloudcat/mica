package com.mica.browser.browser;

import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/** Process-wide latest-value mailbox: at most one drain task, never one task per save. */
public final class TabSnapshotQueue {
    public interface Store { void save(TabSnapshot snapshot) throws Exception; }
    /** Must not throw: reporting must not terminate a drain while a newer value is pending. */
    public interface FailureHandler { void failed(Exception error); }

    private final Executor serialExecutor;
    private final Store store;
    private final FailureHandler failures;
    private long owner;
    private long generation;
    private TabSnapshot pending;
    private TabSnapshot latestSubmitted;
    private boolean drainScheduled;

    public TabSnapshotQueue(Executor serialExecutor, Store store, FailureHandler failures) {
        this.serialExecutor = serialExecutor;
        this.store = store;
        this.failures = failures;
    }

    /** A newly-created Activity supersedes all future submissions from older Activities. */
    public synchronized long newOwner() { return ++owner; }

    public synchronized boolean isCurrentOwner(long candidate) { return candidate == owner; }

    public synchronized TabSnapshot pending() { return pending; }

    public synchronized long generation() { return generation; }

    /** A request-local overlay, even if a newer save drained before UI delivery. */
    public synchronized TabSnapshot submittedAfter(long observedGeneration) {
        return generation > observedGeneration ? latestSubmitted : pending;
    }

    public synchronized void save(long writer, TabSnapshot snapshot) {
        if (writer != owner) return;
        ++generation;
        pending = snapshot;
        latestSubmitted = snapshot;
        if (drainScheduled) return;
        drainScheduled = true;
        try {
            serialExecutor.execute(this::drain);
        } catch (RuntimeException rejected) {
            // No worker accepted this value. Restore idle before notifying/reporting so tests
            // and a later submission never inherit a permanently scheduled mailbox.
            pending = null;
            latestSubmitted = null;
            drainScheduled = false;
            notifyAll();
            failures.failed(rejected);
        }
    }

    private void drain() {
        while (true) {
            final TabSnapshot snapshot;
            final long request;
            synchronized (this) {
                snapshot = pending;
                request = generation;
            }
            boolean done;
            boolean succeeded = false;
            try {
                // No lock held during I/O: UI submissions never wait for a DB transaction.
                // An in-flight older write always finishes before a newer snapshot is written.
                store.save(snapshot);
                succeeded = true;
            } catch (Exception error) {
                failures.failed(error);
            } finally {
                synchronized (this) {
                    done = request == generation;
                    if (done) {
                        // On failure the DB still holds the last committed transaction; no
                        // automatic retry or permanent optimistic overlay hides that fact.
                        pending = null;
                        if (!succeeded) latestSubmitted = null;
                        drainScheduled = false;
                        notifyAll();
                    }
                }
            }
            if (done) return;
        }
    }

    /** Test synchronization only; callers must never wait from Android's main thread. */
    public synchronized boolean awaitIdle(long timeout, TimeUnit unit) throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (drainScheduled) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return false;
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
        return true;
    }
}
