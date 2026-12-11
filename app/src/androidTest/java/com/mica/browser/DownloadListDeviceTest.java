package com.mica.browser.ui.sheets;

import android.app.DownloadManager;
import android.database.MatrixCursor;
import android.os.Handler;
import android.os.Looper;
import android.test.InstrumentationTestCase;

import com.mica.browser.app.AppExecutors;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Independent instrumentation host with fake source/cursor only. Never opens MainActivity or DM. */
@SuppressWarnings("deprecation")
public final class DownloadListDeviceTest extends InstrumentationTestCase {
    private static class FakeCursor extends MatrixCursor {
        boolean closed;
        FakeCursor() {
            super(new String[]{DownloadManager.COLUMN_TITLE,
                    DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
                    DownloadManager.COLUMN_TOTAL_SIZE_BYTES, DownloadManager.COLUMN_STATUS});
        }
        @Override public void close() { closed = true; super.close(); }
    }

    public void testFakeSourceReadsOffMainAndRendersImmutableSnapshotOnMain() throws Exception {
        CountDownLatch delivered = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<ListQueryOwner<List<DownloadListSource.Item>>> active = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> {
            Handler main = new Handler(Looper.getMainLooper());
            ListQueryOwner<List<DownloadListSource.Item>> owner = new ListQueryOwner<>(
                    AppExecutors.io(), DownloadListSource.checkedMain(main::post), ignored -> {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    throw new IllegalStateException("source on main");
                }
                FakeCursor cursor = new FakeCursor();
                for (int i = 0; i < 40; i++) {
                    cursor.addRow(new Object[]{"fake-" + i, 5L, 10L, DownloadManager.STATUS_RUNNING});
                }
                List<DownloadListSource.Item> result = DownloadListSource.read(cursor);
                if (!cursor.closed) throw new IllegalStateException("cursor leaked");
                return result;
            }, () -> true, items -> {
                try {
                    assertSame(Looper.getMainLooper(), Looper.myLooper());
                    assertEquals(30, items.size());
                    assertEquals("fake-0", items.get(0).title);
                    assertEquals(5L, items.get(0).done);
                    assertEquals(10L, items.get(0).total);
                    try {
                        items.clear();
                        fail("snapshot was mutable");
                    } catch (UnsupportedOperationException expected) { }
                } catch (Throwable error) { failure.set(error); }
                delivered.countDown();
            }, error -> { failure.set(error); delivered.countDown(); });
            active.set(owner);
            owner.query(null);
        });
        try {
            assertTrue("delivery timeout", delivered.await(5, TimeUnit.SECONDS));
            if (failure.get() != null) throw new AssertionError(failure.get());
        } finally {
            getInstrumentation().runOnMainSync(() -> active.get().close());
        }
    }

    public void testCursorClosedOnParseFailureAndNullIsFailureNotEmpty() {
        FakeCursor broken = new FakeCursor() {
            @Override public String getString(int column) {
                throw new IllegalStateException("fake parse failure");
            }
        };
        broken.addRow(new Object[]{"fake", 0L, 1L, DownloadManager.STATUS_PENDING});
        try {
            DownloadListSource.read(broken);
            fail("parse failure converted to empty list");
        } catch (IllegalStateException expected) {
            assertTrue(broken.closed);
        }
        try {
            DownloadListSource.read(null);
            fail("null cursor converted to empty list");
        } catch (IllegalStateException expected) { }
    }

    public void testEmptyCursorIsSuccessfulEmptySnapshotAndCloses() {
        FakeCursor cursor = new FakeCursor();
        assertTrue(DownloadListSource.read(cursor).isEmpty());
        assertTrue(cursor.closed);
    }
}
