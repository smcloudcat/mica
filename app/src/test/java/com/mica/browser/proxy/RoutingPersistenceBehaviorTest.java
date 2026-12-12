package com.mica.browser.proxy;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.Assert.*;

/** Deterministic checks of production persistence and dispatch, without Android or disk IO. */
public final class RoutingPersistenceBehaviorTest {
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        @Override public void execute(Runnable task) { jobs.add(task); }
        void run() { jobs.remove().run(); }
    }

    private RoutingPersistence persistence(RoutingEpoch epoch, Executor worker, Executor main) {
        return new RoutingPersistence(epoch, worker, main,
                failure -> fail("Unexpected dispatcher rejection: " + failure));
    }

    @Test public void staleQueuedWriteCannotOverrideCurrentClear() {
        RoutingEpoch epoch = new RoutingEpoch();
        Queue worker = new Queue(), main = new Queue();
        RoutingPersistence persistence = persistence(epoch, worker, main);
        String[] selected = {"initial"};
        List<Boolean> results = new ArrayList<>();
        persistence.submit(epoch.begin(), () -> selected[0] = "obsolete", (ok, error) -> {
            assertFalse(ok);
            assertTrue(error.contains("superseded"));
            results.add(ok);
        });
        persistence.submit(epoch.begin(), () -> selected[0] = "", (ok, error) -> {
            assertTrue(ok);
            assertEquals("", error);
            results.add(ok);
        });

        assertEquals("Caller must never perform IO", "initial", selected[0]);
        assertTrue(results.isEmpty());
        worker.run();
        assertEquals("Stale write must be skipped", "initial", selected[0]);
        worker.run();
        assertEquals("", selected[0]);
        assertTrue("Worker must not invoke results", results.isEmpty());
        main.run();
        main.run();
        assertEquals(2, results.size());
        assertEquals(Boolean.FALSE, results.get(0));
        assertEquals(Boolean.TRUE, results.get(1));
    }

    @Test public void failedWriteReportsFailureOnMainAndRetainsSelection() {
        RoutingEpoch epoch = new RoutingEpoch();
        Queue worker = new Queue(), main = new Queue();
        RoutingPersistence persistence = persistence(epoch, worker, main);
        String[] selected = {"durable"};
        List<Boolean> results = new ArrayList<>();
        persistence.submit(epoch.begin(), () -> { throw new IOException("disk full"); }, (ok, error) -> {
            assertFalse(ok);
            assertTrue(error.contains("not saved"));
            assertTrue(error.contains("disk full"));
            results.add(ok);
        });

        worker.run();
        assertTrue(results.isEmpty());
        main.run();
        assertEquals(1, results.size());
        assertEquals(Boolean.FALSE, results.get(0));
        assertEquals("durable", selected[0]);
    }

    @Test public void inFlightWriteIsNotRevocableButSerialNewerWriteEventuallyWins() {
        RoutingEpoch epoch = new RoutingEpoch();
        Queue worker = new Queue(), main = new Queue();
        RoutingPersistence persistence = persistence(epoch, worker, main);
        String[] selected = {"initial"};
        List<Boolean> results = new ArrayList<>();
        persistence.submit(epoch.begin(), () -> {
            persistence.submit(epoch.begin(), () -> selected[0] = "new", (ok, error) -> {
                assertTrue(ok);
                results.add(ok);
            });
            // A synchronous write already entered cannot be undone by advancing the epoch.
            selected[0] = "already-submitted-old";
        }, (ok, error) -> {
            assertFalse("Obsolete completion must not report success", ok);
            assertTrue(error.contains("superseded"));
            results.add(ok);
        });

        worker.run();
        assertEquals("already-submitted-old", selected[0]);
        assertTrue(results.isEmpty());
        worker.run();
        assertEquals("new", selected[0]);
        assertTrue(results.isEmpty());
        main.run();
        main.run();
        assertEquals(2, results.size());
        assertEquals(Boolean.FALSE, results.get(0));
        assertEquals(Boolean.TRUE, results.get(1));
    }

    @Test public void completionBecomesStaleWhileWaitingForMain() {
        RoutingEpoch epoch = new RoutingEpoch();
        Queue worker = new Queue(), main = new Queue();
        RoutingPersistence persistence = persistence(epoch, worker, main);
        List<Boolean> results = new ArrayList<>();
        persistence.submit(epoch.begin(), () -> {}, (ok, error) -> {
            assertFalse(ok);
            assertTrue(error.contains("superseded"));
            results.add(ok);
        });
        worker.run();
        epoch.begin();
        assertTrue(results.isEmpty());
        main.run();
        assertEquals(1, results.size());
        assertEquals(Boolean.FALSE, results.get(0));
    }

    @Test public void staleStartupCommitIsRejected() {
        RoutingEpoch epoch = new RoutingEpoch();
        long startup = epoch.current();
        epoch.begin();
        assertFalse(epoch.commit(startup, () -> fail("Old startup submitted")));
    }

    @Test public void staleCoreCommitIsRejected() {
        RoutingEpoch epoch = new RoutingEpoch();
        long core = epoch.begin();
        epoch.begin();
        assertFalse(epoch.commit(core, () -> fail("Old core published")));
    }

    @Test public void workerRejectionReportsFailureOnlyThroughMain() {
        RoutingEpoch epoch = new RoutingEpoch();
        Queue main = new Queue();
        Executor worker = task -> { throw new RejectedExecutionException("worker unavailable"); };
        RoutingPersistence persistence = persistence(epoch, worker, main);
        List<Boolean> results = new ArrayList<>();
        persistence.submit(epoch.begin(), () -> fail("Rejected write must not run"), (ok, error) -> {
            assertFalse(ok);
            assertTrue(error.contains("not saved"));
            assertTrue(error.contains("worker unavailable"));
            results.add(ok);
        });

        assertTrue("Caller must not invoke results", results.isEmpty());
        assertEquals(1, main.jobs.size());
        main.run();
        assertEquals(1, results.size());
        assertEquals(Boolean.FALSE, results.get(0));
    }

    @Test public void mainRejectionOnlyLogsAndNeverInvokesResultOnWorker() {
        RoutingEpoch epoch = new RoutingEpoch();
        Queue worker = new Queue();
        RejectedExecutionException rejected = new RejectedExecutionException("main unavailable");
        Executor main = task -> { throw rejected; };
        List<RuntimeException> logged = new ArrayList<>();
        RoutingPersistence persistence = new RoutingPersistence(epoch, worker, main, logged::add);
        int[] writes = {0};
        persistence.submit(epoch.begin(), () -> writes[0]++,
                (ok, error) -> fail("Result must not fall back to the worker"));

        assertEquals(0, writes[0]);
        assertTrue(logged.isEmpty());
        worker.run();
        assertEquals(1, writes[0]);
        assertEquals(1, logged.size());
        assertSame(rejected, logged.get(0));
        assertTrue(worker.jobs.isEmpty());
    }

    @Test public void workerAndMainRejectionOnlyLogsWithoutCallerResultFallback() {
        RoutingEpoch epoch = new RoutingEpoch();
        Executor worker = task -> { throw new RejectedExecutionException("worker unavailable"); };
        RejectedExecutionException rejected = new RejectedExecutionException("main unavailable");
        Executor main = task -> { throw rejected; };
        List<RuntimeException> logged = new ArrayList<>();
        RoutingPersistence persistence = new RoutingPersistence(epoch, worker, main, logged::add);
        persistence.submit(epoch.begin(), () -> fail("Rejected write must not run"),
                (ok, error) -> fail("Result must not fall back to the caller"));

        assertEquals(1, logged.size());
        assertSame(rejected, logged.get(0));
    }
}
