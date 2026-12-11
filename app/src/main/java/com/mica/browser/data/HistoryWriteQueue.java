package com.mica.browser.data;

import com.mica.browser.app.AppExecutors;
import com.mica.browser.app.Logs;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/** Application-owned FIFO. Jobs contain immutable navigation values, never UI objects. */
final class HistoryWriteQueue {
    static final int CAPACITY = 128;
    interface Sink { void write(String url, String title, long timestamp); }
    private static final class Visit {
        final String url;
        final String title;
        final long timestamp;
        Visit(String url, String title, long timestamp) {
            this.url = url;
            this.title = title;
            this.timestamp = timestamp;
        }
    }

    private final Object mutationLock;
    private final Sink sink;
    private final ArrayDeque<Visit> pending = new ArrayDeque<>();
    private final ExecutorService worker;
    private boolean draining;
    private boolean closed;

    HistoryWriteQueue(Object mutationLock, Sink sink) {
        this(mutationLock, sink, Executors.newSingleThreadExecutor(AppExecutors.factory("history")));
    }

    /** Executor ownership transfers to this queue; injectable for deterministic rejection tests. */
    HistoryWriteQueue(Object mutationLock, Sink sink, ExecutorService worker) {
        this.mutationLock = mutationLock;
        this.sink = sink;
        this.worker = worker;
    }

    synchronized boolean offer(String url, String title, long timestamp) {
        if (closed || pending.size() >= CAPACITY) return false;
        pending.addLast(new Visit(url, title, timestamp));
        if (!draining) {
            draining = true;
            try {
                worker.execute(this::drain);
            } catch (RejectedExecutionException rejected) {
                // No drain was scheduled and offer holds this monitor, so nothing else
                // can have been accepted behind this visit. Restore the idle state.
                pending.clear();
                draining = false;
                notifyAll();
                return false;
            }
        }
        return true;
    }

    private void drain() {
        while (true) {
            // Pop only AFTER acquiring the mutation gate: a clear/delete can invalidate
            // even a job whose worker has started but has not yet acquired this gate.
            synchronized (mutationLock) {
                Visit visit;
                synchronized (this) {
                    visit = pending.pollFirst();
                    if (visit == null) {
                        draining = false;
                        notifyAll();
                        return;
                    }
                }
                try {
                    sink.write(visit.url, visit.title, visit.timestamp);
                } catch (RuntimeException failure) {
                    Logs.w("db", "Background history write failed", failure);
                }
            }
        }
    }

    /** Caller holds mutationLock; pending removal is the clear/delete boundary. */
    synchronized void invalidate(String url) {
        if (url == null) pending.clear();
        else {
            Iterator<Visit> iterator = pending.iterator();
            while (iterator.hasNext()) {
                if (url.equals(iterator.next().url)) iterator.remove();
            }
        }
    }

    synchronized boolean awaitIdle(long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (draining) {
            long left = deadline - System.nanoTime();
            if (left <= 0) return false;
            TimeUnit.NANOSECONDS.timedWait(this, left);
        }
        return true;
    }

    synchronized void close() {
        closed = true;
        pending.clear();
        worker.shutdown();
    }
}
