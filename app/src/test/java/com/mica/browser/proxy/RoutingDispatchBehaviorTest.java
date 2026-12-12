package com.mica.browser.proxy;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.Assert.*;

/** Production helper with fake controller completions; not a WebView end-to-end test. */
public final class RoutingDispatchBehaviorTest {
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        boolean running;
        @Override public void execute(Runnable task) { jobs.add(task); }
        void run() {
            running = true;
            try { jobs.remove().run(); } finally { running = false; }
        }
    }

    private static final class Controller implements RoutingDispatch.Controller {
        final List<Runnable> completions = new ArrayList<>();
        @Override public void submit(Runnable completion) { completions.add(completion); }
        void complete(int index) { completions.get(index).run(); }
    }

    private RoutingDispatch dispatch(RoutingEpoch epoch, Queue main) {
        return new RoutingDispatch(epoch, main, failure -> fail("Unexpected rejection: " + failure));
    }

    @Test public void staleTokenNeverSubmitsAndCancellationIsQueuedOnMain() {
        RoutingEpoch epoch = new RoutingEpoch();
        Queue main = new Queue();
        Controller controller = new Controller();
        int[] cancelled = {0};
        long stale = epoch.begin();
        epoch.begin();
        dispatch(epoch, main).submit(stale, controller, () -> fail("Stale publication"), () -> {
            assertTrue(main.running);
            cancelled[0]++;
        });
        assertTrue(controller.completions.isEmpty());
        assertEquals(0, cancelled[0]);
        main.run();
        assertEquals(1, cancelled[0]);
    }

    @Test public void outOfOrderOldCompletionCannotPublishOverNewCompletion() {
        RoutingEpoch epoch = new RoutingEpoch();
        Queue main = new Queue();
        Controller controller = new Controller();
        RoutingDispatch dispatch = dispatch(epoch, main);
        String[] active = {"initial"};
        int[] cancelled = {0};
        dispatch.submit(epoch.begin(), controller, () -> fail("Old publication"), () -> {
            assertTrue(main.running);
            cancelled[0]++;
        });
        dispatch.submit(epoch.begin(), controller, () -> {
            assertTrue(main.running);
            active[0] = "new";
        }, () -> fail("Current cancellation"));
        assertEquals(2, controller.completions.size());
        controller.complete(1);
        assertEquals("initial", active[0]);
        main.run();
        assertEquals("new", active[0]);
        controller.complete(0);
        assertEquals(0, cancelled[0]);
        main.run();
        assertEquals(1, cancelled[0]);
        assertEquals("new", active[0]);
    }

    @Test public void completionBecomesStaleWhileQueuedForMain() {
        RoutingEpoch epoch = new RoutingEpoch();
        Queue main = new Queue();
        Controller controller = new Controller();
        int[] cancelled = {0};
        dispatch(epoch, main).submit(epoch.begin(), controller, () -> fail("Queued stale publication"),
                () -> { assertTrue(main.running); cancelled[0]++; });
        controller.complete(0);
        epoch.begin();
        assertEquals(0, cancelled[0]);
        main.run();
        assertEquals(1, cancelled[0]);
    }

    @Test public void mainRejectionLogsWithoutControllerThreadUiFallback() {
        RoutingEpoch epoch = new RoutingEpoch();
        Controller controller = new Controller();
        List<RuntimeException> logged = new ArrayList<>();
        RejectedExecutionException rejected = new RejectedExecutionException("main unavailable");
        RoutingDispatch dispatch = new RoutingDispatch(epoch, task -> { throw rejected; }, logged::add);
        dispatch.submit(epoch.begin(), controller, () -> fail("Worker publication fallback"),
                () -> fail("Worker cancellation fallback"));
        assertTrue(logged.isEmpty());
        controller.complete(0);
        assertEquals(1, logged.size());
        assertSame(rejected, logged.get(0));
    }

    @Test public void staleCancellationRejectionLogsWithoutCallerUiFallback() {
        RoutingEpoch epoch = new RoutingEpoch();
        Controller controller = new Controller();
        List<RuntimeException> logged = new ArrayList<>();
        RejectedExecutionException rejected = new RejectedExecutionException("main unavailable");
        RoutingDispatch dispatch = new RoutingDispatch(epoch, task -> { throw rejected; }, logged::add);
        long stale = epoch.begin();
        epoch.begin();
        dispatch.submit(stale, controller, () -> fail("Stale publication"),
                () -> fail("Caller cancellation fallback"));
        assertTrue(controller.completions.isEmpty());
        assertEquals(1, logged.size());
        assertSame(rejected, logged.get(0));
    }
}
