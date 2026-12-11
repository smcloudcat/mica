package com.mica.browser.update;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import com.mica.browser.app.AppExecutors;

import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** One operation budget, shared across redirects and fallback sources. */
public final class UpdateTask {
    private static final class TimerHolder {
        static final ScheduledThreadPoolExecutor TIMER = createTimer();
        private static ScheduledThreadPoolExecutor createTimer() {
            ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, AppExecutors.factory("update-deadline"));
            timer.setRemoveOnCancelPolicy(true);
            return timer;
        }
    }
    private final long deadline;
    private final ScheduledFuture<?> alarm;
    private boolean cancelled;
    private boolean expired;
    private boolean finished;
    private HttpURLConnection connection;

    public UpdateTask(long budgetMillis) { this(budgetMillis, TimerHolder.TIMER); }

    /** Package-private scheduler seam for standalone JVM behavior fixtures. */
    UpdateTask(long budgetMillis, ScheduledExecutorService timer) {
        if (budgetMillis <= 0) throw new IllegalArgumentException("Positive update budget required");
        deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMillis);
        alarm = timer.schedule(this::expire, budgetMillis, TimeUnit.MILLISECONDS);
    }

    public void cancel() { stop(false); }
    private void expire() { stop(true); }
    private void stop(boolean timeout) {
        HttpURLConnection old;
        synchronized (this) {
            if (finished) { if (!timeout) cancelled = true; return; }
            if (timeout) expired = true; else cancelled = true;
            old = connection;
            connection = null;
        }
        if (old != null) old.disconnect();
    }

    public synchronized boolean isCancelled() { return cancelled; }
    public synchronized boolean isStopped() {
        return cancelled || expired || System.nanoTime() >= deadline;
    }

    public synchronized void check() throws IOException {
        if (cancelled) throw new IOException("Update cancelled");
        if (expired || System.nanoTime() >= deadline) throw new SocketTimeoutException("Update deadline exceeded");
    }

    /** Remaining total budget, also reused by the external-downloader HTTP probe. */
    public synchronized int timeout(int maximum) throws IOException {
        check();
        long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        return (int) Math.max(1, Math.min(maximum, remaining));
    }

    /** Register before blocking HTTP work so update/probe owners can disconnect on stop. */
    public synchronized void attach(HttpURLConnection conn) throws IOException {
        try { check(); } catch (IOException e) { conn.disconnect(); throw e; }
        connection = conn;
    }

    /** Identity-based release; caller still disconnects its connection in finally. */
    public synchronized void detach(HttpURLConnection conn) {
        if (connection == conn) connection = null;
    }

    public synchronized void finish() {
        finished = true;
        connection = null;
        alarm.cancel(false);
    }
}
