package com.mica.browser.proxy;

import android.os.Handler;
import android.os.Looper;
import android.test.InstrumentationTestCase;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Real persistence/epoch helpers on Android loopers; no Manager, core, routing, or files. */
@SuppressWarnings("deprecation")
public final class RoutingPersistenceDeviceTest extends InstrumentationTestCase {
    private ExecutorService worker;
    private Handler main;
    private RoutingEpoch epoch;
    private RoutingPersistence persistence;
    private final AtomicReference<Throwable> asynchronousFailure = new AtomicReference<>();

    @Override protected void setUp() throws Exception {
        super.setUp();
        worker = Executors.newSingleThreadExecutor();
        main = new Handler(Looper.getMainLooper());
        epoch = new RoutingEpoch();
        persistence = new RoutingPersistence(epoch, worker, task -> {
            if (!main.post(task)) throw new java.util.concurrent.RejectedExecutionException("Main looper rejected delivery");
        }, failure -> { throw new AssertionError("Unexpected dispatch rejection", failure); });
    }

    @Override protected void tearDown() throws Exception {
        try {
            worker.shutdownNow();
            assertTrue("Worker did not terminate", worker.awaitTermination(5, TimeUnit.SECONDS));
        } finally {
            super.tearDown();
        }
    }

    public void testWriteRunsOffMainAndSuccessReturnsOnMain() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();
        long token = epoch.begin();
        getInstrumentation().runOnMainSync(() -> persistence.submit(token, () -> {
            assertWorkerThread();
            writes.incrementAndGet();
        }, result(done, true, "")));
        await(done);
        assertEquals(1, writes.get());
    }

    public void testQueuedOldTokenIsRejectedAndNewTokenSucceeds() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(2);
        AtomicInteger oldWrites = new AtomicInteger();
        AtomicInteger newWrites = new AtomicInteger();
        worker.execute(() -> {
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS))
                    asynchronousFailure.compareAndSet(null, new AssertionError("Worker gate timed out"));
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                asynchronousFailure.compareAndSet(null, failure);
            }
        });
        try {
            assertTrue("Worker gate not entered", entered.await(5, TimeUnit.SECONDS));
            long old = epoch.begin();
            getInstrumentation().runOnMainSync(() -> persistence.submit(old, () -> {
                assertWorkerThread();
                oldWrites.incrementAndGet();
            }, result(done, false, "superseded")));
            long current = epoch.begin();
            getInstrumentation().runOnMainSync(() -> persistence.submit(current, () -> {
                assertWorkerThread();
                newWrites.incrementAndGet();
            }, result(done, true, "")));
        } finally {
            release.countDown();
        }
        await(done);
        assertEquals("Stale queued write must never execute", 0, oldWrites.get());
        assertEquals(1, newWrites.get());
    }

    public void testIOExceptionReturnsFailureOnMainRatherThanSuccess() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();
        long token = epoch.begin();
        getInstrumentation().runOnMainSync(() -> persistence.submit(token, () -> {
            assertWorkerThread();
            writes.incrementAndGet();
            throw new IOException("injected-device-write-failure");
        }, result(done, false, "injected-device-write-failure")));
        await(done);
        assertEquals(1, writes.get());
    }

    public void testSubmittedWriteMayFinishAfterNewIntentWithoutPersistence() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();
        AtomicReference<String> stored = new AtomicReference<>("initial");
        long token = epoch.begin();
        getInstrumentation().runOnMainSync(() -> persistence.submit(token, () -> {
            assertWorkerThread();
            // A newer intent need not submit a write (for example, unsupported routing).
            // Already-entered synchronous IO is not revoked by that intent.
            epoch.begin();
            stored.set("previous-submitted-selection");
            writes.incrementAndGet();
        }, result(done, false, "superseded")));
        await(done);
        assertEquals(1, writes.get());
        assertEquals("previous-submitted-selection", stored.get());
        assertFalse(epoch.isCurrent(token));
    }

    private void assertWorkerThread() throws IOException {
        try {
            assertNotSame("Write must not run on main", Looper.getMainLooper(), Looper.myLooper());
        } catch (AssertionError failure) {
            asynchronousFailure.compareAndSet(null, failure);
            throw new IOException("Incorrect write thread", failure);
        }
    }

    private RoutingPersistence.Result result(CountDownLatch done, boolean expectedOk, String errorPart) {
        return (ok, error) -> {
            try {
                assertSame("Result must run on main", Looper.getMainLooper(), Looper.myLooper());
                assertEquals(expectedOk, ok);
                if (expectedOk) assertEquals("", error);
                else {
                    assertNotNull(error);
                    assertTrue("Missing error detail: " + error, error.contains(errorPart));
                }
            } catch (Throwable failure) {
                asynchronousFailure.compareAndSet(null, failure);
            } finally {
                done.countDown();
            }
        };
    }

    private void await(CountDownLatch done) throws Exception {
        assertTrue("Result delivery timed out", done.await(10, TimeUnit.SECONDS));
        Throwable failure = asynchronousFailure.get();
        if (failure != null) throw new AssertionError("Asynchronous assertion failed", failure);
    }
}
