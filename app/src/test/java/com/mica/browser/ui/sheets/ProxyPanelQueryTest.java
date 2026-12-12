package com.mica.browser.ui.sheets;

import org.junit.Test;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import static org.junit.Assert.*;

public final class ProxyPanelQueryTest {
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        public void execute(Runnable job) { jobs.add(job); }
        void run() { jobs.remove().run(); }
    }
    private static final class Fixture {
        final Queue worker = new Queue(), main = new Queue();
        final List<String> events = new ArrayList<>();
        boolean visible = true;
        final ProxyPanelQuery<String> owner = new ProxyPanelQuery<>(worker, main,
                () -> visible, events::add, error -> events.add("error:" + error.getMessage()));
    }

    @Test public void readsAndRendersUseSeparateExecutors() {
        Fixture f = new Fixture();
        int[] reads = {0};
        f.owner.load(() -> { reads[0]++; return "snapshot"; });
        assertEquals(0, reads[0]);
        f.worker.run();
        assertEquals(1, reads[0]);
        assertTrue(f.events.isEmpty());
        f.main.run();
        assertEquals("snapshot", f.events.get(0));
    }

    @Test public void dismissDuringReadDiscardsAlreadyQueuedResult() {
        Fixture f = new Fixture();
        f.owner.load(() -> "stale"); f.worker.run();
        f.owner.close(); f.main.run();
        assertTrue(f.events.isEmpty());
        f.owner.load(() -> "resurrected");
        assertTrue(f.worker.jobs.isEmpty());
    }

    @Test public void destroyedOrDetachedOwnerDiscardsResult() {
        Fixture f = new Fixture();
        f.owner.load(() -> "stale"); f.worker.run();
        f.visible = false; f.main.run();
        f.visible = true; f.owner.load(() -> "resurrected");
        assertTrue(f.events.isEmpty());
        assertTrue(f.worker.jobs.isEmpty());
    }

    @Test public void newRequestInvalidatesPreviousResult() {
        Fixture f = new Fixture();
        f.owner.load(() -> "old"); f.worker.run();
        f.owner.load(() -> "new"); f.worker.run();
        f.main.run(); assertTrue(f.events.isEmpty());
        f.main.run(); assertEquals("new", f.events.get(0));
    }

    @Test public void checkedReadFailureIsNotAnEmptySuccess() {
        Fixture f = new Fixture();
        f.owner.load(() -> { throw new IOException("broken JSON"); });
        f.worker.run(); assertTrue(f.events.isEmpty());
        f.main.run(); assertEquals("error:broken JSON", f.events.get(0));
    }

    @Test public void workerRejectionIsDeliveredAndMainRejectionNeverCallsUi() {
        Queue main = new Queue();
        List<String> events = new ArrayList<>();
        Executor rejected = r -> { throw new RejectedExecutionException("full"); };
        ProxyPanelQuery<String> owner = new ProxyPanelQuery<>(rejected, main,
                () -> true, events::add, e -> events.add("failed"));
        owner.load(() -> "unused"); assertTrue(events.isEmpty());
        main.run(); assertEquals("failed", events.get(0));
        events.clear();
        Queue worker = new Queue();
        owner = new ProxyPanelQuery<>(worker, rejected, () -> true,
                events::add, e -> events.add("wrong-thread"));
        owner.load(() -> "value"); worker.run(); assertTrue(events.isEmpty());
        owner.load(() -> "after-close"); assertTrue(worker.jobs.isEmpty());
    }
}
