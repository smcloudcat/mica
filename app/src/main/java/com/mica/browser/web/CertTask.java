package com.mica.browser.web;

import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Owns one certificate inspection, including queueing, DNS, connect and TLS time. */
public final class CertTask {
    public static final long BUDGET_MILLIS = 12_000;
    public interface TimeoutListener { void onTimeout(CertTask task); }

    private static final class TimerHolder {
        static final ScheduledThreadPoolExecutor TIMER = create();
        private static ScheduledThreadPoolExecutor create() {
            ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1,
                    com.mica.browser.app.AppExecutors.factory("cert-deadline"));
            timer.setRemoveOnCancelPolicy(true);
            return timer;
        }
    }

    private final LongSupplier clock;
    private final long deadline;
    private final TimeoutListener listener;
    private final ScheduledFuture<?> alarm;
    private Socket socket;
    private Future<?> future;
    private boolean cancelled;
    private boolean expired;
    private boolean finished;

    public CertTask(TimeoutListener listener) {
        this(BUDGET_MILLIS, TimerHolder.TIMER, System::nanoTime, listener);
    }

    CertTask(long budgetMillis, ScheduledExecutorService timer, LongSupplier clock,
             TimeoutListener listener) {
        if (budgetMillis <= 0) throw new IllegalArgumentException("Positive certificate budget required");
        this.clock = clock;
        this.listener = listener;
        deadline = clock.getAsLong() + TimeUnit.MILLISECONDS.toNanos(budgetMillis);
        alarm = timer.schedule(this::expire, budgetMillis, TimeUnit.MILLISECONDS);
    }

    public void cancel() { stop(false); }
    private void expire() { stop(true); }

    private void stop(boolean timeout) {
        Socket oldSocket;
        Future<?> oldFuture;
        synchronized (this) {
            if (timeout && (finished || cancelled || expired)) return;
            if (!timeout && cancelled) return;
            if (timeout) expired = true; else cancelled = true;
            oldSocket = socket;
            oldFuture = future;
            socket = null;
            future = null;
        }
        alarm.cancel(false);
        close(oldSocket);
        if (oldFuture != null) oldFuture.cancel(true);
        if (timeout && listener != null) listener.onTimeout(this);
    }

    public synchronized void check() throws IOException {
        if (cancelled) throw new IOException("Certificate inspection cancelled");
        if (expired || clock.getAsLong() >= deadline)
            throw new SocketTimeoutException("Certificate inspection deadline exceeded");
    }

    public synchronized int timeout(int maximum) throws IOException {
        check();
        return (int) Math.max(1, Math.min(maximum,
                TimeUnit.NANOSECONDS.toMillis(deadline - clock.getAsLong())));
    }

    /** Register before DNS/connect/handshake; late registrations are immediately closed. */
    public synchronized void attach(Socket candidate) throws IOException {
        try { check(); } catch (IOException e) { close(candidate); throw e; }
        socket = candidate;
    }

    public synchronized void attach(Future<?> candidate) {
        if (cancelled || expired || clock.getAsLong() >= deadline) candidate.cancel(true);
        else if (!finished) future = candidate;
    }

    public synchronized void detach(Socket candidate) {
        if (socket == candidate) socket = null;
    }

    /** Work has ended, but cancellation must still invalidate an already queued UI callback. */
    public void finish() {
        synchronized (this) {
            if (!cancelled && !expired && clock.getAsLong() >= deadline) {
                // Do not cancel an overdue alarm before its timeout result can be delivered.
            } else {
                finished = true;
                socket = null;
                future = null;
                alarm.cancel(false);
                return;
            }
        }
        expire();
    }

    public synchronized boolean deliver(Runnable callback) {
        if (cancelled || expired || (!finished && clock.getAsLong() >= deadline)) return false;
        callback.run();
        return true;
    }

    public synchronized boolean deliverTimeout(Runnable callback) {
        if (cancelled || !expired) return false;
        callback.run();
        return true;
    }

    private static void close(Socket socket) {
        if (socket != null) try { socket.close(); } catch (IOException failure) {
            com.mica.browser.app.Logs.d("cert", "关闭证书读取 socket 失败", failure);
        }
    }
}
