package com.mica.browser.browser;

import org.junit.Test;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Queue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public class TabSessionRestoreTest {
    private static final class Tasks implements Executor {
        final Queue<Runnable> tasks = new ArrayDeque<>();
        @Override public void execute(Runnable task) { tasks.add(task); }
        void drain() { while (!tasks.isEmpty()) tasks.remove().run(); }
    }
    private static TabSnapshot snapshot(String url) {
        return TabSnapshot.capture(Collections.singletonList(
                new TabSnapshot.Entry(url, url, false, false)), 0);
    }

    @Test public void readIsDeferredAndApplyWaitsForUiExecutor() {
        Tasks worker = new Tasks(), ui = new Tasks();
        boolean[] read = {false};
        AtomicReference<TabSnapshot> applied = new AtomicReference<>();
        TabSessionRestore.start(worker, ui, () -> { read[0] = true; return snapshot("db"); },
                () -> null, () -> true, (value, error) -> { assertNull(error); applied.set(value); });
        assertFalse(read[0]);
        worker.drain();
        assertTrue(read[0]);
        assertNull(applied.get());
        ui.drain();
        assertEquals("db", applied.get().rows.get(0).url);
    }

    @Test public void failedPendingBeforeWorkerReadsCommittedDatabaseInsteadOfFrozenValue() {
        Tasks worker = new Tasks(), ui = new Tasks();
        AtomicReference<TabSnapshot> pending = new AtomicReference<>(snapshot("failed"));
        AtomicReference<TabSnapshot> applied = new AtomicReference<>();
        TabSnapshot committed = snapshot("committed");
        TabSessionRestore.start(worker, ui, () -> committed,
                pending::get, () -> true, (value, error) -> applied.set(value));
        pending.set(null); // failed writer cleared optimistic state before read task
        worker.drain(); ui.drain();
        assertSame(committed, applied.get());
    }

    @Test public void pendingFailureBetweenWorkerAndUiFallsBackToCommittedRead() {
        Tasks worker = new Tasks(), ui = new Tasks();
        AtomicReference<TabSnapshot> pending = new AtomicReference<>(snapshot("optimistic-failure"));
        TabSnapshot committed = snapshot("committed");
        AtomicReference<TabSnapshot> applied = new AtomicReference<>();
        TabSessionRestore.start(worker, ui, () -> committed,
                pending::get, () -> true, (value, error) -> applied.set(value));
        worker.drain();
        pending.set(null);
        ui.drain();
        assertSame(committed, applied.get());
    }

    @Test public void latestPendingAtDeliveryWinsOverDbAndReadFailure() {
        Tasks worker = new Tasks(), ui = new Tasks();
        AtomicReference<TabSnapshot> pending = new AtomicReference<>();
        AtomicReference<TabSnapshot> applied = new AtomicReference<>();
        TabSessionRestore.start(worker, ui, () -> { throw new Exception("SQLite failed"); },
                pending::get, () -> true, (value, error) -> { assertNull(error); applied.set(value); });
        worker.drain();
        TabSnapshot latest = snapshot("newer");
        pending.set(latest);
        ui.drain();
        assertSame(latest, applied.get());
    }

    @Test public void userMutationOrDestroyCancelsAlreadyPostedDelivery() {
        Tasks worker = new Tasks(), ui = new Tasks();
        TabSessionRestore.Request request = TabSessionRestore.start(worker, ui, () -> snapshot("old"),
                () -> null, () -> true, (value, error) -> fail("cancelled restore overwrote user state"));
        worker.drain();
        request.cancel();
        ui.drain();
    }

    @Test public void supersededOwnerCannotReadOrApply() {
        Tasks worker = new Tasks(), ui = new Tasks();
        boolean[] owner = {true};
        TabSessionRestore.start(worker, ui, () -> snapshot("old"), () -> null, () -> owner[0],
                (value, error) -> fail("old Activity received a result"));
        worker.drain(); owner[0] = false; ui.drain();
        TabSessionRestore.start(worker, ui, () -> { fail("stale owner read DB"); return null; },
                () -> null, () -> false, (value, error) -> fail("stale owner callback"));
        worker.drain(); ui.drain();
    }

    @Test public void cancellationBeforeWorkerAvoidsStorageAndCallback() {
        Tasks worker = new Tasks(), ui = new Tasks();
        TabSessionRestore.Request request = TabSessionRestore.start(worker, ui,
                () -> { fail("cancelled request opened storage"); return null; },
                () -> null, () -> true, (value, error) -> fail("cancelled callback"));
        request.cancel();
        worker.drain(); ui.drain();
        assertTrue(ui.tasks.isEmpty());
    }

    @Test public void rejectedUiDropsCallbackCapture() throws Exception {
        Tasks worker = new Tasks();
        TabSessionRestore.Request request = TabSessionRestore.start(worker,
                task -> { throw new java.util.concurrent.RejectedExecutionException("UI stopped"); },
                () -> snapshot("db"), () -> null, () -> true,
                (value, error) -> fail("rejected UI delivered"));
        worker.drain();
        java.lang.reflect.Field callback = request.getClass().getDeclaredField("callback");
        callback.setAccessible(true);
        assertNull(callback.get(request));
    }

    @Test public void deliveryAfterNewerSaveUsesSuccessButNotFailedOptimisticSnapshot() {
        for (boolean failSave : new boolean[]{false, true}) {
            Tasks worker = new Tasks(), ui = new Tasks();
            TabSnapshotQueue queue = new TabSnapshotQueue(worker, value -> {
                if (failSave) throw new Exception("injected write failure");
            }, error -> assertTrue(failSave));
            long owner = queue.newOwner();
            long observed = queue.generation();
            TabSnapshot old = snapshot("committed-old");
            AtomicReference<TabSnapshot> applied = new AtomicReference<>();
            TabSessionRestore.start(worker, ui, () -> old,
                    () -> queue.submittedAfter(observed), () -> true, (value, error) -> applied.set(value));
            worker.drain();
            TabSnapshot newer = snapshot("new-save");
            queue.save(owner, newer);
            worker.drain();
            ui.drain();
            assertSame(failSave ? old : newer, applied.get());
        }
    }

    @Test public void failureAndRejectedWorkerAreDeliveredOnUiOnly() {
        Tasks worker = new Tasks(), ui = new Tasks();
        AtomicReference<Exception> failure = new AtomicReference<>();
        TabSessionRestore.start(worker, ui, () -> { throw new Exception("read"); },
                () -> null, () -> true, (value, error) -> { assertNull(value); failure.set(error); });
        worker.drain(); assertNull(failure.get()); ui.drain();
        assertEquals("read", failure.get().getMessage());
        failure.set(null);
        TabSessionRestore.start(task -> { throw new java.util.concurrent.RejectedExecutionException("closed"); },
                ui, () -> snapshot("unused"), () -> null, () -> true,
                (value, error) -> failure.set(error));
        assertNull(failure.get()); ui.drain();
        assertTrue(failure.get() instanceof java.util.concurrent.RejectedExecutionException);
    }
}
