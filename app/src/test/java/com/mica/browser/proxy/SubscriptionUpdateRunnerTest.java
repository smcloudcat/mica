package com.mica.browser.proxy;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Exercises the actual production dispatcher, without Android, network or stored credentials. */
public class SubscriptionUpdateRunnerTest {
    private static final class Queue implements Executor {
        final List<Runnable> jobs = new ArrayList<>();
        @Override public synchronized void execute(Runnable job) { jobs.add(job); }
        void run() { Runnable job; synchronized (this) { job = jobs.remove(0); } job.run(); }
        synchronized int size() { return jobs.size(); }
    }
    private SubscriptionUpdateRunner<String> runner(Executor worker, Executor main) {
        return new SubscriptionUpdateRunner<>(worker, main, () -> "busy", e -> "failed", e -> {});
    }
    @Test public void loadingDeferredAndEveryCallbackDeliveredByMain() {
        Queue worker = new Queue(), main = new Queue();
        SubscriptionUpdateRunner<String> r = runner(worker, main);
        List<String> results = new ArrayList<>(); int[] loads = {0};
        r.submit(() -> { loads[0]++; return "empty"; }, results::add);
        r.submit(() -> { fail("busy operation ran"); return "bad"; }, results::add);
        assertTrue(r.busy()); assertEquals(0, loads[0]); assertTrue(results.isEmpty());
        worker.run(); assertFalse(r.busy()); assertEquals(1, loads[0]); assertTrue(results.isEmpty());
        main.run(); main.run(); assertEquals("busy", results.get(0)); assertEquals("empty", results.get(1));
    }
    @Test public void simultaneousCallersAcceptOnlyOneOperation() throws Exception {
        Queue worker = new Queue(), main = new Queue();
        SubscriptionUpdateRunner<String> r = runner(worker, main);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger runs = new AtomicInteger();
        Runnable request = () -> {
            try { start.await(); } catch (InterruptedException e) { throw new AssertionError(e); }
            r.submit(() -> { runs.incrementAndGet(); return "ok"; }, value -> {});
        };
        Thread a = new Thread(request), b = new Thread(request); a.start(); b.start(); start.countDown();
        a.join(5000); b.join(5000); assertFalse(a.isAlive()); assertFalse(b.isAlive());
        assertEquals(1, worker.size()); worker.run(); assertEquals(1, runs.get()); assertFalse(r.busy());
    }
    @Test public void operationFailureAndErrorAlwaysReleaseFlight() {
        Queue worker = new Queue(), main = new Queue();
        SubscriptionUpdateRunner<String> r = runner(worker, main); List<String> results = new ArrayList<>();
        r.submit(() -> { throw new IllegalStateException("load"); }, results::add);
        worker.run(); assertFalse(r.busy()); assertTrue(results.isEmpty()); main.run();
        assertEquals("failed", results.get(0));
        r.submit(() -> { throw new AssertionError("fatal"); }, results::add);
        try { worker.run(); fail("must not swallow VM/programming errors"); } catch (AssertionError expected) {
            assertEquals("fatal", expected.getMessage());
        }
        assertFalse(r.busy()); r.submit(() -> "retry", results::add); worker.run(); main.run();
        assertEquals("retry", results.get(1));
    }
    @Test public void workerAndMainRejectionReleaseWithoutCallerCallbackFallback() {
        Queue worker = new Queue(), main = new Queue(); List<String> results = new ArrayList<>();
        Executor reject = job -> { throw new RejectedExecutionException("fake"); };
        SubscriptionUpdateRunner<String> rejected = runner(reject, main);
        rejected.submit(() -> "never", results::add); assertFalse(rejected.busy()); assertTrue(results.isEmpty());
        main.run(); assertEquals("failed", results.get(0));
        SubscriptionUpdateRunner<String> noMain = runner(worker, reject);
        noMain.submit(() -> "ok", value -> fail("must not fallback")); worker.run(); assertFalse(noMain.busy());
        noMain.submit(() -> "retry", value -> fail("must not fallback")); assertEquals(1, worker.size());
        worker.run(); assertFalse(noMain.busy());
    }
    @Test public void callbackExceptionDoesNotHoldBusy() {
        Queue worker = new Queue(), main = new Queue(); SubscriptionUpdateRunner<String> r = runner(worker, main);
        r.submit(() -> "ok", value -> { throw new IllegalStateException("callback"); }); worker.run();
        try { main.run(); fail("callback error expected"); } catch (IllegalStateException expected) { }
        assertFalse(r.busy());
    }
}
