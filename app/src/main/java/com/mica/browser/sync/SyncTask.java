package com.mica.browser.sync;

import com.mica.browser.app.AppExecutors;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** One foreground sync operation, including queueing and both GET/PUT requests. */
public final class SyncTask {
    public static final long BUDGET_MILLIS = 30000;
    private static final class TimerHolder {
        static final ScheduledThreadPoolExecutor TIMER = create();
        private static ScheduledThreadPoolExecutor create() {
            ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1,
                    AppExecutors.factory("sync-deadline"));
            timer.setRemoveOnCancelPolicy(true);
            return timer;
        }
    }
    private final LongSupplier clock;
    private final long deadline;
    private ScheduledFuture<?> alarm;
    private HttpURLConnection connection;
    private boolean cancelled;
    private boolean expired;
    private boolean finished;

    public SyncTask() { this(BUDGET_MILLIS, TimerHolder.TIMER, System::nanoTime); }

    SyncTask(long budgetMillis, ScheduledExecutorService timer, LongSupplier clock) {
        if (budgetMillis <= 0) throw new IllegalArgumentException("Positive sync budget required");
        this.clock = clock;
        deadline = clock.getAsLong() + TimeUnit.MILLISECONDS.toNanos(budgetMillis);
        ScheduledFuture<?> scheduled = timer.schedule(() -> stop(true), budgetMillis, TimeUnit.MILLISECONDS);
        synchronized (this) {
            alarm = scheduled;
            if (cancelled || expired || finished) alarm.cancel(false);
        }
    }

    public void cancel() { stop(false); }

    private void stop(boolean timeout) {
        HttpURLConnection old;
        synchronized (this) {
            if (timeout && (finished || cancelled || expired)) return;
            if (timeout) expired = true; else cancelled = true;
            old = connection;
            connection = null;
            if (alarm != null) alarm.cancel(false);
        }
        if (old != null) old.disconnect();
    }

    public synchronized void check() throws IOException {
        if (cancelled) throw new IOException("Sync cancelled");
        if (expired || clock.getAsLong() >= deadline)
            throw new SocketTimeoutException("Sync deadline exceeded");
    }

    public synchronized int timeout(int maximum) throws IOException {
        check();
        return (int) Math.max(1, Math.min(maximum,
                TimeUnit.NANOSECONDS.toMillis(deadline - clock.getAsLong())));
    }

    public synchronized void attach(HttpURLConnection candidate) throws IOException {
        try { check(); } catch (IOException failure) { candidate.disconnect(); throw failure; }
        connection = candidate;
    }

    public synchronized void detach(HttpURLConnection candidate) {
        if (connection == candidate) connection = null;
    }

    public synchronized void finish() {
        if (clock.getAsLong() >= deadline) expired = true;
        finished = true;
        connection = null;
        if (alarm != null) alarm.cancel(false);
    }

    /** Cancellation after completion still invalidates a callback queued on the UI thread. */
    public synchronized boolean deliver(Runnable callback) {
        if (cancelled || expired || (!finished && clock.getAsLong() >= deadline)) return false;
        callback.run();
        return true;
    }

    /** A timed-out success must produce failure feedback rather than leave a busy label. */
    public synchronized void deliverResult(Runnable success, Runnable failure) {
        if (!deliver(success) && !cancelled) failure.run();
    }

    /** UI operation identity, independent of Activity/View types for behavioral testing. */
    public static final class Owner {
        private boolean closed;
        private SyncTask task;
        public synchronized boolean isClosed() { return closed; }
        public synchronized boolean attach(SyncTask candidate) {
            if (closed) { candidate.cancel(); return false; }
            if (task != null && task != candidate) task.cancel();
            task = candidate;
            return true;
        }
        public synchronized boolean complete(SyncTask candidate) {
            if (closed || task != candidate) return false;
            task = null;
            return true;
        }
        public synchronized void close() {
            closed = true;
            if (task != null) task.cancel();
            task = null;
        }
    }

    public synchronized boolean isCancelled() { return cancelled; }
}
