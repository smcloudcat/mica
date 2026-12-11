package com.mica.browser.ui;

import android.content.Intent;
import android.os.StrictMode;
import android.os.strictmode.DiskReadViolation;
import android.os.strictmode.Violation;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.mica.browser.R;
import com.mica.browser.app.LifecycleTestActivity;
import com.mica.browser.browser.BrowserTab;
import com.mica.browser.data.BookmarkOwner;
import com.mica.browser.i18n.I18n;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Production Chrome views/listener with fake storage and controlled scheduling, not MainActivity.
 * No test path opens business Db/Prefs, WebView, URL or proxy services. The normal instrumentation
 * Application startup still runs MicaApp (including preference/service initialization).
 * Feedback assertions cover the production message selection, NOT rendered system Toasts.
 */
@SuppressWarnings("deprecation")
public final class ChromeBookmarkDeviceTest extends InstrumentationTestCase {
    private final Queue worker = new Queue();
    private final Queue delivery = new Queue();
    private final Store store = new Store();
    private final List<Integer> messages = new ArrayList<>();
    private final List<RuntimeException> errors = new ArrayList<>();
    private final CountDownLatch destroyed = new CountDownLatch(1);
    private LifecycleTestActivity activity;
    private LifecycleTestActivity.Factory factory;
    private FrameLayout root;
    private ChromeController chrome;
    private BrowserTab current = page("https://isolated.invalid/a");
    private View button;
    private IconView star;
    private int hostClicks;

    private static final class Queue implements Executor {
        final LinkedBlockingQueue<Runnable> jobs = new LinkedBlockingQueue<>();
        @Override public void execute(Runnable job) { jobs.add(job); }
        boolean post(Runnable job) { execute(job); return true; }
        void runNext() {
            Runnable job = jobs.poll();
            assertNotNull("expected queued job", job);
            job.run();
        }
    }

    private static final class Store implements BookmarkOwner.Store {
        boolean marked;
        RuntimeException queryFailure, toggleFailure;
        String title;
        int queries, toggles;
        @Override public boolean query(String url) {
            assertNotSame("Store query must run off main", android.os.Looper.getMainLooper(),
                    android.os.Looper.myLooper());
            queries++;
            if (queryFailure != null) throw queryFailure;
            return marked;
        }
        @Override public boolean toggle(String url, String title) {
            assertNotSame("Store toggle must run off main", android.os.Looper.getMainLooper(),
                    android.os.Looper.myLooper());
            toggles++;
            this.title = title;
            if (toggleFailure != null) throw toggleFailure;
            marked = !marked;
            return marked;
        }
    }

    private static BrowserTab page(String url) {
        BrowserTab tab = new BrowserTab(7, false);
        tab.isHome = false;
        tab.url = url;
        tab.title = "captured title";
        return tab;
    }

