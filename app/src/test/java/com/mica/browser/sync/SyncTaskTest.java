package com.mica.browser.sync;

import org.junit.Test;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.Assert.*;

public class SyncTaskTest {
    @Test public void cancellationDisconnectsAndRejectsLateAttachmentAndDelivery() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            SyncTask task = new SyncTask(30000, timer, System::nanoTime);
            Connection first = new Connection();
            task.attach(first);
            task.cancel();
            assertTrue(first.disconnected);
            Connection late = new Connection();
            assertThrows(IOException.class, () -> task.attach(late));
            assertTrue(late.disconnected);
            assertFalse(task.deliver(() -> fail("stale callback")));
        } finally { timer.shutdownNow(); }
    }

    @Test public void finishingStillAllowsOwnerToRevokeQueuedCallback() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            SyncTask task = new SyncTask(30000, timer, System::nanoTime);
            task.finish();
            assertTrue(task.deliver(() -> {}));
            task.cancel();
            assertFalse(task.deliver(() -> fail("dismissed owner")));
        } finally { timer.shutdownNow(); }
    }

    @Test public void totalBudgetIsSharedAndCheckedAfterWorkFinishes() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        AtomicLong clock = new AtomicLong();
        try {
            SyncTask task = new SyncTask(30000, timer, clock::get);
            clock.set(29_000_000_000L);
            assertEquals(1000, task.timeout(15000));
            clock.set(30_000_000_000L);
            assertThrows(SocketTimeoutException.class, task::check);
            task.finish();
            assertFalse(task.deliver(() -> fail("overdue success")));
        } finally { timer.shutdownNow(); }
    }

    @Test public void deadlineAlarmDisconnectsBlockedConnection() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        java.util.concurrent.CountDownLatch released = new java.util.concurrent.CountDownLatch(1);
        try {
            SyncTask task = new SyncTask(1000, timer, System::nanoTime);
            Connection connection = new Connection() {
                @Override public void disconnect() { super.disconnect(); released.countDown(); }
            };
            task.attach(connection);
            assertTrue(released.await(5, java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(SocketTimeoutException.class, task::check);
            assertFalse(task.deliver(() -> fail("timed out callback")));
        } finally { timer.shutdownNow(); }
    }

    @Test public void immediateAlarmDuringConstructionIsSafe() throws Exception {
        java.util.concurrent.ScheduledThreadPoolExecutor timer =
                new java.util.concurrent.ScheduledThreadPoolExecutor(1) {
                    @Override public java.util.concurrent.ScheduledFuture<?> schedule(Runnable command,
                            long delay, java.util.concurrent.TimeUnit unit) {
                        command.run();
                        return super.schedule(() -> {}, 1, java.util.concurrent.TimeUnit.DAYS);
                    }
                };
        try {
            SyncTask task = new SyncTask(1, timer, System::nanoTime);
            assertThrows(SocketTimeoutException.class, task::check);
            task.finish();
        } finally { timer.shutdownNow(); }
    }

    @Test public void replacementRejectsOldCompletionWithoutClearingNewTask() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            SyncTask.Owner owner = new SyncTask.Owner();
            SyncTask old = new SyncTask(30000, timer, System::nanoTime);
            SyncTask next = new SyncTask(30000, timer, System::nanoTime);
            assertTrue(owner.attach(old));
            old.finish();
            assertTrue(owner.attach(next));
            assertFalse(owner.complete(old));
            assertTrue(old.isCancelled());
            assertTrue(owner.complete(next));
            owner.close();
            assertFalse(owner.attach(new SyncTask(30000, timer, System::nanoTime)));
        } finally { timer.shutdownNow(); }
    }

    @Test public void lateFinishRoutesSuccessToFailureFeedback() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        AtomicLong clock = new AtomicLong();
        try {
            SyncTask task = new SyncTask(1, timer, clock::get);
            clock.set(1_000_000L);
            task.finish();
            java.util.concurrent.atomic.AtomicBoolean failed = new java.util.concurrent.atomic.AtomicBoolean();
            task.deliverResult(() -> fail("overdue success"), () -> failed.set(true));
            assertTrue(failed.get());
        } finally { timer.shutdownNow(); }
    }

    private static class Connection extends HttpURLConnection {
        boolean disconnected;
        Connection() throws Exception { super(new URL("https://example.test/sync")); }
        @Override public void disconnect() { disconnected = true; }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() {}
    }
}
