package com.mica.browser.ui.sheets;

import android.os.Looper;
import android.test.InstrumentationTestCase;

import com.mica.browser.app.AppExecutors;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Fake data only: never launches MainActivity or touches Db/Prefs/user history. */
@SuppressWarnings("deprecation")
public final class ListQueryOwnerDeviceTest extends InstrumentationTestCase {
    private static final class Queue implements Executor {
        final List<Runnable> jobs = new ArrayList<>();
        @Override public void execute(Runnable job) { jobs.add(job); }
        void run(int index) { jobs.remove(index).run(); }
    }

    private ListQueryOwner<String> owner(Queue worker, Queue main, boolean[] shown,
            List<String> rendered, List<String> queried) {
        return new ListQueryOwner<>(worker, main, filter -> {
            queried.add(filter);
            return filter;
        }, () -> shown[0], rendered::add, error -> { throw new AssertionError(error); });
    }

    public void testLateFilterCannotOverwriteNewerFilter() {
        Queue worker = new Queue();
        Queue main = new Queue();
        List<String> rendered = new ArrayList<>();
        List<String> queried = new ArrayList<>();
        ListQueryOwner<String> owner = owner(worker, main, new boolean[]{true}, rendered, queried);
        owner.query("old");
        worker.run(0); // Old SQL completed, but delivery is still queued.
        owner.query("new");
        worker.run(0);
        main.run(1); // New delivery overtakes the old one.
        main.run(0);
        assertEquals(1, rendered.size());
        assertEquals("new", rendered.get(0));
    }

    public void testDismissBeforeAnimatedDetachSilencesQueuedUi() {
        Queue worker = new Queue();
        Queue main = new Queue();
        boolean[] shown = {true};
        List<String> rendered = new ArrayList<>();
        List<String> queried = new ArrayList<>();
        ListQueryOwner<String> owner = owner(worker, main, shown, rendered, queried);
        owner.query("old");
        worker.run(0);
        shown[0] = false; // Sheet.isShown becomes false before onDismiss/removeNow.
        main.run(0);
        owner.query("ignored");
        owner.mutate(() -> fail("dismissed owner must not accept mutations"));
        assertTrue(worker.jobs.isEmpty());
        assertTrue(rendered.isEmpty());
    }

    public void testOldOwnerCannotRenderIntoReplacement() {
        Queue worker = new Queue();
        Queue main = new Queue();
        List<String> oldRendered = new ArrayList<>();
        List<String> newRendered = new ArrayList<>();
        ListQueryOwner<String> old = owner(worker, main, new boolean[]{true},
                oldRendered, new ArrayList<>());
        old.query("old");
        worker.run(0);
        old.close();
        ListQueryOwner<String> replacement = owner(worker, main, new boolean[]{true},
                newRendered, new ArrayList<>());
        replacement.query("replacement");
        worker.run(0);
        main.run(0);
        main.run(0);
        assertTrue(oldRendered.isEmpty());
        assertEquals(1, newRendered.size());
        assertEquals("replacement", newRendered.get(0));
    }

    public void testAcceptedMutationFinishesAfterCloseWithoutQueryOrUi() {
        Queue worker = new Queue();
        Queue main = new Queue();
        List<String> rendered = new ArrayList<>();
        List<String> queried = new ArrayList<>();
        int[] writes = {0};
        ListQueryOwner<String> owner = owner(worker, main, new boolean[]{true}, rendered, queried);
        owner.mutate(() -> writes[0]++);
        owner.close();
        worker.run(0);
        assertEquals(1, writes[0]);
        assertTrue(queried.isEmpty());
        assertTrue(main.jobs.isEmpty());
        assertTrue(rendered.isEmpty());
    }

    public void testMutationRefreshKeepsCurrentFilterAndInvalidatesQueuedResult() {
        Queue worker = new Queue();
        Queue main = new Queue();
        List<String> rendered = new ArrayList<>();
        List<String> queried = new ArrayList<>();
        int[] writes = {0};
        ListQueryOwner<String> owner = owner(worker, main, new boolean[]{true}, rendered, queried);
        owner.query("kept-filter");
        worker.run(0);
        owner.mutate(() -> writes[0]++);
        assertEquals(0, writes[0]); // No mutation on the caller/UI turn.
        worker.run(0);
        main.run(0);
        main.run(0);
        assertEquals(1, writes[0]);
        assertEquals(1, rendered.size());
        assertEquals("kept-filter", rendered.get(0));
        assertEquals("kept-filter", queried.get(1));
    }

    public void testRapidFiltersCoalesceIntoOneQueuedWorkerAndLatestQuery() {
        Queue worker = new Queue();
        Queue main = new Queue();
        List<String> rendered = new ArrayList<>();
        List<String> queried = new ArrayList<>();
        ListQueryOwner<String> owner = owner(worker, main, new boolean[]{true}, rendered, queried);
        for (int i = 0; i < 1000; i++) owner.query("filter-" + i);
        assertEquals(1, worker.jobs.size());
        worker.run(0);
        main.run(0);
        assertEquals(1, queried.size());
        assertEquals("filter-999", rendered.get(0));
    }

    public void testWorkerRejectionReportsFailureWithoutThrowingAndCanRetry() {
        Queue worker = new Queue();
        Queue main = new Queue();
        boolean[] reject = {true};
        int[] failures = {0};
        List<String> rendered = new ArrayList<>();
        ListQueryOwner<String> owner = new ListQueryOwner<>(job -> {
            if (reject[0]) throw new RejectedExecutionException("test rejection");
            worker.execute(job);
        }, main, filter -> filter, () -> true, rendered::add, error -> failures[0]++);
        owner.query("rejected");
        assertEquals(1, failures[0]);
        reject[0] = false;
        owner.query("retry");
        worker.run(0);
        main.run(0);
        assertEquals("retry", rendered.get(0));
    }

    public void testMainRejectionClosesOwnerWithoutRetryOrWorkerUiCallback() {
        Queue worker = new Queue();
        int[] dispatches = {0};
        ListQueryOwner<String> owner = new ListQueryOwner<>(worker, job -> {
            dispatches[0]++;
            throw new RejectedExecutionException("test rejection");
        }, filter -> filter, () -> true,
                result -> fail("must not render on worker"),
                error -> fail("must not report UI failure on worker"));
        owner.query("result");
        worker.run(0);
        assertEquals(1, dispatches[0]);
        assertFalse(owner.isActive());
        owner.query("ignored");
        assertTrue(worker.jobs.isEmpty());
    }

    public void testAppExecutorsRunMutationAndQueryOffMainAndRenderOnMain() throws Exception {
        CountDownLatch delivered = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<ListQueryOwner<String>> active = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> {
            ListQueryOwner<String> owner = new ListQueryOwner<>(AppExecutors.single(),
                    AppExecutors::main, filter -> {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    failure.set(new AssertionError("query ran on main"));
                }
                return filter;
            }, () -> true, result -> {
                if (Looper.myLooper() != Looper.getMainLooper()) {
                    failure.set(new AssertionError("render ran off main"));
                }
                delivered.countDown();
            }, error -> { failure.set(error); delivered.countDown(); });
            active.set(owner);
            owner.mutate(() -> {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    failure.set(new AssertionError("mutation ran on main"));
                }
            });
        });
        try {
            assertTrue("result delivery timed out", delivered.await(5, TimeUnit.SECONDS));
            if (failure.get() != null) throw new AssertionError(failure.get());
        } finally {
            getInstrumentation().runOnMainSync(() -> active.get().close());
        }
    }
}