    @Override protected void setUp() throws Exception {
        super.setUp();
        try {
        getInstrumentation().runOnMainSync(() -> {
            assertNull("do not replace another test factory", LifecycleTestActivity.factory);
            // FrostView requests Backdrop refresh on attach. Never sample an existing browser page.
            assertNull("no existing backdrop source", Backdrop.source());
            assertNull("no existing sheet source", Backdrop.sheetSourceView());
            assertNull("no retained browser bitmap", Backdrop.bitmap());
            assertNull("no retained sheet bitmap", Backdrop.sheetBitmap());
            factory = () -> new LifecycleTestActivity.Owner() {
                @Override public void onCreate(LifecycleTestActivity a) {
                    activity = a;
                    root = new FrameLayout(a);
                    a.setContentView(root);
                    ChromeController.Host host = (ChromeController.Host) Proxy.newProxyInstance(
                            ChromeController.Host.class.getClassLoader(),
                            new Class<?>[]{ChromeController.Host.class}, (proxy, method, args) -> {
                                switch (method.getName()) {
                                    case "theme": return Theme.light();
                                    case "dark": return false;
                                    case "root": return root;
                                    case "current": return current;
                                    case "tabCount": return 1;
                                    case "updateHomeStatus": return null;
                                    case "toggleBookmark": hostClicks++; chrome.toggleBookmark(); return null;
                                    default: throw new AssertionError("unexpected host: " + method.getName());
                                }
                            });
                    chrome = new ChromeController(a, host, worker, delivery::post, store,
                            (message, error) -> { messages.add(message); errors.add(error); });
                    // Resource/theme warmup only, never I18n.init (which reads Prefs).
                    assertFalse(I18n.s(R.string.nav_bookmark).isEmpty());
                    Theme.light();
                }
                @Override public void onResume() {}
                @Override public void onDestroy() {
                    if (chrome != null) chrome.dispose();
                    destroyed.countDown();
                }
                @Override public void onPickerRequest(int requestCode) { fail("no external picker"); }
            };
            LifecycleTestActivity.factory = factory;
        });
        Intent intent = new Intent(getInstrumentation().getTargetContext(), LifecycleTestActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        getInstrumentation().startActivitySync(intent);
        getInstrumentation().waitForIdleSync();
        } catch (Exception | Error failure) {
            // JUnit does not call tearDown after a failed setUp.
            getInstrumentation().runOnMainSync(this::release);
            getInstrumentation().waitForIdleSync();
            throw failure;
        }
    }

    private void release() {
        if (chrome != null) chrome.dispose();
        if (activity != null && !activity.isDestroyed()) activity.finish();
        if (factory != null && LifecycleTestActivity.factory == factory) LifecycleTestActivity.factory = null;
    }

    @Override protected void tearDown() throws Exception {
        try {
            getInstrumentation().runOnMainSync(this::release);
            if (activity != null) assertTrue("destroy timeout", destroyed.await(5, TimeUnit.SECONDS));
            getInstrumentation().waitForIdleSync();
        } finally { super.tearDown(); }
    }

    private void bind() {
        chrome.build();
        button = find(root, I18n.s(R.string.nav_bookmark));
        assertNotNull("real production bookmark button", button);
        star = (IconView) ((ViewGroup) button).getChildAt(0);
        chrome.updateChrome();
    }

    private static View find(View view, String label) {
        if (label.contentEquals(view.getContentDescription() == null ? "" : view.getContentDescription())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View result = find(group.getChildAt(i), label);
                if (result != null) return result;
            }
        }
        return null;
    }

    private void assertMarked(boolean marked) {
        assertEquals(marked ? Icons.STAR : Icons.BOOK, star.getType());
        assertEquals(I18n.s(marked ? R.string.nav_bookmark_on : R.string.nav_bookmark_off),
                button.getContentDescription().toString());
    }

    private void complete() {
        while (!worker.jobs.isEmpty()) {
            worker.runNext(); // Off main, fake Store only: not a real-disk end-to-end assertion.
            getInstrumentation().runOnMainSync(delivery::runNext);
        }
    }

    private void acceptMutationWithoutDelivery() {
        // toggleBookmark first selects again, which may enqueue a read before the toggle.
        int before = store.toggles;
        while (store.toggles == before) {
            worker.runNext();
            if (store.toggles == before) getInstrumentation().runOnMainSync(delivery::runNext);
        }
    }

    public void testRealButtonSuccessUsesCapturedTitleAndProductionFeedback() {
        getInstrumentation().runOnMainSync(this::bind);
        complete();
        getInstrumentation().runOnMainSync(() -> {
            assertMarked(false);
            assertTrue(messages.isEmpty()); // Query must not produce mutation feedback.
            assertTrue(button.performClick());
            current.title = "changed after click";
        });
        complete();
        getInstrumentation().runOnMainSync(() -> {
            assertMarked(true);
            assertEquals("captured title", store.title);
            assertEquals(Integer.valueOf(R.string.toast_bookmark_on), messages.get(0));
            assertNull(errors.get(0));
            assertTrue(button.performClick());
        });
        complete();
        getInstrumentation().runOnMainSync(() -> {
            assertMarked(false);
            assertEquals(2, hostClicks);
            assertEquals(Integer.valueOf(R.string.toast_bookmark_off), messages.get(1));
            assertNull(errors.get(1));
        });
    }

