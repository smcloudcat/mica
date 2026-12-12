package com.mica.browser.ui.sheets;

import org.junit.Test;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import static org.junit.Assert.*;

public final class ProxyPanelMutationTest {
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        public void execute(Runnable job) { jobs.add(job); }
        void run() { jobs.remove().run(); }
    }
    private static final class Fixture {
        final Queue worker = new Queue(), main = new Queue();
        final List<String> writes = new ArrayList<>(), ui = new ArrayList<>();
        final List<Exception> errors = new ArrayList<>();
        boolean visible = true;
        final ProxyPanelMutation owner = new ProxyPanelMutation(worker, main, () -> visible, errors::add);
        void submit(String value) { owner.submit(() -> writes.add(value), e -> ui.add(e == null ? value : "failure")); }
    }

    @Test public void fifoWritesAreDeferredAndNeverLatestWins() {
        Fixture f = new Fixture();
        f.submit("first"); f.submit("second");
        assertTrue(f.writes.isEmpty());
        f.worker.run(); f.worker.run();
        assertEquals(Arrays.asList("first", "second"), f.writes);
        assertTrue(f.ui.isEmpty());
        f.main.run(); f.main.run();
        assertEquals(f.writes, f.ui);
    }

    @Test public void checkedFailureDoesNotPreventNextWrite() {
        Fixture f = new Fixture();
        f.owner.submit(() -> { throw new IOException("disk"); }, e -> f.ui.add(e == null ? "wrong-success" : "failure"));
        f.submit("next"); f.worker.run(); f.worker.run(); f.main.run(); f.main.run();
        assertEquals(Arrays.asList("failure", "next"), f.ui);
        assertEquals(Arrays.asList("next"), f.writes);
        assertEquals(1, f.errors.size());
    }

    @Test public void closeBeforeExecutionKeepsAcceptedWriteButRejectsNewWork() {
        Fixture f = new Fixture();
        f.submit("accepted"); f.owner.close(); f.submit("rejected");
        f.worker.run(); f.main.run();
        assertEquals(Arrays.asList("accepted"), f.writes);
        assertTrue(f.ui.isEmpty()); assertTrue(f.worker.jobs.isEmpty());
    }

    @Test public void closeDuringExecutionSuppressesCompletionWithoutRollback() {
        Fixture f = new Fixture();
        f.owner.submit(() -> { f.owner.close(); f.writes.add("committed"); }, e -> f.ui.add("late"));
        f.worker.run(); f.main.run();
        assertEquals(Arrays.asList("committed"), f.writes); assertTrue(f.ui.isEmpty());
    }

    @Test public void closeAfterWorkerBeforeMainDiscardsResult() {
        Fixture f = new Fixture();
        f.submit("committed"); f.worker.run(); f.owner.close(); f.main.run();
        assertTrue(f.ui.isEmpty());
    }

    @Test public void detachedDestroyedOrReplacedOwnerDropsUi() {
        Fixture f = new Fixture();
        f.submit("committed"); f.worker.run(); f.visible = false; f.main.run();
        f.visible = true; f.submit("resurrection");
        assertTrue(f.ui.isEmpty()); assertTrue(f.worker.jobs.isEmpty());
    }

    @Test public void invisibleOwnerRejectsFetchSubmission() {
        Fixture f = new Fixture(); f.visible = false;
        assertFalse(f.owner.submit(() -> fail("must not write"), e -> fail("must not render")));
        assertTrue(f.worker.jobs.isEmpty());
    }

    @Test public void workerRejectionReportsFailureOnlyOnMain() {
        Queue main = new Queue(); List<Exception> ui = new ArrayList<>();
        ProxyPanelMutation owner = new ProxyPanelMutation(r -> { throw new RejectedExecutionException("full"); }, main,
                () -> true, e -> {});
        assertTrue(owner.submit(() -> fail("write"), ui::add));
        assertTrue(ui.isEmpty()); main.run(); assertTrue(ui.get(0) instanceof RejectedExecutionException);
    }

    @Test public void mainRejectionNeverInvokesWorkerUiAndReleasesOwner() {
        Queue worker = new Queue(); List<Exception> errors = new ArrayList<>();
        ProxyPanelMutation owner = new ProxyPanelMutation(worker, r -> { throw new RejectedExecutionException("main"); },
                () -> true, errors::add);
        owner.submit(() -> {}, e -> fail("worker UI")); worker.run();
        assertEquals(1, errors.size());
        assertFalse(owner.submit(() -> fail("closed"), e -> {}));
    }
}
