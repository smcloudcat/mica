package com.mica.browser.ui.sheets;

import android.app.DownloadManager;
import android.content.Intent;
import android.database.MatrixCursor;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.os.Handler;
import android.os.Looper;
import android.os.Build;
import android.os.StrictMode;
import android.os.strictmode.Violation;
import android.os.strictmode.DiskReadViolation;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import android.test.InstrumentationTestCase;

import com.mica.browser.app.AppExecutors;
import com.mica.browser.app.LifecycleTestActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Backdrop;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.Executor;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Independent instrumentation host with fake source/cursor only. Never opens MainActivity or DM. */
@SuppressWarnings("deprecation")
public final class DownloadListDeviceTest extends InstrumentationTestCase {
    private static final class Queue implements Executor {
        final ArrayDeque<Runnable> jobs = new ArrayDeque<>();
        @Override public void execute(Runnable job) { jobs.addLast(job); }
        void run() { jobs.removeFirst().run(); }
    }

    private LifecycleTestActivity activity;
    private LifecycleTestActivity.Factory ownedFactory;
    private final List<Sheet> sheets = new ArrayList<>();

    private void launchViewHost() {
        getInstrumentation().runOnMainSync(() -> {
            assertNull("active browser backdrop source", Backdrop.source());
            assertNull("active sheet backdrop source", Backdrop.sheetSourceView());
            assertNull("existing browser screenshot", Backdrop.bitmap());
            assertNull("existing sheet screenshot", Backdrop.sheetBitmap());
        });
        assertNull("another test owns the lifecycle host", LifecycleTestActivity.factory);
        ownedFactory = () -> new LifecycleTestActivity.Owner() {
            @Override public void onCreate(LifecycleTestActivity host) {
                host.setContentView(new FrameLayout(host));
            }
            @Override public void onResume() { }
            @Override public void onDestroy() { }
            @Override public void onPickerRequest(int requestCode) {
                fail("download binding must not launch an external Activity");
            }
        };
        LifecycleTestActivity.factory = ownedFactory;
        Intent intent = new Intent(getInstrumentation().getTargetContext(), LifecycleTestActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        activity = (LifecycleTestActivity) getInstrumentation().startActivitySync(intent);
        getInstrumentation().waitForIdleSync();
    }

    @Override protected void tearDown() throws Exception {
        try {
            if (activity != null) {
                getInstrumentation().runOnMainSync(() -> {
                    for (Sheet sheet : sheets) {
                        sheet.dismiss();
                        ViewGroup parent = (ViewGroup) sheet.overlayView().getParent();
                        if (parent != null) parent.removeView(sheet.overlayView());
                    }
                    activity.finish();
                });
                getInstrumentation().waitForIdleSync();
            }
        } finally {
            if (ownedFactory != null && LifecycleTestActivity.factory == ownedFactory) {
                LifecycleTestActivity.factory = null;
            }
            super.tearDown();
        }
    }

    private Sheet show(Queue worker, Queue main,
            ListQueryOwner.Source<List<DownloadListSource.Item>> source, int[] opens) {
        AtomicReference<Sheet> result = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> {
            Theme theme = Theme.light();
            Sheet sheet = ListSheet.showDownloads(activity, theme,
                    new Sheet(activity, theme).blurBehind(false), worker, main, source,
                    () -> opens[0]++);
            sheets.add(sheet);
            assertTrue(sheet.isShown());
            assertTrue(sheet.overlayView().isAttachedToWindow());
            assertEquals(1, sheet.body().getChildCount());
            assertText(sheet.body(), I18n.s(R.string.list_downloads_loading));
            assertEquals(0, opens[0]);
            result.set(sheet);
        });
        return result.get();
    }

    private static void assertText(View view, String expected) {
        assertTrue("missing text: " + expected, containsText(view, expected));
    }