    public void testQueryAndToggleFailurePreserveStarAndRecover() {
        store.queryFailure = new IllegalStateException("query failure");
        getInstrumentation().runOnMainSync(this::bind);
        complete();
        getInstrumentation().runOnMainSync(() -> {
            assertMarked(false);
            assertEquals(Integer.valueOf(R.string.bookmark_operation_failed), messages.get(0));
            assertSame(store.queryFailure, errors.get(0));
            store.queryFailure = null;
            button.performClick();
        });
        complete();
        getInstrumentation().runOnMainSync(() -> {
            assertMarked(true);
            store.toggleFailure = new IllegalStateException("toggle failure");
            button.performClick();
        });
        complete();
        getInstrumentation().runOnMainSync(() -> {
            assertMarked(true); // Failed removal must not pretend the bookmark was removed.
            assertEquals(Integer.valueOf(R.string.bookmark_operation_failed), messages.get(2));
            assertSame(store.toggleFailure, errors.get(2));
            store.toggleFailure = null;
            button.performClick();
        });
        complete();
        getInstrumentation().runOnMainSync(() -> {
            assertMarked(false);
            assertEquals(Integer.valueOf(R.string.toast_bookmark_off), messages.get(3));
        });
    }

    public void testSameUrlAndPersistentIdReplacementIgnoresLateResult() {
        getInstrumentation().runOnMainSync(this::bind);
        complete();
        getInstrumentation().runOnMainSync(() -> button.performClick());
        acceptMutationWithoutDelivery(); // Accepted mutation, delivery delayed.
        getInstrumentation().runOnMainSync(() -> {
            current = page(current.url); // Same persisted ID/URL, distinct UI identity.
            chrome.updateChrome();
            delivery.runNext();
            assertMarked(false);
            assertTrue(messages.isEmpty());
        });
        complete(); // Fresh selection query is allowed to show committed storage state, silently.
        getInstrumentation().runOnMainSync(() -> { assertMarked(true); assertTrue(messages.isEmpty()); });
    }

    public void testHostChangedBeforeChromeRefreshRejectsLateFeedback() {
        getInstrumentation().runOnMainSync(this::bind);
        complete();
        getInstrumentation().runOnMainSync(() -> button.performClick());
        acceptMutationWithoutDelivery();
        getInstrumentation().runOnMainSync(() -> {
            current = page("https://isolated.invalid/b");
            delivery.runNext(); // Owner still selected A: production listener must check current host too.
            assertMarked(false);
            assertTrue(messages.isEmpty());
        });
    }

    public void testRealDestroyDisposesQueuedDeliveryAndFurtherClicks() throws Exception {
        getInstrumentation().runOnMainSync(this::bind);
        complete();
        getInstrumentation().runOnMainSync(() -> button.performClick());
        acceptMutationWithoutDelivery();
        getInstrumentation().runOnMainSync(activity::finish);
        assertTrue("destroy timeout", destroyed.await(5, TimeUnit.SECONDS));
        getInstrumentation().runOnMainSync(() -> {
            delivery.runNext();
            chrome.dispose(); // Repeat release is harmless.
            button.performClick();
            assertMarked(false);
            assertTrue(messages.isEmpty());
            assertTrue(worker.jobs.isEmpty());
            assertEquals(1, store.toggles); // Already accepted fake mutation may finish.
        });
    }

