package com.mica.browser.ui.sheets;

import android.os.Looper;
import android.test.InstrumentationTestCase;
import android.widget.FrameLayout;
import com.mica.browser.ui.Theme;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/** Real production Views, fake data only. Workers run on the instrumentation thread. */
@SuppressWarnings("deprecation")
public final class SettingsSummaryBindingDeviceTest extends InstrumentationTestCase {
    private static final class Queue implements Executor {
        final List<Runnable> jobs = new ArrayList<>();
        public void execute(Runnable job) { jobs.add(job); }
        void run() { jobs.remove(0).run(); }
    }
    private SettingsSummaryBinding<Integer> binding(Executor worker, Executor main,
            ListQueryOwner.Source<Integer> source, int[] clicks) {
        android.content.Context c = getInstrumentation().getTargetContext();
        return new SettingsSummaryBinding<>(c, Theme.light(), 0, "Plugins", "Loading", "Read failed",
                null, view -> clicks[0]++, new FrameLayout(c), () -> true, worker, main,
                filter -> {
                    assertNotSame("source must be off main", Looper.getMainLooper(), Looper.myLooper());
                    return source.query(filter);
                }, value -> "Count " + value);
    }
    public void testIndependentResultsErrorsAndNavigation() {
        Queue worker = new Queue(), main = new Queue();
        SettingsSummaryBinding<?>[] bindings = new SettingsSummaryBinding<?>[2];
        int[] calls = {0}, clicks = {0};
        getInstrumentation().runOnMainSync(() -> {
            bindings[0] = binding(worker, main, filter -> { calls[0]++; return 3; }, clicks);
            bindings[1] = binding(worker, main, filter -> { throw new IllegalStateException("fake"); }, clicks);
            for (SettingsSummaryBinding<?> b : bindings) {
                assertEquals("Loading", b.summary.getText().toString()); b.refresh(); b.row.performClick();
            }
            assertEquals(0, calls[0]); assertEquals(2, clicks[0]);
        });
        worker.run(); worker.run();
        getInstrumentation().runOnMainSync(() -> {
            assertEquals("Loading", bindings[0].summary.getText().toString());
            main.run(); main.run();
            assertEquals("Count 3", bindings[0].summary.getText().toString());
            assertEquals("Read failed", bindings[1].summary.getText().toString());
            bindings[1].row.performClick(); assertEquals(3, clicks[0]);
            for (SettingsSummaryBinding<?> b : bindings) b.close();
        });
    }
    public void testCloseSilencesQueuedResultAndCancelsUnstartedRead() {
        Queue worker = new Queue(), main = new Queue();
        SettingsSummaryBinding<?>[] bindings = new SettingsSummaryBinding<?>[2];
        int[] calls = {0};
        getInstrumentation().runOnMainSync(() -> {
            bindings[0] = binding(worker, main, filter -> { calls[0]++; return 9; }, new int[1]);
            bindings[0].refresh();
        });
        worker.run();
        getInstrumentation().runOnMainSync(() -> {
            bindings[0].close(); main.run(); bindings[0].refresh();
            assertEquals("Loading", bindings[0].summary.getText().toString());
            bindings[1] = binding(worker, main, filter -> { calls[0]++; return 7; }, new int[1]);
            bindings[1].refresh(); bindings[1].close();
        });
        worker.run(); assertEquals(1, calls[0]); assertTrue(main.jobs.isEmpty());
    }
    public void testWorkerAndMainRejectionNeverRenderSuccess() {
        Queue worker = new Queue();
        Executor reject = job -> { throw new RejectedExecutionException("fake rejection"); };
        SettingsSummaryBinding<?>[] bindings = new SettingsSummaryBinding<?>[2];
        getInstrumentation().runOnMainSync(() -> {
            bindings[0] = binding(worker, reject, filter -> 1, new int[1]); bindings[0].refresh();
            bindings[1] = binding(reject, new Queue(), filter -> 1, new int[1]); bindings[1].refresh();
            assertEquals("Read failed", bindings[1].summary.getText().toString());
        });
        worker.run();
        getInstrumentation().runOnMainSync(() -> {
            bindings[0].refresh(); assertTrue(worker.jobs.isEmpty());
            assertEquals("Loading", bindings[0].summary.getText().toString());
            for (SettingsSummaryBinding<?> b : bindings) b.close();
        });
    }
}
