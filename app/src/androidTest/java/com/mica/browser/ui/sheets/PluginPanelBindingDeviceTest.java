package com.mica.browser.ui.sheets;

import android.os.Looper;
import android.test.InstrumentationTestCase;
import android.widget.TextView;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.plugin.Plugin;
import com.mica.browser.plugin.PluginManifest;
import com.mica.browser.ui.Theme;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/** Production binding and Views; only synthetic metadata, no Activity/Prefs/plugin files. */
@SuppressWarnings("deprecation")
public final class PluginPanelBindingDeviceTest extends InstrumentationTestCase {
    private static final class Queue implements Executor {
        final List<Runnable> jobs = new ArrayList<>();
        public void execute(Runnable job) { jobs.add(job); }
        void run() { jobs.remove(0).run(); }
    }
    private Plugin plugin() {
        PluginManifest manifest = new PluginManifest();
        manifest.id = "fake"; manifest.name = "Fake";
        return new Plugin(new File("fake-not-read"), manifest, false);
    }
    private PluginPanelBinding binding(Executor worker, Executor main,
            ListQueryOwner.Source<PluginPanelBinding.State> source, int[] effects) {
        android.content.Context c = getInstrumentation().getTargetContext();
        return new PluginPanelBinding(c, Theme.light(), "https://example.test/", worker, main,
                filter -> {
                    assertNotSame(Looper.getMainLooper(), Looper.myLooper());
                    return source.query(filter);
                }, () -> true, p -> {
                    assertSame(Looper.getMainLooper(), Looper.myLooper());
                    TextView row = new TextView(c); row.setText(p.displayName()); return row;
                }, state -> effects[0]++);
    }
    public void testCountRowsAndMutationRefreshAreDeferred() {
        Queue worker = new Queue(), main = new Queue();
        PluginPanelBinding[] b = new PluginPanelBinding[1];
        int[] writes = {0}, effects = {0};
        getInstrumentation().runOnMainSync(() -> {
            b[0] = binding(worker, main, f -> new PluginPanelBinding.State(
                    Collections.singletonList(plugin()), writes[0], null, false), effects);
            b[0].refresh(); assertEquals(0, b[0].list.getChildCount());
        });
        worker.run();
        getInstrumentation().runOnMainSync(() -> {
            main.run(); assertEquals(1, b[0].list.getChildCount());
            assertEquals(I18n.s(R.string.p34_plugins_count, 1), b[0].count.getText().toString());
            b[0].mutate(() -> { assertNotSame(Looper.getMainLooper(), Looper.myLooper()); writes[0]++; });
            assertEquals(0, writes[0]);
        });
        worker.run();
        getInstrumentation().runOnMainSync(() -> {
            main.run(); assertEquals(1, writes[0]); assertEquals(2, effects[0]); b[0].close();
        });
    }
    public void testCloseSilencesLateResultsAndAcceptedWriteStillFinishes() {
        Queue worker = new Queue(), main = new Queue();
        PluginPanelBinding[] b = new PluginPanelBinding[1]; int[] effects = {0}, writes = {0};
        getInstrumentation().runOnMainSync(() -> {
            b[0] = binding(worker, main, f -> new PluginPanelBinding.State(
                    Collections.emptyList(), 0, "late", true), effects); b[0].refresh();
        });
        worker.run();
        getInstrumentation().runOnMainSync(() -> {
            b[0].mutate(() -> writes[0]++); b[0].close(); main.run();
            assertEquals(0, effects[0]);
        });
        worker.run(); assertEquals(1, writes[0]); assertTrue(main.jobs.isEmpty());
    }
    public void testQueryFailureAndWorkerRejectionDoNotRenderFakeZero() {
        Queue worker = new Queue(), main = new Queue(); PluginPanelBinding[] b = new PluginPanelBinding[2];
        getInstrumentation().runOnMainSync(() -> {
            b[0] = binding(worker, main, f -> { throw new IllegalStateException("fake"); }, new int[1]);
            b[1] = binding(job -> { throw new RejectedExecutionException("fake"); }, main,
                    f -> { fail("rejected read"); return null; }, new int[1]);
            b[0].refresh(); b[1].refresh();
            assertEquals(I18n.s(R.string.settings_plugins_error), b[1].count.getText().toString());
        });
        worker.run();
        getInstrumentation().runOnMainSync(() -> {
            main.run(); assertEquals(I18n.s(R.string.settings_plugins_error), b[0].count.getText().toString());
            b[0].close(); b[1].close();
        });
    }
}
