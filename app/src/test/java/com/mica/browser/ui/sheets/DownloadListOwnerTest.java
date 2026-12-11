package com.mica.browser.ui.sheets;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.Assert.*;

/** Deterministic download owner tests: no Looper, provider, Activity, or user records. */
public final class DownloadListOwnerTest {
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        @Override public void execute(Runnable job) { jobs.addLast(job); }
        void run() { jobs.removeFirst().run(); }
    }

    @Test public void queriesAreDeferredAndCoalesceToOneWorkerSlot() {
        Queue worker = new Queue();
        Queue main = new Queue();
        int[] queries = {0};
        List<String> rendered = new ArrayList<>();
        ListQueryOwner<String> owner = new ListQueryOwner<>(worker, main, filter -> {
            queries[0]++;
            return filter;
        }, () -> true, rendered::add, error -> fail(error.toString()));
        for (int i = 0; i < 1000; i++) owner.query("download-" + i);
        assertEquals(0, queries[0]);
        assertEquals(1, worker.jobs.size());
        worker.run();
        assertEquals(1, queries[0]);
        assertTrue(rendered.isEmpty());
        main.run();
        assertEquals(Arrays.asList("download-999"), rendered);
    }

    @Test public void staleResultAndStaleFailureCannotReplaceNewSnapshot() {
        Queue worker = new Queue();
        Queue main = new Queue();
        List<String> rendered = new ArrayList<>();
        int[] failures = {0};
        ListQueryOwner<String> owner = new ListQueryOwner<>(worker, main, filter -> {
            if ("failed".equals(filter)) throw new IllegalStateException("provider failed");
            return filter;
        }, () -> true, rendered::add, error -> failures[0]++);
        owner.query("old");
        worker.run();
        owner.query("failed");
        worker.run();
        owner.query("new");
        worker.run();
        while (!main.jobs.isEmpty()) main.run();
        assertEquals(Arrays.asList("new"), rendered);
        assertEquals(0, failures[0]);
    }

    @Test public void closeDuringSourceSuppressesResultAndPendingQuery() {
        Queue worker = new Queue();
        Queue main = new Queue();
        @SuppressWarnings("unchecked") ListQueryOwner<String>[] owner = new ListQueryOwner[1];
        int[] queries = {0};
        owner[0] = new ListQueryOwner<>(worker, main, filter -> {
            queries[0]++;
            owner[0].query("pending");
            owner[0].close();
            return "late";
        }, () -> true, result -> fail("closed owner rendered"),
                error -> fail("closed owner reported error"));
        owner[0].query(null);
        worker.run();
        while (!main.jobs.isEmpty()) main.run();
        assertEquals(1, queries[0]);
        assertTrue(worker.jobs.isEmpty());
        assertFalse(owner[0].isActive());
    }

    @Test public void dismissBeforeDetachAndReplacementNeverRenderOldUi() {
        Queue worker = new Queue();
        Queue main = new Queue();
        boolean[] visible = {true};
        List<String> rendered = new ArrayList<>();
        ListQueryOwner<String> old = new ListQueryOwner<>(worker, main, filter -> "old",
                () -> visible[0], result -> fail("dismissed sheet rendered"),
                error -> fail("dismissed sheet reported error"));
        old.query(null);
        worker.run();
        visible[0] = false;
        ListQueryOwner<String> replacement = new ListQueryOwner<>(worker, main, filter -> "new",
                () -> true, rendered::add, error -> fail(error.toString()));
        replacement.query(null);
        worker.run();
        while (!main.jobs.isEmpty()) main.run();
        assertFalse(old.isActive());
        assertEquals(Arrays.asList("new"), rendered);
    }

    @Test public void providerAndWorkerFailuresAreNotRenderedAsEmptySuccess() {
        Queue worker = new Queue();
        Queue main = new Queue();
        List<RuntimeException> failures = new ArrayList<>();
        ListQueryOwner<String> owner = new ListQueryOwner<>(worker, main, filter -> {
            throw new SecurityException("provider denied");
        }, () -> true, result -> fail("failure rendered as success"), failures::add);
        owner.query(null);
        worker.run();
        assertTrue(failures.isEmpty());
        main.run();
        assertTrue(failures.get(0) instanceof SecurityException);
        ListQueryOwner<String> rejected = new ListQueryOwner<>(job -> {
            throw new RejectedExecutionException("full");
        }, main, filter -> "never", () -> true,
                result -> fail("rejected worker rendered"), failures::add);
        rejected.query(null);
        assertEquals(2, failures.size());
        assertTrue(failures.get(1) instanceof RejectedExecutionException);
    }

    @Test public void falseHandlerPostClosesOwnerWithoutWorkerUiOrRetry() {
        Queue worker = new Queue();
        int[] posts = {0};
        ListQueryOwner<String> owner = new ListQueryOwner<>(worker,
                DownloadListSource.checkedMain(job -> { posts[0]++; return false; }),
                filter -> "snapshot", () -> true,
                result -> fail("rendered on rejecting worker"),
                error -> fail("UI error invoked on worker"));
        owner.query(null);
        worker.run();
        assertEquals(1, posts[0]);
        assertFalse(owner.isActive());
        owner.query("ignored");
        assertTrue(worker.jobs.isEmpty());
    }
}
