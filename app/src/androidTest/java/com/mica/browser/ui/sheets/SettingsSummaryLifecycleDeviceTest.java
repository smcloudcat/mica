package com.mica.browser.ui.sheets;

import android.content.Intent;
import android.os.Looper;
import android.test.InstrumentationTestCase;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.mica.browser.app.LifecycleTestActivity;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;

import java.lang.reflect.Field;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Real blank-host dismiss/detach, fake data only. Does not open MainActivity or user stores. */
@SuppressWarnings("deprecation")
public final class SettingsSummaryLifecycleDeviceTest extends InstrumentationTestCase {
    private LifecycleTestActivity activity;
    private Sheet sheet;
    private SettingsSummaryBinding<Integer> binding;

    @Override protected void setUp() throws Exception {
        super.setUp();
        CountDownLatch resumed = new CountDownLatch(1);
        LifecycleTestActivity.factory = () -> new LifecycleTestActivity.Owner() {
            @Override public void onCreate(LifecycleTestActivity host) {
                activity = host;
                host.setContentView(new FrameLayout(host));
            }
            @Override public void onResume() { resumed.countDown(); }
            @Override public void onDestroy() {}
            @Override public void onPickerRequest(int requestCode) {
                throw new AssertionError("No external UI allowed");
            }
        };
        Intent intent = new Intent(getInstrumentation().getTargetContext(), LifecycleTestActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        getInstrumentation().startActivitySync(intent);
        assertTrue("Blank host did not resume", resumed.await(10, TimeUnit.SECONDS));
        getInstrumentation().waitForIdleSync();
    }

    @Override protected void tearDown() throws Exception {
        try {
            if (activity != null) ui(() -> {
                if (binding != null) binding.close();
                if (sheet != null) sheet.dismiss();
                activity.finish();
            });
            getInstrumentation().waitForIdleSync();
        } finally {
            LifecycleTestActivity.factory = null;
            super.tearDown();
        }
    }

    public void testDismissImmediatelyReleasesAndSilencesLateSuccess() throws Exception {
        lateResult(false, false);
    }

    public void testDismissImmediatelyReleasesAndSilencesLateError() throws Exception {
        lateResult(false, true);
    }

    public void testActualRemoveViewReleasesAndSilencesLateSuccess() throws Exception {
        lateResult(true, false);
    }

    public void testActualRemoveViewReleasesAndSilencesLateError() throws Exception {
        lateResult(true, true);
    }

    private void lateResult(boolean detach, boolean failRead) throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        BlockingQueue<Runnable> mainResults = new LinkedBlockingQueue<>();
        AtomicReference<Throwable> workerFailure = new AtomicReference<>();
        int[] hooks = {0, 0}, dismissCalls = {0};
        try {
            ui(() -> {
                Theme theme = Theme.light();
                sheet = new Sheet(activity, theme).blurBehind(false).title("Summary lifecycle");
                binding = new SettingsSummaryBinding<>(activity, theme, 0, "Plugins",
                        "Loading", "Read failed", null, view -> {}, sheet.overlayView(),
                        () -> sheet.isShown() && sheet.overlayView().isAttachedToWindow(),
                        worker, mainResults::add, filter -> {
                            if (Looper.myLooper() == Looper.getMainLooper()) {
                                workerFailure.set(new AssertionError("Source ran on main"));
                            }
                            entered.countDown();
                            try {
                                if (!release.await(10, TimeUnit.SECONDS)) {
                                    throw new IllegalStateException("Source release timed out");
                                }
                            } catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException("Source interrupted", interrupted);
                            }
                            if (failRead) throw new IllegalStateException("Fake read failure");
                            return 7;
                        }, count -> "Count " + count);
                sheet.body().addView(binding.row);
                // Two registrations exercise additive ownership without replacing onDismiss.
                sheet.onDismissing(() -> { hooks[0]++; binding.close(); });
                sheet.onDismissing(() -> hooks[1]++);
                sheet.onDismiss(() -> dismissCalls[0]++);
                sheet.show();
                assertTrue(sheet.overlayView().isAttachedToWindow());
                binding.refresh();
            });
            assertTrue("Source did not start", entered.await(10, TimeUnit.SECONDS));
            ui(() -> {
                if (detach) {
                    ViewGroup parent = (ViewGroup) sheet.overlayView().getParent();
                    assertNotNull(parent);
                    parent.removeView(sheet.overlayView()); // Real framework detach, not listener dispatch.
                    assertFalse(sheet.overlayView().isAttachedToWindow());
                } else {
                    sheet.dismiss();
                    assertFalse(sheet.isShown());
                    assertEquals(1, hooks[0]);
                    assertEquals(1, hooks[1]);
                    assertEquals("Legacy onDismiss must remain animation-end only", 0, dismissCalls[0]);
                    sheet.dismiss();
                    assertEquals(1, hooks[0]);
                    assertEquals(1, hooks[1]);
                }
                assertReleased(); // Same UI turn: cannot be satisfied by delayed animation cleanup.
                assertEquals("Loading", binding.summary.getText().toString());
            });
            release.countDown();
            Runnable result = mainResults.poll(10, TimeUnit.SECONDS);
            assertNotNull("Worker did not deliver a late result", result);
            ui(() -> {
                result.run(); // Dispatch the real owner's queued completion on main.
                assertEquals("Loading", binding.summary.getText().toString());
                binding.refresh();
                assertReleased();
            });
            worker.shutdown();
            assertTrue("Worker did not finish", worker.awaitTermination(10, TimeUnit.SECONDS));
            assertTrue("Closed binding accepted another query", mainResults.isEmpty());
            if (workerFailure.get() != null) throw new AssertionError(workerFailure.get());
        } finally {
            release.countDown();
            worker.shutdownNow();
            assertTrue("Worker cleanup timed out", worker.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private void assertReleased() {
        try {
            Field ownerField = SettingsSummaryBinding.class.getDeclaredField("owner");
            ownerField.setAccessible(true);
            Object owner = ownerField.get(binding);
            for (String name : new String[]{"visible", "render", "failure"}) {
                Field callback = ListQueryOwner.class.getDeclaredField(name);
                callback.setAccessible(true);
                assertNull("Retained UI callback: " + name, callback.get(owner));
            }
            Field lifetime = SettingsSummaryBinding.class.getDeclaredField("lifetime");
            lifetime.setAccessible(true);
            assertNull("Binding retained its lifetime view", lifetime.get(binding));
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private void ui(Runnable action) { getInstrumentation().runOnMainSync(action); }
}
