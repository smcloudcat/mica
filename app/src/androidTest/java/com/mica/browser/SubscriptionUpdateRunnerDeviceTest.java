package com.mica.browser.proxy;

import android.os.Handler;
import android.os.Looper;
import android.test.InstrumentationTestCase;
import com.mica.browser.app.AppExecutors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Actual production runner with Android dispatchers, no subscriptions or network. */
@SuppressWarnings("deprecation")
public final class SubscriptionUpdateRunnerDeviceTest extends InstrumentationTestCase {
    public void testSnapshotCopiesEveryMutableSubscriptionFieldWithoutStorage() {
        ProxyStore.Sub source = new ProxyStore.Sub();
        source.id = "synthetic-id"; source.name = "synthetic"; source.url = "https://invalid.test/";
        source.ts = 123; source.count = 2;
        java.util.List<ProxyStore.Sub> input = new java.util.ArrayList<>(); input.add(source);
        java.util.List<ProxyStore.Sub> copy = ProxyUpdater.copySubscriptions(input);
        source.id = "changed"; source.name = "changed"; source.url = "changed";
        source.ts = 999; source.count = 99; input.clear();
        assertEquals(1, copy.size()); assertEquals("synthetic-id", copy.get(0).id);
        assertEquals("synthetic", copy.get(0).name); assertEquals("https://invalid.test/", copy.get(0).url);
        assertEquals(123L, copy.get(0).ts); assertEquals(2, copy.get(0).count);
    }
    public void testProductionDueFilterPreservesForceAndEmptyUrlSemantics() {
        ProxyStore.Sub sub = new ProxyStore.Sub();
        long now = ProxyUpdater.INTERVAL_MS * 2;
        sub.url = "https://invalid.test/"; sub.ts = now;
        assertFalse(ProxyUpdater.shouldUpdate(sub, false, now));
        assertTrue(ProxyUpdater.shouldUpdate(sub, true, now));
        sub.ts = now - ProxyUpdater.INTERVAL_MS;
        assertTrue(ProxyUpdater.shouldUpdate(sub, false, now));
        sub.url = ""; assertFalse(ProxyUpdater.shouldUpdate(sub, true, now));
        sub.url = null; assertFalse(ProxyUpdater.shouldUpdate(sub, true, now));
    }

    public void testLoadingRunsOffMainAndResultRunsOnMain() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Handler handler = new Handler(Looper.getMainLooper());
        SubscriptionUpdateRunner<String> runner = new SubscriptionUpdateRunner<>(AppExecutors.single(),
                job -> { if (!handler.post(job)) throw new RejectedExecutionException("looper stopped"); },
                () -> "busy", e -> "failed", e -> failure.set(e));
        getInstrumentation().runOnMainSync(() -> runner.submit(() -> {
            if (Looper.myLooper() == Looper.getMainLooper()) failure.set(new AssertionError("worker on main"));
            return "ok";
        }, result -> {
            if (Looper.myLooper() != Looper.getMainLooper()) failure.set(new AssertionError("callback off main"));
            if (!"ok".equals(result)) failure.set(new AssertionError(result));
            done.countDown();
        }));
        assertTrue(done.await(5, TimeUnit.SECONDS));
        if (failure.get() != null) throw new AssertionError(failure.get());
        assertFalse(runner.busy());
    }
}
