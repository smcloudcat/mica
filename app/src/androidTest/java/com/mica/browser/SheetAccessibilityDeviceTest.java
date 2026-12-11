package com.mica.browser.ui;

import android.content.Intent;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import com.mica.browser.app.LifecycleTestActivity;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Real View/show/dismiss contracts on a blank debug host, not a TalkBack user acceptance test. */
@SuppressWarnings("deprecation")
public final class SheetAccessibilityDeviceTest extends InstrumentationTestCase {
    private LifecycleTestActivity activity;
    private Button opener;
    private View background;
    private final List<Sheet> sheets = new ArrayList<>();

    @Override protected void setUp() throws Exception {
        super.setUp();
        CountDownLatch resumed = new CountDownLatch(1);
        LifecycleTestActivity.factory = () -> new LifecycleTestActivity.Owner() {
            @Override public void onCreate(LifecycleTestActivity host) {
                activity = host;
                FrameLayout content = new FrameLayout(host);
                opener = new Button(host);
                opener.setText("Open test panel");
                opener.setFocusableInTouchMode(true);
                content.addView(opener);
                host.setContentView(content);
                ViewGroup decor = (ViewGroup) host.getWindow().getDecorView();
                background = decor.getChildAt(0);
                background.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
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
        ui(() -> assertTrue(opener.requestFocus()));
    }

    @Override protected void tearDown() throws Exception {
        try {
            if (activity != null) ui(() -> {
                for (Sheet sheet : sheets) sheet.dismiss();
                activity.finish();
            });
            getInstrumentation().waitForIdleSync();
        } finally {
            LifecycleTestActivity.factory = null;
            super.tearDown();
        }
    }

    public void testTitleCloseTargetAndBackgroundRestored() throws Exception {
        Sheet[] value = new Sheet[1];
        ui(() -> {
            Sheet sheet = newSheet("Panel title");
            value[0] = sheet;
            sheet.show();
            ViewGroup overlay = sheet.overlayView();
            ViewGroup panel = (ViewGroup) overlay.getChildAt(1);
            assertEquals("Panel title", panel.getAccessibilityPaneTitle());
            ViewGroup content = (ViewGroup) panel.getChildAt(0);
            ViewGroup header = (ViewGroup) content.getChildAt(1);
            ViewGroup titleRow = (ViewGroup) header.getChildAt(0);
            assertTrue(titleRow.getChildAt(0).isAccessibilityHeading());
            View close = titleRow.getChildAt(1);
            assertEquals(Ui.dpi(activity, 48), close.getLayoutParams().width);
            assertEquals(Ui.dpi(activity, 48), close.getLayoutParams().height);
            assertNotNull(close.getContentDescription());
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                    background.getImportantForAccessibility());
        });
        getInstrumentation().waitForIdleSync();
        ui(() -> {
            assertTrue(isWithin(activity.getWindow().getDecorView().findFocus(), value[0].overlayView()));
            value[0].dismiss();
        });
        awaitRemoved(value[0]);
        ui(() -> {
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, background.getImportantForAccessibility());
            assertSame(opener, activity.getWindow().getDecorView().findFocus());
        });
    }

