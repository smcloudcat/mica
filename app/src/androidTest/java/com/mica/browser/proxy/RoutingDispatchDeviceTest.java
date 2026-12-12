package com.mica.browser.proxy;

import android.os.Handler;
import android.os.Looper;
import android.test.InstrumentationTestCase;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Real helper and Android main looper, fake controller only; not WebView end-to-end routing. */
@SuppressWarnings("deprecation")
public final class RoutingDispatchDeviceTest extends InstrumentationTestCase {
    private ExecutorService worker;
    private RoutingEpoch epoch;
    private RoutingDispatch dispatch;
    private Controller controller;
    private final AtomicReference<Throwable> failure = new AtomicReference<>();

    private static final class Controller implements RoutingDispatch.Controller {
        final List<Runnable> completions = new ArrayList<>();
        @Override public void submit(Runnable completion) { completions.add(completion); }
    }

    @Override protected void setUp() throws Exception {
        super.setUp();
        worker = Executors.newSingleThreadExecutor();
        epoch = new RoutingEpoch();
        controller = new Controller();
        Handler main = new Handler(Looper.getMainLooper());
        dispatch = new RoutingDispatch(epoch, task -> {
            if (!main.post(task)) throw new RejectedExecutionException("main unavailable");
        }, error -> failure.compareAndSet(null, error));
    }

    @Override protected void tearDown() throws Exception {
        try {
            worker.shutdownNow();
            assertTrue("Worker did not terminate", worker.awaitTermination(5, TimeUnit.SECONDS));
        } finally { super.tearDown(); }
    }

    public void testStaleTokenSkipsControllerAndCancelsOnMain() throws Exception {
        long stale = epoch.begin();
        epoch.begin();
        CountDownLatch done = new CountDownLatch(1);
        worker.submit(() -> dispatch.submit(stale, controller, () -> fail("Stale publication"),
                onMain(done, () -> {}))).get(5, TimeUnit.SECONDS);
        await(done);
        assertEquals(0, controller.completions.size());
    }

    public void testOutOfOrderWorkerCompletionsPublishOnlyNewIntentOnMain() throws Exception {
        CountDownLatch done = new CountDownLatch(2);
        AtomicInteger publications = new AtomicInteger();
        AtomicInteger cancellations = new AtomicInteger();
        getInstrumentation().runOnMainSync(() -> {
            dispatch.submit(epoch.begin(), controller, () -> fail("Old publication"),
                    onMain(done, cancellations::incrementAndGet));
            dispatch.submit(epoch.begin(), controller, onMain(done, publications::incrementAndGet),
                    () -> fail("New cancellation"));
        });
        assertEquals(2, controller.completions.size());
        worker.submit(() -> {
            assertNotSame(Looper.getMainLooper(), Looper.myLooper());
            controller.completions.get(1).run();
            controller.completions.get(0).run();
        }).get(5, TimeUnit.SECONDS);
        await(done);
        assertEquals(1, publications.get());
        assertEquals(1, cancellations.get());
    }

    public void testIntentChangesAfterCompletionEnqueuesBeforeMainDrains() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        getInstrumentation().runOnMainSync(() -> {
            dispatch.submit(epoch.begin(), controller, () -> fail("Queued stale publication"),
                    onMain(done, () -> {}));
            try {
                // Main cannot drain the posted completion until this main task returns.
                worker.submit(() -> controller.completions.get(0).run()).get(5, TimeUnit.SECONDS);
                epoch.begin();
            } catch (Exception error) { failure.compareAndSet(null, error); }
        });
        await(done);
    }

    public void testRejectedMainDeliveryLogsOnWorkerWithoutUiFallback() throws Exception {
        CountDownLatch logged = new CountDownLatch(1);
        RejectedExecutionException rejected = new RejectedExecutionException("injected main rejection");
        RoutingDispatch rejecting = new RoutingDispatch(epoch, task -> { throw rejected; }, error -> {
            try {
                assertSame(rejected, error);
                assertNotSame(Looper.getMainLooper(), Looper.myLooper());
            } catch (Throwable assertion) { failure.compareAndSet(null, assertion); }
            finally { logged.countDown(); }
        });
        rejecting.submit(epoch.begin(), controller, () -> fail("Worker publication fallback"),
                () -> fail("Worker cancellation fallback"));
        worker.submit(() -> controller.completions.get(0).run()).get(5, TimeUnit.SECONDS);
        await(logged);
    }

    private Runnable onMain(CountDownLatch done, Runnable assertion) {
        return () -> {
            try {
                assertSame("UI result must run on main", Looper.getMainLooper(), Looper.myLooper());
                assertion.run();
            } catch (Throwable error) { failure.compareAndSet(null, error); }
            finally { done.countDown(); }
        };
    }

    private void await(CountDownLatch done) throws Exception {
        assertTrue("Delivery timed out", done.await(10, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError("Asynchronous assertion failed", failure.get());
    }
}
