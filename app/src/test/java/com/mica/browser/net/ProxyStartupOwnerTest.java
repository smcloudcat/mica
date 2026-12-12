package com.mica.browser.net;

import org.junit.Test;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import static org.junit.Assert.*;

public class ProxyStartupOwnerTest {
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        @Override public void execute(Runnable task) { tasks.add(task); }
        void drain() { while (!tasks.isEmpty()) tasks.remove().run(); }
    }

    private static final class Fixture {
        final Queue worker = new Queue();
        final Queue main = new Queue();
        final List<String> effects = new ArrayList<>();
        int loads;
        boolean supported = true;
        final ProxyStartupOwner<String> owner = new ProxyStartupOwner<>(worker, main,
                new ProxyStartupOwner.Delivery<String>() {
                    @Override public void restore(String value) {
                        if (supported && !value.isEmpty()) effects.add("restore:" + value);
                    }
                    @Override public void update(String value) { effects.add("update"); }
                }, failure -> { throw new AssertionError(failure); });
        void request(String selected) { owner.request(() -> { loads++; return selected; }); }
    }

    @Test public void oneBackgroundLoadAndOrderedDelivery() {
        Fixture f = new Fixture();
        f.request("node"); f.request("duplicate");
        assertEquals(0, f.loads);
        f.worker.drain();
        assertEquals(1, f.loads);
        assertTrue(f.effects.isEmpty());
        f.main.drain();
        assertEquals(Arrays.asList("restore:node", "update"), f.effects);
        f.owner.dispose();
    }

    @Test public void emptySelectedStillUpdates() {
        Fixture f = new Fixture(); f.request(""); f.worker.drain(); f.main.drain();
        assertEquals(Arrays.asList("update"), f.effects); f.owner.dispose();
    }

    @Test public void unsupportedRestoreStillUpdates() {
        Fixture f = new Fixture(); f.supported = false;
        f.request("node"); f.worker.drain(); f.main.drain();
        assertEquals(Arrays.asList("update"), f.effects); f.owner.dispose();
    }

    @Test public void disposedBeforeWorkerDoesNotLoad() {
        Fixture f = new Fixture(); f.request("node"); f.owner.dispose();
        f.worker.drain(); f.main.drain();
        assertEquals(0, f.loads); assertTrue(f.effects.isEmpty());
    }

    @Test public void disposedAfterReadRejectsLateDelivery() {
        Fixture f = new Fixture(); f.request("node"); f.worker.drain(); f.owner.dispose();
        f.main.drain(); assertTrue(f.effects.isEmpty());
    }

    @Test public void replacementWinsAndOldDisposeCannotInvalidateIt() {
        Fixture old = new Fixture(); old.request("old"); old.worker.drain();
        Fixture fresh = new Fixture(); fresh.request("new"); old.owner.dispose();
        old.main.drain(); fresh.worker.drain(); fresh.main.drain();
        assertTrue(old.effects.isEmpty());
        assertEquals(Arrays.asList("restore:new", "update"), fresh.effects);
        fresh.owner.dispose();
    }

    @Test public void replacementBeforeReadDoesNotLoadOld() {
        Fixture old = new Fixture(); old.request("old");
        Fixture fresh = new Fixture(); old.worker.drain();
        assertEquals(0, old.loads); old.owner.dispose(); fresh.owner.dispose();
    }

    @Test public void rejectedWorkerFailsClosedWithoutSynchronousFallback() {
        int[] loads = {0};
        Executor rejected = task -> { throw new RejectedExecutionException(); };
        ProxyStartupOwner<String> owner = new ProxyStartupOwner<>(rejected, Runnable::run,
                new ProxyStartupOwner.Delivery<String>() {
                    public void restore(String value) { fail(); }
                    public void update(String value) { fail(); }
                }, failure -> loads[0] -= 10);
        assertFalse(owner.request(() -> { loads[0]++; return "node"; }));
        assertEquals(-10, loads[0]); owner.dispose();
    }

    @Test public void rejectedMainAndLoaderFailureDoNotDeliver() {
        Queue worker = new Queue();
        ProxyStartupOwner.Delivery<String> forbidden = new ProxyStartupOwner.Delivery<String>() {
            public void restore(String value) { fail(); }
            public void update(String value) { fail(); }
        };
        List<RuntimeException> failures = new ArrayList<>();
        ProxyStartupOwner<String> rejected = new ProxyStartupOwner<>(worker,
                task -> { throw new RejectedExecutionException(); }, forbidden, failures::add);
        assertTrue(rejected.request(() -> "node")); worker.drain(); rejected.dispose();
        assertEquals(1, failures.size());
        assertTrue(failures.get(0) instanceof RejectedExecutionException);
        ProxyStartupOwner<String> failed = new ProxyStartupOwner<>(worker, Runnable::run, forbidden, failures::add);
        assertTrue(failed.request(() -> { throw new IllegalStateException("load failed"); }));
        worker.drain(); failed.dispose();
        assertEquals(2, failures.size());
        assertTrue(failures.get(1) instanceof IllegalStateException);
    }
}
