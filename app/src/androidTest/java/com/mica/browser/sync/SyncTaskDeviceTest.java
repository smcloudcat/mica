package com.mica.browser.sync;

import android.test.InstrumentationTestCase;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Platform-only lifecycle tests: no files, credentials, network or server access. */
@SuppressWarnings("deprecation")
public final class SyncTaskDeviceTest extends InstrumentationTestCase {
    public void testCancelDisconnectsAndRevokesQueuedCompletion() throws Exception {
        SyncTask task = new SyncTask();
        Connection connection = new Connection();
        try {
            task.attach(connection);
            task.cancel();
            assertTrue(connection.disconnected.await(1, TimeUnit.SECONDS));
            try { task.check(); fail("Cancelled task accepted work"); }
            catch (IOException expected) { assertFalse(expected instanceof SocketTimeoutException); }
            task.finish();
            assertFalse(task.deliver(() -> fail("Cancelled callback delivered")));
        } finally { task.cancel(); task.finish(); }
    }

    public void testDeadlineDisconnectsAndReportsFailureOnAndroid() throws Exception {
        java.util.concurrent.ScheduledExecutorService timer =
                java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        SyncTask task = new SyncTask(200, timer, System::nanoTime);
        Connection connection = new Connection();
        try {
            task.attach(connection);
            assertTrue(connection.disconnected.await(5, TimeUnit.SECONDS));
            try { task.check(); fail("Overdue task accepted work"); }
            catch (SocketTimeoutException expected) { assertNotNull(expected.getMessage()); }
            task.finish();
            final boolean[] failure = {false};
            task.deliverResult(() -> fail("Overdue success delivered"), () -> failure[0] = true);
            assertTrue(failure[0]);
            Connection late = new Connection();
            try { task.attach(late); fail("Late attachment accepted"); }
            catch (SocketTimeoutException expected) {
                assertTrue(late.disconnected.await(1, TimeUnit.SECONDS));
            }
        } finally { task.cancel(); task.finish(); timer.shutdownNow(); }
    }

    public void testOwnerReplacementRejectsStaleCallbackOnAndroid() {
        SyncTask.Owner owner = new SyncTask.Owner();
        SyncTask old = new SyncTask();
        SyncTask next = new SyncTask();
        try {
            assertTrue(owner.attach(old));
            old.finish();
            assertTrue(owner.attach(next));
            assertFalse(owner.complete(old));
            assertFalse(old.deliver(() -> fail("Stale completion delivered")));
            assertTrue(owner.complete(next));
        } finally { owner.close(); old.cancel(); old.finish(); next.cancel(); next.finish(); }
    }

    private static final class Connection extends HttpURLConnection {
        final CountDownLatch disconnected = new CountDownLatch(1);
        Connection() throws Exception { super(new URL("https://example.invalid/offline-test")); }
        @Override public void disconnect() { disconnected.countDown(); }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() { throw new AssertionError("No network permitted"); }
    }
}