    /** Narrow main-thread binding, submission, result binding and icon draw; no startup/SQL audit. */
    public void testStrictModePositiveControlThenProductionBindingAndSubmission() throws Exception {
        File file = new File(getInstrumentation().getTargetContext().getCacheDir(),
                "bookmark-strict-" + UUID.randomUUID() + ".tmp");
        try {
            try (FileOutputStream output = new FileOutputStream(file)) { output.write(42); }
            List<Violation> control = audit(() -> {
                try (FileInputStream input = new FileInputStream(file)) { assertEquals(42, input.read()); }
                catch (java.io.IOException error) { throw new AssertionError(error); }
            });
            assertTrue("positive control must capture DiskReadViolation", control.stream()
                    .anyMatch(violation -> violation instanceof DiskReadViolation));
            List<Violation> binding = audit(() -> { bind(); button.performClick(); });
            assertTrue("binding/select/toggle submissions must be disk/network-free: " + binding,
                    binding.isEmpty());
            assertEquals(0, store.queries);
            assertEquals(0, store.toggles);
            // Keep the main policy installed while fake storage runs OFF main; guard both the
            // resulting production listener and actual View.draw, not just enqueue operations.
            List<Violation> results = audit(() -> {}, () -> {
                while (!worker.jobs.isEmpty()) {
                    worker.runNext();
                    getInstrumentation().runOnMainSync(() -> {
                        delivery.runNext();
                        android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
                                96, 96, android.graphics.Bitmap.Config.ARGB_8888);
                        try {
                            star.layout(0, 0, 96, 96);
                            star.draw(new android.graphics.Canvas(bitmap));
                        } finally { bitmap.recycle(); }
                    });
                }
                getInstrumentation().runOnMainSync(chrome::updateChrome);
                worker.runNext();
                getInstrumentation().runOnMainSync(() -> {
                    delivery.runNext(); // Fresh updateChrome query -> real production listener.
                    android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(
                            96, 96, android.graphics.Bitmap.Config.ARGB_8888);
                    try { star.draw(new android.graphics.Canvas(bitmap)); }
                    finally { bitmap.recycle(); }
                });
            });
            assertTrue("production result binding/draw must be disk/network-free: " + results,
                    results.isEmpty());
            getInstrumentation().runOnMainSync(() -> {
                assertMarked(true);
                assertEquals(Integer.valueOf(R.string.toast_bookmark_on), messages.get(0));
            });
        } finally {
            assertTrue("delete only own positive-control file", !file.exists() || file.delete());
        }
    }

    private List<Violation> audit(Runnable action) throws Exception {
        return audit(action, () -> {});
    }

    private List<Violation> audit(Runnable action, Runnable backgroundPhase) throws Exception {
        ExecutorService listener = Executors.newSingleThreadExecutor();
        List<Violation> violations = new ArrayList<>();
        StrictMode.ThreadPolicy[] previous = new StrictMode.ThreadPolicy[1];
        try {
            getInstrumentation().runOnMainSync(() -> {
                previous[0] = StrictMode.getThreadPolicy();
                StrictMode.setThreadPolicy(new StrictMode.ThreadPolicy.Builder()
                        .detectDiskReads().detectDiskWrites().detectNetwork()
                        .penaltyListener(listener, violations::add).build());
            });
            try {
                getInstrumentation().runOnMainSync(action);
                // Caller runs fake Store here on the instrumentation thread, delivering on main
                // while the policy remains installed. The worker itself is intentionally unguarded.
                backgroundPhase.run();
                getInstrumentation().waitForIdleSync();
            } finally {
                getInstrumentation().runOnMainSync(() -> StrictMode.setThreadPolicy(previous[0]));
            }
            getInstrumentation().waitForIdleSync();
            listener.submit(() -> {}).get(5, TimeUnit.SECONDS);
            return new ArrayList<>(violations);
        } finally {
            listener.shutdown();
            assertTrue("StrictMode listener drain timeout", listener.awaitTermination(5, TimeUnit.SECONDS));
        }
    }
}
