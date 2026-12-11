package com.mica.browser.web;

import org.junit.Test;

import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.Delayed;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

/** No Android runtime, live sockets, DNS, sleeps or real network. */
public class CertTaskTest {
    private static final class Alarm extends FutureTask<Void> implements ScheduledFuture<Void> {
        Alarm(Runnable work) { super(work, null); }
        @Override public long getDelay(TimeUnit unit) { return 0; }
        @Override public int compareTo(Delayed other) { return 0; }
    }

    private static final class Timer extends ScheduledThreadPoolExecutor {
        Alarm alarm;
        Timer() { super(1); }
        @Override public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            alarm = new Alarm(command);
            return alarm;
        }
    }

    private static final class FakeSocket extends Socket {
        int closes;
        @Override public void close() { closes++; }
    }

    @Test public void cancelClosesActualSocketAndCancelsWorkerAndQueuedCallback() throws Exception {
        Timer timer = new Timer();
        try {
            CertTask task = new CertTask(1000, timer, () -> 0, null);
            FakeSocket socket = new FakeSocket();
            FutureTask<Void> worker = new FutureTask<>(() -> null);
            task.attach(socket);
            task.attach(worker);
            task.cancel();
            task.cancel();
            assertEquals(1, socket.closes);
            assertTrue(worker.isCancelled());
            assertTrue(timer.alarm.isCancelled());
            assertFalse(task.deliver(() -> fail("late UI/cache mutation")));
            FakeSocket late = new FakeSocket();
            try { task.attach(late); fail("late socket accepted"); } catch (IOException expected) { }
            assertEquals(1, late.closes);
            FutureTask<Void> lateWorker = new FutureTask<>(() -> null);
            task.attach(lateWorker);
            assertTrue(lateWorker.isCancelled());
        } finally { timer.shutdownNow(); }
    }

    @Test public void oneDeadlineClosesBlockedHandshakeAndSuppressesLateSuccess() throws Exception {
        Timer timer = new Timer();
        AtomicLong clock = new AtomicLong();
        AtomicInteger timeouts = new AtomicInteger();
        try {
            CertTask task = new CertTask(1000, timer, clock::get, ignored -> timeouts.incrementAndGet());
            FakeSocket socket = new FakeSocket();
            FutureTask<Void> worker = new FutureTask<>(() -> null);
            task.attach(socket);
            task.attach(worker);
            clock.set(TimeUnit.MILLISECONDS.toNanos(700));
            assertEquals(300, task.timeout(8000));
            clock.set(TimeUnit.MILLISECONDS.toNanos(1000));
            timer.alarm.run();
            assertEquals(1, socket.closes);
            assertTrue(worker.isCancelled());
            assertEquals(1, timeouts.get());
            assertFalse(task.deliver(() -> fail("late success")));
            AtomicInteger ui = new AtomicInteger();
            assertTrue(task.deliverTimeout(ui::incrementAndGet));
            assertEquals(1, ui.get());
            task.cancel(); // dismissal after timeout was queued
            assertFalse(task.deliverTimeout(() -> fail("closed owner timeout")));
            try { task.check(); fail("stopped task accepted"); } catch (IOException expected) { }
        } finally { timer.shutdownNow(); }
    }

    @Test public void completionStopsAlarmButDismissStillInvalidatesQueuedResult() {
        Timer timer = new Timer();
        AtomicLong clock = new AtomicLong();
        try {
            CertTask task = new CertTask(1000, timer, clock::get, ignored -> fail("finished timeout"));
            task.finish();
            clock.set(TimeUnit.SECONDS.toNanos(2));
            assertTrue(task.deliver(() -> { }));
            assertTrue(timer.alarm.isCancelled());
            task.cancel();
            assertFalse(task.deliver(() -> fail("dismissed result")));
        } finally { timer.shutdownNow(); }
    }

    @Test public void deadlineIncludesQueueTimeAndFinishCannotHideOverdueWork() throws Exception {
        Timer timer = new Timer();
        AtomicLong clock = new AtomicLong();
        AtomicInteger timeouts = new AtomicInteger();
        try {
            CertTask task = new CertTask(1000, timer, clock::get, ignored -> timeouts.incrementAndGet());
            clock.set(TimeUnit.MILLISECONDS.toNanos(1000));
            try { task.timeout(8000); fail("queue time excluded"); }
            catch (SocketTimeoutException expected) { }
            task.finish();
            assertEquals(1, timeouts.get());
            assertFalse(task.deliver(() -> fail("overdue result")));
        } finally { timer.shutdownNow(); }
    }

    @Test public void productionSheetAndFetchKeepCancellationWiring() throws Exception {
        java.nio.file.Path root = java.nio.file.Paths.get("src/main/java/com/mica/browser");
        String sheet = new String(java.nio.file.Files.readAllBytes(
                root.resolve("ui/sheets/CertSheet.java")), java.nio.charset.StandardCharsets.UTF_8);
        String fetch = new String(java.nio.file.Files.readAllBytes(
                root.resolve("web/CertInfo.java")), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(sheet.contains("@Override public void dismiss()"));
        assertTrue(sheet.contains("onViewDetachedFromWindow(View v) { close(); }"));
        assertTrue(sheet.contains("if (activity == a) close();"));
        assertTrue(sheet.contains("request.cancel()"));
        assertTrue(sheet.contains("task.attach(AppExecutors.io().submit("));
        assertTrue(sheet.contains("CertInfo.fetch(target, task)"));
        assertTrue(sheet.contains("task.deliver(() -> accept(result, target, locale))"));
        assertTrue(sheet.contains("expired.deliverTimeout("));
        assertTrue(sheet.contains("!a.isFinishing() && !a.isDestroyed()"));
        assertTrue(fetch.indexOf("task.attach(socket)") < fetch.indexOf("new InetSocketAddress(host, port)"));
        assertTrue(fetch.contains("socket.connect(address, task.timeout(8000))"));
        assertTrue(fetch.contains("socket.setSoTimeout(task.timeout(8000))"));
        assertTrue(fetch.contains("task.detach(socket)"));
        // A source guard complements owner behavior tests; it is not a live TLS integration test.
    }

    @Test public void detachingOldSocketDoesNotLoseCurrentOwnership() throws Exception {
        Timer timer = new Timer();
        try {
            CertTask task = new CertTask(1000, timer, () -> 0, null);
            FakeSocket old = new FakeSocket();
            FakeSocket current = new FakeSocket();
            task.attach(old);
            task.detach(old);
            task.attach(current);
            task.detach(old);
            task.cancel();
            assertEquals(0, old.closes);
            assertEquals(1, current.closes);
        } finally { timer.shutdownNow(); }
    }
}
