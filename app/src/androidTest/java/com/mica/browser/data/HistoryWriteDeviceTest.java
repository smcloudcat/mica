package com.mica.browser.data;

import android.content.Context;
import android.os.Looper;
import android.test.InstrumentationTestCase;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Uses only a uniquely named database, never Db.get() or production history. */
@SuppressWarnings("deprecation")
public final class HistoryWriteDeviceTest extends InstrumentationTestCase {
    private Context context;
    private String name;
    private Db db;

    @Override protected void setUp() throws Exception {
        super.setUp();
        context = getInstrumentation().getTargetContext();
        name = "history-device-" + UUID.randomUUID() + ".db";
        assertFalse("mica.db".equals(name));
        assertFalse(context.getDatabasePath(name).exists());
        db = new Db(context, name);
    }

    @Override protected void tearDown() throws Exception {
        try {
            if (db != null) db.close();
            context.deleteDatabase(name);
        } finally {
            super.tearDown();
        }
    }

    public void testExistingHistorySemantics() {
        db.addHistory(null, "ignored");
        db.addHistory("", "ignored");
        db.addHistory("mica://home", "ignored");
        assertEquals(0, db.historyCount());
        db.addHistory("https://example.test/", "first");
        db.addHistory("https://example.test/", null);
        db.addHistory("https://example.test/", "");
        List<Db.Item> rows = db.history(20, null);
        assertEquals(1, rows.size());
        assertEquals("first", rows.get(0).title);
        assertEquals(3, rows.get(0).visits);
        db.addHistory("https://example.test/", "new");
        assertEquals("new", db.history(20, null).get(0).title);
    }

    public void testQueuedWritesPreserveVisitsTitlesAndSnapshotTime() throws Exception {
        assertFalse(db.enqueueHistory("mica://home", "ignored"));
        assertTrue(db.enqueueHistory("https://example.test/", "first"));
        assertTrue(db.enqueueHistory("https://example.test/", ""));
        assertTrue(db.enqueueHistory("https://example.test/", "last"));
        assertTrue(db.awaitHistoryIdleForTest(5000));
        Db.Item row = db.history(20, null).get(0);
        assertEquals(3, row.visits);
        assertEquals("last", row.title);
        assertTrue(row.ts > 0);
    }

    public void testClearAndDeleteCannotResurrectOldQueuedVisits() throws Exception {
        // Holding the mutation gate keeps the real worker out without sleeps/timing races.
        synchronized (db.historyMutationLockForTest()) {
            assertTrue(db.enqueueHistory("https://old.test/", "old"));
            db.clearHistory();
            assertEquals(0, db.historyCount());
            assertTrue(db.enqueueHistory("https://deleted.test/", "old"));
            assertTrue(db.enqueueHistory("https://kept.test/", "keep"));
            db.deleteHistory("https://deleted.test/");
            assertTrue(db.enqueueHistory("https://new.test/", "after clear"));
        }
        assertTrue(db.awaitHistoryIdleForTest(5000));
        assertEquals(2, db.historyCount());
        assertTrue(db.history(20, "old.test").isEmpty());
        assertTrue(db.history(20, "deleted.test").isEmpty());
        assertEquals(1, db.history(20, "kept.test").size());
    }

    public void testBoundedQueueRejectsWithoutCallerThreadWrite() throws Exception {
        synchronized (db.historyMutationLockForTest()) {
            for (int i = 0; i < HistoryWriteQueue.CAPACITY; i++) {
                assertTrue(db.enqueueHistory("https://queued.test/" + i, "queued"));
            }
            assertFalse(db.enqueueHistory("https://rejected.test/", "rejected"));
            assertEquals("No caller-runs fallback", 0, db.historyCount());
            db.clearHistory();
        }
        assertTrue(db.awaitHistoryIdleForTest(5000));
        assertEquals(0, db.historyCount());
    }

    public void testQueueExecutesOffSubmittingAndMainThreadWithCapturedValues() throws Exception {
        Thread submittingThread = Thread.currentThread();
        Thread[] writingThread = new Thread[1];
        String[] captured = new String[2];
        long[] timestamp = new long[1];
        CountDownLatch written = new CountDownLatch(1);
        HistoryWriteQueue queue = new HistoryWriteQueue(new Object(), (url, title, ts) -> {
            writingThread[0] = Thread.currentThread();
            captured[0] = url;
            captured[1] = title;
            timestamp[0] = ts;
            written.countDown();
        });
        try {
            assertTrue(queue.offer("https://snapshot.test/", "snapshot title", 123L));
            assertTrue(written.await(5, TimeUnit.SECONDS));
            assertNotSame(submittingThread, writingThread[0]);
            assertNotSame(Looper.getMainLooper().getThread(), writingThread[0]);
            assertEquals("https://snapshot.test/", captured[0]);
            assertEquals("snapshot title", captured[1]);
            assertEquals(123L, timestamp[0]);
            assertTrue(queue.awaitIdle(5000));
        } finally {
            queue.close();
        }
        assertFalse(queue.offer("https://closed.test/", "ignored", 124L));
    }

    public void testQueueContinuesAfterSinkRuntimeFailure() throws Exception {
        CountDownLatch success = new CountDownLatch(1);
        HistoryWriteQueue queue = new HistoryWriteQueue(new Object(), (url, title, ts) -> {
            if (url.equals("https://reject.test/")) throw new IllegalStateException("injected");
            success.countDown();
        });
        try {
            assertTrue(queue.offer("https://reject.test/", "failure", 1L));
            assertTrue(queue.offer("https://success.test/", "success", 2L));
            assertTrue(success.await(5, TimeUnit.SECONDS));
            assertTrue(queue.awaitIdle(5000));
        } finally {
            queue.close();
        }
    }

    public void testWorkerSurvivesFailedWrite() throws Exception {
        db.getWritableDatabase().execSQL("CREATE TRIGGER reject_history BEFORE INSERT ON history "
                + "WHEN NEW.url='https://reject.test/' BEGIN SELECT RAISE(ABORT, 'test failure'); END");
        assertTrue(db.enqueueHistory("https://reject.test/", "failure"));
        assertTrue(db.enqueueHistory("https://ok.test/", "success"));
        assertTrue(db.awaitHistoryIdleForTest(5000));
        assertEquals(1, db.historyCount());
        assertEquals("https://ok.test/", db.history(20, null).get(0).url);
    }
}
