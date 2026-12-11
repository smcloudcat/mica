package com.mica.browser.ui.sheets;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import static org.junit.Assert.*;

/** Fake data/executors only; no Android Activity or user database. */
public final class SettingsHistoryOwnerTest {
    private static final class Queue implements Executor {
        final List<Runnable> jobs = new ArrayList<>();
        public void execute(Runnable job) { jobs.add(job); }
        void run() { jobs.remove(0).run(); }
    }
    private static final class Fixture {
        final Queue worker = new Queue(), main = new Queue();
        final List<String> events = new ArrayList<>();
        boolean visible = true, failClear;
        int count = 7, clears;
        final SettingsHistoryOwner owner = new SettingsHistoryOwner(worker, main,
                new SettingsHistoryOwner.Source() {
                    public int count() { return count; }
                    public void clear() {
                        clears++;
                        if (failClear) throw new IllegalStateException("SQL failure");
                        count = 0;
                    }
                }, () -> visible, (value, cleared) -> events.add(value + ":" + cleared),
                error -> events.add("error"), error -> events.add("dispatch-error"));
    }
    @Test public void initialCountIsDeferredAndClearInvalidatesOldCount() {
        Fixture f = new Fixture();
        f.owner.refresh();
        assertTrue(f.events.isEmpty());
        f.worker.run();
        f.owner.clear();
        assertEquals(0, f.clears);
        f.worker.run();
        f.main.run(); // obsolete initial count
        assertTrue(f.events.isEmpty());
        f.main.run();
        assertEquals("0:true", f.events.get(0));
    }
    @Test public void dismissedPanelCannotResurrectOrAcceptConfirmation() {
        Fixture f = new Fixture();
        f.owner.refresh(); f.worker.run();
        f.visible = false;
        f.main.run(); f.owner.clear();
        assertTrue(f.events.isEmpty()); assertEquals(0, f.clears);
        assertTrue(f.worker.jobs.isEmpty());
    }
    @Test public void acceptedClearFinishesAfterCloseWithoutUi() {
        Fixture f = new Fixture();
        f.owner.clear(); f.owner.close(); f.worker.run(); f.main.run();
        assertEquals(1, f.clears); assertTrue(f.events.isEmpty());
    }
    @Test public void clearFailureIsNotSuccessAndCanRetry() {
        Fixture f = new Fixture(); f.failClear = true;
        f.owner.clear(); f.worker.run(); f.main.run();
        assertEquals("error", f.events.get(0));
        f.failClear = false;
        f.owner.clear(); f.worker.run(); f.main.run();
        assertEquals("0:true", f.events.get(1));
    }
    @Test public void repeatedConfirmationDoesNotQueueRepeatedDeletes() {
        Fixture f = new Fixture();
        f.owner.clear(); f.owner.clear();
        assertEquals(1, f.worker.jobs.size());
        f.worker.run(); f.main.run(); assertEquals(1, f.clears);
    }
    @Test public void replacementPanelNeverReceivesOldOwnersResult() {
        Fixture old = new Fixture(), replacement = new Fixture();
        old.owner.refresh(); old.worker.run(); old.owner.close();
        replacement.owner.refresh(); replacement.worker.run(); replacement.main.run();
        old.main.run();
        assertTrue(old.events.isEmpty());
        assertEquals("7:false", replacement.events.get(0));
    }
    @Test public void rejectedWorkerReportsErrorWithoutCallerRuns() {
        Fixture f = new Fixture();
        SettingsHistoryOwner owner = new SettingsHistoryOwner(job -> {
            throw new RejectedExecutionException("worker");
        }, f.main, new SettingsHistoryOwner.Source() {
            public int count() { throw new AssertionError("caller runs"); }
            public void clear() { throw new AssertionError("caller runs"); }
        }, () -> true, (value, cleared) -> fail(), error -> f.events.add("error"),
                error -> fail());
        owner.clear(); owner.clear();
        assertEquals(2, f.events.size()); assertTrue(f.main.jobs.isEmpty());
    }
    @Test public void rejectedDeliveryClosesWithoutWorkerUiOrRetry() {
        Fixture f = new Fixture();
        SettingsHistoryOwner owner = new SettingsHistoryOwner(f.worker, job -> {
            throw new RejectedExecutionException("main");
        }, new SettingsHistoryOwner.Source() {
            public int count() { return 3; }
            public void clear() {}
        }, () -> true, (value, cleared) -> fail(), error -> fail(),
                error -> f.events.add("dispatch-error"));
        owner.refresh(); f.worker.run(); owner.clear();
        assertEquals("dispatch-error", f.events.get(0));
        assertTrue(f.worker.jobs.isEmpty());
    }
}
