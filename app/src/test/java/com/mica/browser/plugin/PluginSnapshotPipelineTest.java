package com.mica.browser.plugin;

import org.junit.Test;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import static org.junit.Assert.*;

public class PluginSnapshotPipelineTest {
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        boolean reject;
        public void execute(Runnable runnable) {
            if (reject) throw new RejectedExecutionException("test rejection");
            tasks.add(runnable);
        }
        void drain() { while (!tasks.isEmpty()) tasks.remove().run(); }
    }

    @Test public void coldStartPreservesStartAndFinishAndSeedsOnceOffCaller() {
        Queue worker = new Queue(), ui = new Queue();
        List<String> calls = new ArrayList<>();
        PluginSnapshotPipeline<String> pipeline = new PluginSnapshotPipeline<>(worker, ui,
                () -> calls.add("seed"), () -> { calls.add("load"); return "snapshot"; },
                failure -> fail(failure.toString()));
        pipeline.request(value -> calls.add("start:" + value));
        pipeline.request(value -> calls.add("finish:" + value));
        assertTrue(calls.isEmpty());
        worker.drain();
        assertEquals(Arrays.asList("seed", "load"), calls);
        ui.drain();
        assertEquals(Arrays.asList("seed", "load", "start:snapshot", "finish:snapshot"), calls);
        pipeline.invalidate();
        pipeline.request(value -> { });
        worker.drain();
        assertEquals(1, java.util.Collections.frequency(calls, "seed"));
        assertEquals(2, java.util.Collections.frequency(calls, "load"));
    }

    @Test public void invalidationBeforeWorkerDropsOldRequestAndDoesNotPublish() {
        Queue worker = new Queue(), ui = new Queue();
        int[] loads = {0}, deliveries = {0};
        PluginSnapshotPipeline<String> pipeline = new PluginSnapshotPipeline<>(worker, ui,
                () -> { }, () -> "v" + ++loads[0], failure -> fail());
        pipeline.request(value -> deliveries[0]++);
        pipeline.invalidate();
        worker.drain(); ui.drain();
        assertEquals(0, loads[0]);
        assertNull(pipeline.current());
        assertEquals(0, deliveries[0]);
    }

    @Test public void invalidationDuringLoadCannotRepublishOldSnapshot() {
        Queue worker = new Queue(), ui = new Queue();
        List<PluginSnapshotPipeline<String>> owner = new ArrayList<>();
        PluginSnapshotPipeline<String> pipeline = new PluginSnapshotPipeline<>(worker, ui,
                () -> { }, () -> { owner.get(0).invalidate(); return "old"; }, failure -> fail());
        owner.add(pipeline);
        pipeline.request(value -> fail("stale delivery"));
        worker.drain(); ui.drain();
        assertNull(pipeline.current());
    }

    @Test public void queuedDeliveryIsRejectedAfterInvalidation() {
        Queue worker = new Queue(), ui = new Queue();
        PluginSnapshotPipeline<String> pipeline = new PluginSnapshotPipeline<>(worker, ui,
                () -> { }, () -> "old", failure -> fail());
        pipeline.request(value -> fail("retired result"));
        worker.drain();
        assertEquals("old", pipeline.current());
        pipeline.invalidate(); ui.drain();
        assertNull(pipeline.current());
    }

    @Test public void lateResultAfterSameUrlNewDocumentOrCloseIsNotEvaluated() {
        Queue worker = new Queue(), ui = new Queue();
        PluginDocumentTokens documents = new PluginDocumentTokens();
        String url = "https://example.com/";
        documents.begin(url);
        long first = documents.document(url);
        int[] evaluates = {0};
        PluginSnapshotPipeline<String> pipeline = new PluginSnapshotPipeline<>(worker, ui,
                () -> { }, () -> "code", failure -> fail());
        pipeline.request(value -> { if (documents.document(url) == first) evaluates[0]++; });
        worker.drain();
        documents.begin(url);
        ui.drain();
        assertEquals(0, evaluates[0]);
        long second = documents.document(url);
        pipeline.request(value -> { if (documents.document(url) == second) evaluates[0]++; });
        worker.drain(); documents.revoke(); ui.drain();
        assertEquals(0, evaluates[0]);
    }

    @Test public void consumerRunsWithoutPipelineMonitorAndInvalidationDoesNotBlock() throws Exception {
        Queue worker = new Queue(), ui = new Queue();
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch invalidated = new java.util.concurrent.CountDownLatch(1);
        PluginSnapshotPipeline<String> pipeline = new PluginSnapshotPipeline<>(worker, ui,
                () -> { }, () -> "code", failure -> fail(failure.toString()));
        pipeline.request(value -> {
            assertFalse(Thread.holdsLock(pipeline));
            entered.countDown();
            try { assertTrue(release.await(5, java.util.concurrent.TimeUnit.SECONDS)); }
            catch (InterruptedException failure) { throw new AssertionError(failure); }
        });
        worker.drain();
        Thread delivering = new Thread(ui::drain);
        delivering.start();
        assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
        Thread clearing = new Thread(() -> { pipeline.invalidate(); invalidated.countDown(); });
        clearing.start();
        try { assertTrue(invalidated.await(5, java.util.concurrent.TimeUnit.SECONDS)); }
        finally { release.countDown(); delivering.join(5000); clearing.join(5000); }
        assertNull(pipeline.current());
    }

    @Test public void workerAndUiRejectionAreExplicitAndNeverRunInline() {
        Queue worker = new Queue(), ui = new Queue();
        List<Throwable> failures = new ArrayList<>();
        int[] seeds = {0};
        PluginSnapshotPipeline<String> pipeline = new PluginSnapshotPipeline<>(worker, ui,
                () -> seeds[0]++, () -> "code", failures::add);
        worker.reject = true;
        pipeline.request(value -> fail());
        assertEquals(0, seeds[0]); assertEquals(1, failures.size());
        worker.reject = false; ui.reject = true;
        pipeline.request(value -> fail()); worker.drain();
        assertEquals(1, seeds[0]); assertEquals(2, failures.size());
        assertTrue(failures.get(0) instanceof RejectedExecutionException);
        assertTrue(failures.get(1) instanceof RejectedExecutionException);
    }
}