    public void testNestedTopDismissRestoresUnderlyingPanelThenOpener() throws Exception {
        Sheet[] pair = new Sheet[2];
        ui(() -> { pair[0] = newSheet("First"); pair[0].show(); });
        getInstrumentation().waitForIdleSync();
        ui(() -> { pair[1] = newSheet("Second"); pair[1].show(); });
        getInstrumentation().waitForIdleSync();
        ui(() -> {
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                    pair[0].overlayView().getImportantForAccessibility());
            pair[1].dismiss();
        });
        awaitRemoved(pair[1]);
        ui(() -> {
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, pair[0].overlayView().getImportantForAccessibility());
            assertTrue(isWithin(activity.getWindow().getDecorView().findFocus(), pair[0].overlayView()));
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                    background.getImportantForAccessibility());
            pair[0].dismiss();
        });
        awaitRemoved(pair[0]);
        ui(() -> assertSame(opener, activity.getWindow().getDecorView().findFocus()));
    }

    public void testOutOfOrderDismissDoesNotExposeBackgroundOrStealFocus() throws Exception {
        Sheet[] pair = new Sheet[2];
        ui(() -> { pair[0] = newSheet("First"); pair[0].show(); });
        getInstrumentation().waitForIdleSync();
        ui(() -> { pair[1] = newSheet("Second"); pair[1].show(); });
        getInstrumentation().waitForIdleSync();
        ui(() -> pair[0].dismiss());
        awaitRemoved(pair[0]);
        ui(() -> {
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                    background.getImportantForAccessibility());
            assertTrue(isWithin(activity.getWindow().getDecorView().findFocus(), pair[1].overlayView()));
            pair[1].dismiss();
        });
        awaitRemoved(pair[1]);
        ui(() -> assertSame(opener, activity.getWindow().getDecorView().findFocus()));
    }

    public void testRapidReopenIgnoresOldExitCallbacks() throws Exception {
        Sheet[] value = new Sheet[1];
        int[] dismissCalls = {0};
        ui(() -> {
            value[0] = newSheet("Reopen").onDismiss(() -> dismissCalls[0]++);
            value[0].show();
            value[0].dismiss();
            value[0].show();
        });
        // Barrier after the old fallback deadline, without sleeping or changing animation settings.
        awaitUiDelay(300);
        ui(() -> {
            assertTrue(value[0].isShown());
            assertNotNull(value[0].overlayView().getParent());
            assertEquals(1, dismissCalls[0]);
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
                    background.getImportantForAccessibility());
            value[0].dismiss();
        });
        awaitRemoved(value[0]);
    }

    public void testExternalImportanceChangeIsNotOverwrittenOnDismiss() throws Exception {
        Sheet[] value = new Sheet[1];
        ui(() -> {
            value[0] = newSheet("External owner");
            value[0].show();
            background.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            value[0].dismiss();
        });
        awaitRemoved(value[0]);
        ui(() -> assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO,
                background.getImportantForAccessibility()));
    }

    public void testExternalModalFocusIsNotStolenOnDismiss() throws Exception {
        Sheet[] value = new Sheet[1];
        Button[] other = new Button[1];
        ui(() -> { value[0] = newSheet("Sheet"); value[0].show(); });
        getInstrumentation().waitForIdleSync();
        ui(() -> {
            other[0] = new Button(activity);
            other[0].setText("External modal");
            other[0].setFocusableInTouchMode(true);
            ((ViewGroup) activity.getWindow().getDecorView()).addView(other[0]);
            assertTrue(other[0].requestFocus());
            value[0].dismiss();
        });
        awaitRemoved(value[0]);
        ui(() -> {
            assertSame(other[0], activity.getWindow().getDecorView().findFocus());
            ((ViewGroup) other[0].getParent()).removeView(other[0]);
        });
    }

    public void testActivityFinishWithoutDismissReleasesDecorOwnership() throws Exception {
        CountDownLatch detached = new CountDownLatch(1);
        ViewGroup[] root = new ViewGroup[1];
        ui(() -> {
            Sheet sheet = newSheet("Finish host");
            root[0] = (ViewGroup) activity.getWindow().getDecorView();
            sheet.show();
            sheet.overlayView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) {}
                @Override public void onViewDetachedFromWindow(View view) { detached.countDown(); }
            });
        });
        getInstrumentation().waitForIdleSync();
        ui(() -> activity.finish());
        assertTrue("Finishing host must detach overlay", detached.await(5, TimeUnit.SECONDS));
        getInstrumentation().waitForIdleSync();
        ui(() -> {
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES,
                    background.getImportantForAccessibility());
            try {
                java.lang.reflect.Field field = SheetAccessibility.class.getDeclaredField("STATES");
                field.setAccessible(true);
                java.util.Map<?, ?> states = (java.util.Map<?, ?>) field.get(null);
                assertFalse("Static ownership must not retain finished decor", states.containsKey(root[0]));
                assertTrue("No Sheet state should survive the last host", states.isEmpty());
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            }
        });
        // This test intentionally never invokes Sheet.dismiss(), including teardown.
        sheets.clear();
    }

    private Sheet newSheet(String title) {
        Sheet sheet = new Sheet(activity, Theme.light()).blurBehind(false).title(title);
        sheets.add(sheet);
        return sheet;
    }

    private static boolean isWithin(View view, View ancestor) {
        while (view != null) {
            if (view == ancestor) return true;
            view = view.getParent() instanceof View ? (View) view.getParent() : null;
        }
        return false;
    }

    private void awaitRemoved(Sheet sheet) throws Exception {
        awaitUiDelay(300);
        ui(() -> assertNull("Dismissed overlay must detach", sheet.overlayView().getParent()));
    }

    private void awaitUiDelay(long millis) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        ui(() -> activity.getWindow().getDecorView().postDelayed(done::countDown, millis));
        assertTrue("UI deadline did not run", done.await(5, TimeUnit.SECONDS));
        getInstrumentation().waitForIdleSync();
    }

    private void ui(Runnable action) throws Exception {
        getInstrumentation().runOnMainSync(action);
    }
}