    private static boolean containsText(View view, String expected) {
        if (view instanceof TextView && expected.contentEquals(((TextView) view).getText())) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (containsText(group.getChildAt(i), expected)) return true;
            }
        }
        return false;
    }

    private List<DownloadListSource.Item> fakeItems() {
        assertNotSame("fake source must run off main", Looper.getMainLooper(), Looper.myLooper());
        return Collections.singletonList(new DownloadListSource.Item("fake-download", 512, 1024,
                DownloadManager.STATUS_RUNNING));
    }

    public void testProductionViewsLoadingSuccessAndExplicitClickOnly() {
        launchViewHost();
        Queue worker = new Queue();
        Queue main = new Queue();
        int[] opens = {0};
        Sheet sheet = show(worker, main, ignored -> fakeItems(), opens);
        worker.run();
        assertEquals(1, main.jobs.size());
        getInstrumentation().runOnMainSync(() -> {
            assertEquals(0, opens[0]);
            main.run();
            assertFalse(containsText(sheet.body(), I18n.s(R.string.list_downloads_loading)));
            assertText(sheet.body(), "fake-download");
            assertText(sheet.body(), "50% · 1.0KB");
            assertEquals(0, opens[0]);
            ViewGroup card = (ViewGroup) sheet.body().getChildAt(0);
            assertEquals(2, card.getChildCount()); // actual row plus divider
            View row = card.getChildAt(0);
            assertTrue(row.performClick());
            assertEquals(1, opens[0]);
            sheet.dismiss();
            row.performClick();
            assertEquals("stale row must not open downloads", 1, opens[0]);
        });
    }

    public void testProductionViewsEmptyAndErrorAreDistinctAndNeverOpen() {
        launchViewHost();
        for (boolean failQuery : new boolean[]{false, true}) {
            Queue worker = new Queue();
            Queue main = new Queue();
            int[] opens = {0};
            Sheet sheet = show(worker, main, ignored -> {
                assertNotSame(Looper.getMainLooper(), Looper.myLooper());
                if (failQuery) throw new IllegalStateException("fake download failure");
                return Collections.emptyList();
            }, opens);
            worker.run();
            getInstrumentation().runOnMainSync(() -> {
                main.run();
                assertText(sheet.body(), I18n.s(failQuery ? R.string.list_downloads_load_failed
                        : R.string.list_empty_downloads));
                assertFalse(containsText(sheet.body(), I18n.s(failQuery ? R.string.list_empty_downloads
                        : R.string.list_downloads_load_failed)));
                assertFalse(containsText(sheet.body(), I18n.s(R.string.list_downloads_loading)));
                assertEquals(0, opens[0]);
                sheet.dismiss();
            });
        }
    }

    public void testDismissAndDetachDropLateSuccessAndErrorBeforeRendering() {
        launchViewHost();
        for (boolean detach : new boolean[]{false, true}) {
            for (boolean failQuery : new boolean[]{false, true}) {
                Queue worker = new Queue();
                Queue main = new Queue();
                int[] opens = {0};
                Sheet sheet = show(worker, main, ignored -> {
                    if (failQuery) throw new IllegalStateException("fake late failure");
                    return fakeItems();
                }, opens);
                // Hold the completed worker result before main-thread delivery.
                worker.run();
                assertEquals(1, main.jobs.size());
                getInstrumentation().runOnMainSync(() -> {
                    View loading = sheet.body().getChildAt(0);
                    if (detach) {
                        ((ViewGroup) sheet.overlayView().getParent()).removeView(sheet.overlayView());
                        assertFalse(sheet.overlayView().isAttachedToWindow());
                    } else {
                        sheet.dismiss();
                        assertFalse(sheet.isShown());
                    }
                    main.run();
                    assertEquals(1, sheet.body().getChildCount());
                    assertSame("late result replaced the loading View", loading,
                            sheet.body().getChildAt(0));
                    assertText(sheet.body(), I18n.s(R.string.list_downloads_loading));
                    assertEquals(0, opens[0]);
                });
            }
        }
    }
    /**
     * API 28+ narrow UI-thread I/O sentinel, not a MainActivity cold-start claim.
     * Host/Application startup, Theme/I18n/framework first-use and fake snapshot creation are
     * prewarmed outside the guard. PixelCopy is disabled only on the isolated Sheet; binding,
     * show(), loading and the later actual success/empty/error rendering remain production code.
     * The guard spans separate main messages through rendering and idle; a listener-executor
     * barrier drains asynchronous reports before asserting. A separate UUID-file read window
     * proves DiskReadViolation delivery, never touching downloads, preferences or the database.
     */
    public void testPrewarmedProductionBindingAndLaterRenderHaveNoUiThreadIo() throws Exception {
        if (Build.VERSION.SDK_INT < 28) return;
        launchViewHost();
        // Prewarm every measured rendering branch without reading browser state.
        for (int mode = 0; mode < 3; mode++) renderProbe(mode);
        getInstrumentation().waitForIdleSync();

        File positive = new File(activity.getCacheDir(), "download-strict-" + UUID.randomUUID());
        try {
            try (FileOutputStream output = new FileOutputStream(positive)) { output.write(42); }
            List<Violation> control = collectUiViolations(() ->
                    getInstrumentation().runOnMainSync(() -> {
                        try (FileInputStream input = new FileInputStream(positive)) {
                            assertEquals(42, input.read());
                        } catch (java.io.IOException error) { throw new AssertionError(error); }
                    }));
            boolean sawRead = false;
            for (Violation violation : control) if (violation instanceof DiskReadViolation) sawRead = true;
            assertTrue("StrictMode positive control did not report UI disk read", sawRead);
        } finally {
            assertTrue("cannot delete owned positive-control file", !positive.exists() || positive.delete());
        }
        List<Violation> measured = collectUiViolations(() -> {
            for (int mode = 0; mode < 3; mode++) renderProbe(mode);
        });
        assertTrue("prewarmed binding/render UI I/O: " + measured, measured.isEmpty());
    }

    private void renderProbe(int mode) {
        Queue worker = new Queue();
        Queue main = new Queue();
        int[] opens = {0};
        Sheet sheet = show(worker, main, ignored -> {
            assertNotSame(Looper.getMainLooper(), Looper.myLooper());
            if (mode == 2) throw new IllegalStateException("fake strict probe failure");
            return mode == 1 ? Collections.emptyList() : fakeItems();
        }, opens);
        worker.run();
        getInstrumentation().runOnMainSync(() -> {
            main.run();
            assertText(sheet.body(), mode == 0 ? "fake-download" : I18n.s(mode == 1
                    ? R.string.list_empty_downloads : R.string.list_downloads_load_failed));
            assertEquals(0, opens[0]);
        });
        getInstrumentation().waitForIdleSync();
        getInstrumentation().runOnMainSync(() -> {
            sheet.dismiss();
            ViewGroup parent = (ViewGroup) sheet.overlayView().getParent();
            if (parent != null) parent.removeView(sheet.overlayView());
        });
    }

    private List<Violation> collectUiViolations(Runnable operation) throws Exception {
        List<Violation> violations = Collections.synchronizedList(new ArrayList<>());
        ExecutorService listener = Executors.newSingleThreadExecutor();
        AtomicReference<StrictMode.ThreadPolicy> previous = new AtomicReference<>();
        try {
            getInstrumentation().runOnMainSync(() -> {
                previous.set(StrictMode.getThreadPolicy());
                // Never inherit a caller's penaltyDeath or otherwise change their policy.
                StrictMode.setThreadPolicy(new StrictMode.ThreadPolicy.Builder()
                        .detectDiskReads().detectDiskWrites().detectNetwork()
                        .penaltyListener(listener, violations::add).build());
            });
            operation.run();
            getInstrumentation().waitForIdleSync();
        } finally {
            // Keep the policy installed through actual rendering, not merely worker submission.
            getInstrumentation().waitForIdleSync();
            getInstrumentation().runOnMainSync(() -> {
                if (previous.get() != null) StrictMode.setThreadPolicy(previous.get());
            });
            getInstrumentation().waitForIdleSync();
            try {
                listener.submit(() -> { }).get(5, TimeUnit.SECONDS);
            } finally {
                listener.shutdown();
            }
        }
        return new ArrayList<>(violations);
    }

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
