package com.mica.browser.data;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public final class HistoryWriteQueueTest {
    @Test public void executorRejectionRestoresIdleAndNextOfferCanRecover() throws Exception {
        RecoverableExecutor executor = new RecoverableExecutor();
        List<String> writes = new ArrayList<>();
        HistoryWriteQueue queue = new HistoryWriteQueue(new Object(),
                (url, title, ts) -> writes.add(url), executor);
        try {
            assertFalse(queue.offer("rejected", "title", 1));
            assertTrue(queue.awaitIdle(10));
            assertTrue(writes.isEmpty());
            executor.reject = false;
            assertTrue(queue.offer("accepted", "title", 2));
            executor.runPending();
            assertTrue(queue.awaitIdle(10));
            assertEquals(Collections.singletonList("accepted"), writes);
        } finally {
            queue.close();
        }
    }

    @Test public void startedWorkerCannotWriteInvalidatedVisitOrDiscardUnrelatedUrl() throws Exception {
        Object gate = new Object();
        CountDownLatch workerStarted = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> new Thread(() -> {
            workerStarted.countDown();
            r.run();
        }));
        List<String> writes = new ArrayList<>();
        HistoryWriteQueue queue = new HistoryWriteQueue(gate,
                (url, title, ts) -> writes.add(url), executor);
        try {
            synchronized (gate) {
                assertTrue(queue.offer("old", "old", 1));
                assertTrue(workerStarted.await(5, TimeUnit.SECONDS));
                // Worker is running, but cannot take even the first Visit before the gate.
                queue.invalidate(null);
                assertTrue(queue.offer("delete-A", "a", 2));
                assertTrue(queue.offer("keep-B", "b", 3));
                queue.invalidate("delete-A");
                assertTrue(queue.offer("new-after-clear", "new", 4));
            }
            assertTrue(queue.awaitIdle(5000));
            assertEquals(java.util.Arrays.asList("keep-B", "new-after-clear"), writes);
        } finally {
            queue.close();
        }
    }

    private static final class RecoverableExecutor extends AbstractExecutorService {
        boolean reject = true;
        boolean shutdown;
        Runnable pending;
        @Override public void execute(Runnable command) {
            if (reject || shutdown) throw new RejectedExecutionException("injected");
            pending = command;
        }
        void runPending() {
            Runnable command = pending;
            pending = null;
            command.run();
        }
        @Override public void shutdown() { shutdown = true; }
        @Override public List<Runnable> shutdownNow() {
            shutdown = true;
            return Collections.emptyList();
        }
        @Override public boolean isShutdown() { return shutdown; }
        @Override public boolean isTerminated() { return shutdown; }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return shutdown; }
    }
}
