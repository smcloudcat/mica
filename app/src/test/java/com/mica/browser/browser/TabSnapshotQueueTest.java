package com.mica.browser.browser;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class TabSnapshotQueueTest {
    private static final class ManualExecutor implements Executor {
        final Queue<Runnable> tasks = new ArrayDeque<>();
        @Override public void execute(Runnable task) { tasks.add(task); }
        void drain() { while (!tasks.isEmpty()) tasks.remove().run(); }
    }

    private static TabSnapshot snapshot(String url) {
        return TabSnapshot.capture(Collections.singletonList(
                new TabSnapshot.Entry(url, "title:" + url, false, false)), 0);
    }

    @Test public void captureFiltersPrivateTabsAndFreezesValuesAndSelection() {
        List<TabSnapshot.Entry> input = new ArrayList<>(Arrays.asList(
                new TabSnapshot.Entry("private", "secret", false, true),
                new TabSnapshot.Entry("home-url", null, true, false),
                new TabSnapshot.Entry("normal", "normal-title", false, false)));
        TabSnapshot captured = TabSnapshot.capture(input, 2);
        input.clear();
        assertEquals(2, captured.rows.size());
        assertEquals("", captured.rows.get(0).url);
        assertEquals("", captured.rows.get(0).title);
        assertEquals(1, captured.selectedIndex);
        try { captured.rows.clear(); fail("rows must be immutable"); }
        catch (UnsupportedOperationException expected) { /* immutable */ }
    }

    @Test public void privateOrTruncatedSelectionFallsBackToLastNormalTab() {
        List<TabSnapshot.Entry> input = new ArrayList<>();
        for (int i = 0; i < 35; i++) input.add(new TabSnapshot.Entry("url" + i, "", false, false));
        TabSnapshot truncated = TabSnapshot.capture(input, 34);
        assertEquals(30, truncated.rows.size());
        assertEquals(29, truncated.selectedIndex);
        input.add(new TabSnapshot.Entry("secret", "", false, true));
        assertEquals(29, TabSnapshot.capture(input, 35).selectedIndex);
    }

    @Test public void savesAreDeferredAndQueuedOlderGenerationCannotOverwriteNewer() {
        ManualExecutor executor = new ManualExecutor();
        List<TabSnapshot> committed = new ArrayList<>();
        TabSnapshotQueue queue = new TabSnapshotQueue(executor, committed::add, error -> fail());
        long owner = queue.newOwner();
        queue.save(owner, snapshot("old"));
        TabSnapshot latest = snapshot("latest");
        queue.save(owner, latest);
        assertTrue(committed.isEmpty());
        assertSame(latest, queue.pending());
        executor.drain();
        assertEquals(Collections.singletonList(latest), committed);
        assertNull(queue.pending());
    }

    @Test public void rejectedSchedulingResetsMailboxAndLaterSaveCanRecover() throws Exception {
        ManualExecutor accepted = new ManualExecutor();
        List<Exception> failures = new ArrayList<>();
        List<TabSnapshot> committed = new ArrayList<>();
        int[] attempts = {0};
        TabSnapshotQueue queue = new TabSnapshotQueue(task -> {
            if (attempts[0]++ == 0) throw new java.util.concurrent.RejectedExecutionException("injected");
            accepted.execute(task);
        }, committed::add, failures::add);
        long owner = queue.newOwner();
        queue.save(owner, snapshot("rejected"));
        assertEquals(1, failures.size());
        assertNull(queue.pending());
        assertNull(queue.submittedAfter(0));
        assertTrue(queue.awaitIdle(0, TimeUnit.MILLISECONDS));
        queue.save(owner, snapshot("recovered"));
        accepted.drain();
        assertTrue(queue.awaitIdle(0, TimeUnit.MILLISECONDS));
        assertEquals("recovered", committed.get(0).rows.get(0).url);
    }

    @Test public void burstUsesOneDrainTaskAndOnlyRetainsLatestSnapshot() throws Exception {
        ManualExecutor executor = new ManualExecutor();
        List<TabSnapshot> committed = new ArrayList<>();
        TabSnapshotQueue queue = new TabSnapshotQueue(executor, committed::add, error -> fail());
        long owner = queue.newOwner();
        for (int i = 0; i < 10000; i++) queue.save(owner, snapshot("url" + i));
        assertEquals(1, executor.tasks.size());
        assertFalse(queue.awaitIdle(0, TimeUnit.MILLISECONDS));
        executor.drain();
        assertTrue(queue.awaitIdle(0, TimeUnit.MILLISECONDS));
        assertEquals(1, committed.size());
        assertEquals("url9999", committed.get(0).rows.get(0).url);
    }

    @Test public void restoreOverlayTracksNewerSubmissionEvenAfterDrainWithoutHidingPastFailure() {
        ManualExecutor executor = new ManualExecutor();
        TabSnapshotQueue queue = new TabSnapshotQueue(executor, value -> {}, error -> fail());
        long owner = queue.newOwner();
        long before = queue.generation();
        TabSnapshot newer = snapshot("newer-than-read");
        queue.save(owner, newer);
        executor.drain();
        assertNull(queue.pending());
        assertSame(newer, queue.submittedAfter(before));
        assertNull("A newly started restore must read committed SQLite", queue.submittedAfter(queue.generation()));
        assertTrue(queue.isCurrentOwner(owner));
        queue.newOwner();
        assertFalse(queue.isCurrentOwner(owner));
    }

    @Test public void recreatedActivityRejectsLateOldActivitySave() {
        ManualExecutor executor = new ManualExecutor();
        List<TabSnapshot> committed = new ArrayList<>();
        TabSnapshotQueue queue = new TabSnapshotQueue(executor, committed::add, error -> fail());
        long oldActivity = queue.newOwner();
        TabSnapshot oldPending = snapshot("restore-me");
        queue.save(oldActivity, oldPending);
        long newActivity = queue.newOwner();
        assertSame(oldPending, queue.pending()); // restoration before the queued DB write
        TabSnapshot fresh = snapshot("new-activity");
        queue.save(newActivity, fresh);
        queue.save(oldActivity, snapshot("late-old-onPause"));
        executor.drain();
        assertEquals(Collections.singletonList(fresh), committed);
    }

    @Test public void allPrivateAndEmptySnapshotsReplaceOldSessionWithEmptySession() {
        ManualExecutor executor = new ManualExecutor();
        AtomicReference<TabSnapshot> committed = new AtomicReference<>(snapshot("old-session"));
        TabSnapshotQueue queue = new TabSnapshotQueue(executor, committed::set, error -> fail());
        long owner = queue.newOwner();
        queue.save(owner, TabSnapshot.capture(Collections.singletonList(
                new TabSnapshot.Entry("secret", "secret", false, true)), 0));
        executor.drain();
        assertTrue(committed.get().rows.isEmpty());
        assertEquals(-1, committed.get().selectedIndex);
        queue.save(owner, TabSnapshot.capture(Collections.emptyList(), -1));
        executor.drain();
        assertEquals(-1, committed.get().selectedIndex);
    }

    @Test public void failedWriteReportsErrorAndNextSaveStillRuns() {
        ManualExecutor executor = new ManualExecutor();
        AtomicReference<TabSnapshot> committed = new AtomicReference<>(snapshot("old"));
        List<Exception> failures = new ArrayList<>();
        TabSnapshotQueue queue = new TabSnapshotQueue(executor, next -> {
            if (next.rows.get(0).url.equals("fail")) throw new Exception("injected transaction failure");
            committed.set(next);
        }, failures::add);
        long owner = queue.newOwner();
        queue.save(owner, snapshot("fail"));
        executor.drain();
        assertEquals("old", committed.get().rows.get(0).url);
        assertEquals(1, failures.size());
        assertNull(queue.pending());
        queue.save(owner, snapshot("recovered"));
        executor.drain();
        assertEquals("recovered", committed.get().rows.get(0).url);
    }

    @Test public void inFlightWriteDoesNotBlockUiSubmissionAndNewerCommitWins() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch latestCommitted = new CountDownLatch(1);
        AtomicReference<Thread> writer = new AtomicReference<>();
        AtomicReference<TabSnapshot> committed = new AtomicReference<>();
        List<Exception> failures = Collections.synchronizedList(new ArrayList<>());
        TabSnapshotQueue queue = new TabSnapshotQueue(executor, next -> {
            writer.set(Thread.currentThread());
            if (next.rows.get(0).url.equals("old")) {
                writing.countDown();
                if (!release.await(5, TimeUnit.SECONDS)) throw new Exception("worker release timed out");
            }
            committed.set(next);
            if (next.rows.get(0).url.equals("new")) latestCommitted.countDown();
        }, failures::add);
        try {
            long owner = queue.newOwner();
            queue.save(owner, snapshot("old"));
            assertTrue(writing.await(5, TimeUnit.SECONDS));
            // If save holds the I/O lock this deadlocks until the store's timeout and fails below.
            queue.save(owner, snapshot("new"));
            release.countDown();
            assertTrue(latestCommitted.await(5, TimeUnit.SECONDS));
            assertEquals("new", committed.get().rows.get(0).url);
            assertNotSame(Thread.currentThread(), writer.get());
            assertTrue(failures.isEmpty());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }
}
