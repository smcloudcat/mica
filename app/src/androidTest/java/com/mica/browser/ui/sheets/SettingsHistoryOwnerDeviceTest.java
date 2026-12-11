package com.mica.browser.ui.sheets;

import android.content.Intent;
import android.test.InstrumentationTestCase;
import android.widget.FrameLayout;
import com.mica.browser.app.LifecycleTestActivity;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/** Real framework destruction, fake history only. Never launches MainActivity or opens Db/Prefs. */
@SuppressWarnings("deprecation")
public final class SettingsHistoryOwnerDeviceTest extends InstrumentationTestCase {
    private static final class Queue implements Executor {
        final List<Runnable> jobs = new ArrayList<>();
        public void execute(Runnable job) { jobs.add(job); }
        void run() { jobs.remove(0).run(); }
    }
    public void testProductionInlineConfirmationKeepsOwnerAndCancelDoesNotClear() {
        getInstrumentation().runOnMainSync(() -> {
            Queue worker = new Queue(), main = new Queue();
            int[] writes = {0};
            boolean[] active = {true};
            android.content.Context context = getInstrumentation().getTargetContext();
            android.widget.LinearLayout card = new android.widget.LinearLayout(context);
            android.view.View row = new android.view.View(context);
            android.widget.TextView summary = new android.widget.TextView(context);
            card.addView(row);
            SettingsHistoryOwner owner = new SettingsHistoryOwner(worker, main,
                    new SettingsHistoryOwner.Source() {
                        public int count() { return 0; }
                        public void clear() { writes[0]++; }
                    }, () -> active[0], (count, cleared) -> {},
                    error -> fail(error.toString()), error -> fail(error.toString()));
            SettingsSheet.bindHistoryConfirmation(context, com.mica.browser.ui.Theme.light(),
                    card, row, summary, owner);
            android.widget.LinearLayout confirmation = (android.widget.LinearLayout) card.getChildAt(1);
            android.widget.LinearLayout actions = (android.widget.LinearLayout)
                    confirmation.getChildAt(confirmation.getChildCount() - 1);
            row.performClick();
            assertTrue(owner.isActive()); // Confirmation stays scoped to this operation owner.
            assertEquals(android.view.View.VISIBLE, confirmation.getVisibility());
            actions.getChildAt(0).performClick();
            assertTrue(worker.jobs.isEmpty());
            row.performClick(); actions.getChildAt(1).performClick();
            assertEquals(1, worker.jobs.size());
            worker.run(); main.run(); assertEquals(1, writes[0]);
            row.performClick(); active[0] = false;
            actions.getChildAt(1).performClick();
            assertTrue(worker.jobs.isEmpty()); assertEquals(1, writes[0]);
            owner.close();
        });
    }

    public void testRealActivityDestructionSilencesAlreadyQueuedClearResult() throws Exception {
        Queue worker = new Queue(), main = new Queue();
        CountDownLatch destroyed = new CountDownLatch(1);
        SettingsHistoryOwner[] owner = new SettingsHistoryOwner[1];
        int[] clears = {0}, renders = {0};
        LifecycleTestActivity activity = null;
        getInstrumentation().runOnMainSync(() -> {
            assertNull("do not replace another lifecycle test factory", LifecycleTestActivity.factory);
            LifecycleTestActivity.factory = () -> new LifecycleTestActivity.Owner() {
                @Override public void onCreate(LifecycleTestActivity a) {
                    FrameLayout root = new FrameLayout(a);
                    a.setContentView(root);
                    owner[0] = new SettingsHistoryOwner(worker, main,
                            new SettingsHistoryOwner.Source() {
                                public int count() { return 0; }
                                public void clear() { clears[0]++; }
                            }, () -> !a.isFinishing() && !a.isDestroyed() && root.isAttachedToWindow(),
                            (count, cleared) -> renders[0]++, error -> fail(error.toString()),
                            error -> fail(error.toString()));
                    root.addOnAttachStateChangeListener(new android.view.View.OnAttachStateChangeListener() {
                        public void onViewAttachedToWindow(android.view.View view) {}
                        public void onViewDetachedFromWindow(android.view.View view) { owner[0].close(); }
                    });
                }
                public void onResume() {}
                public void onDestroy() { destroyed.countDown(); }
                public void onPickerRequest(int requestCode) { fail("no external picker"); }
            };
        });
        try {
            Intent intent = new Intent(getInstrumentation().getTargetContext(), LifecycleTestActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity = (LifecycleTestActivity) getInstrumentation().startActivitySync(intent);
            getInstrumentation().waitForIdleSync();
            getInstrumentation().runOnMainSync(() -> owner[0].clear());
            // Run accepted fake SQL off the UI thread; delay its UI delivery until after destroy.
            worker.run();
            assertEquals(1, clears[0]);
            LifecycleTestActivity launched = activity;
            getInstrumentation().runOnMainSync(launched::finish);
            assertTrue("Activity destruction timed out", destroyed.await(5, TimeUnit.SECONDS));
            getInstrumentation().waitForIdleSync();
            getInstrumentation().runOnMainSync(() -> { main.run(); owner[0].clear(); });
            assertEquals(0, renders[0]);
            assertTrue(worker.jobs.isEmpty());
        } finally {
            LifecycleTestActivity launched = activity;
            getInstrumentation().runOnMainSync(() -> {
                if (owner[0] != null) owner[0].close();
                if (launched != null && !launched.isDestroyed()) launched.finish();
                LifecycleTestActivity.factory = null;
            });
        }
    }
}
