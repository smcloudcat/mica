package com.mica.browser.app;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Debug;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import android.view.ViewGroup;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Opt-in measurement fixture: run this class alone, serially, on an idle test device.
 * Reuses the debug-only shell, never MainActivity/TabManager/BrowserFactory, user sessions,
 * Prefs/Db, proxy APIs, cookies or public network. The runner still starts the target Application.
 * WebView itself uses the app's default provider/profile; this is NOT profile isolation and
 * must not be run alongside a real browser session. No profile clearing or global timer changes.
 *
 * Reports CONTROL-ONLY synchronous UI-thread detach/pause/attach/resume costs, NOT product
 * tab switching, first frame, input-to-visible latency, release performance or natural pressure.
 * One control measures same-selection/no-op overhead; 10/30 controls measure real swaps.
 * Main-process PSS includes the host, instrumentation and provider allocations, NOT renderer
 * processes; samples are snapshots, not per-control attribution or retained-memory proof.
 * No performance pass/fail thresholds and no fabricated/reference performance numbers.
 */
@SuppressWarnings("deprecation")
public final class WebViewControlBenchmarkDeviceTest extends InstrumentationTestCase {
    private static final int WARMUP = 30;
    private static final int SAMPLES = 120;
    private static final int PSS_SAMPLES = 5;
    private static final int TIMEOUT_SECONDS = 20;
    private final List<Owner> owners = new ArrayList<>(); // Main-thread confined.

    private static final class Owner implements LifecycleTestActivity.Owner {
        LifecycleTestActivity activity;
        FrameLayout root;
        final List<WebView> controls = new ArrayList<>();
        final CountDownLatch destroyed = new CountDownLatch(1);
        int selected = -1;
        boolean released;
        final AtomicReference<AssertionError> rendererFailure = new AtomicReference<>();

        void checkRenderer() {
            AssertionError failure = rendererFailure.get();
            if (failure != null) throw failure;
        }

        @Override public void onCreate(LifecycleTestActivity activity) {
            this.activity = activity;
            root = new FrameLayout(activity);
            activity.setContentView(root);
        }
        @Override public void onResume() { }
        @Override public void onPickerRequest(int requestCode) {
            throw new AssertionError("Control fixture must never open a picker");
        }
        @Override public void onDestroy() {
            try { releaseControls(); } finally { destroyed.countDown(); }
        }

        void select(int index) {
            if (released) throw new AssertionError("Host already released");
            checkRenderer();
            if (selected == index) return;
            if (selected >= 0) {
                WebView old = controls.get(selected);
                root.removeView(old);
                old.onPause();
            }
            WebView next = controls.get(index);
            root.addView(next, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            next.onResume();
            selected = index;
        }

        void releaseControls() {
            if (released) return;
            released = true;
            RuntimeException failure = null;
            // Attempt every destroy even if a provider throws while cleaning one control.
            for (WebView web : controls) {
                try {
                    if (web.getParent() instanceof ViewGroup) {
                        ((ViewGroup) web.getParent()).removeView(web);
                    }
                    web.stopLoading();
                    web.setWebViewClient(new WebViewClient());
                    web.onPause();
                } catch (RuntimeException error) {
                    if (failure == null) failure = error; else failure.addSuppressed(error);
                } finally {
                    try { web.destroy(); } catch (RuntimeException error) {
                        if (failure == null) failure = error; else failure.addSuppressed(error);
                    }
                }
            }
            controls.clear();
            selected = -1;
            if (failure != null) throw failure;
        }
    }

    public void testControlOnlyOneTenThirtySyntheticPages() throws Throwable {
        final LifecycleTestActivity.Factory[] previous = new LifecycleTestActivity.Factory[1];
        final boolean[] installed = {false};
        try {
            getInstrumentation().runOnMainSync(() -> {
                previous[0] = LifecycleTestActivity.factory;
                assertNull("Run serially; another fixture owns the debug host", previous[0]);
                LifecycleTestActivity.factory = () -> {
                    Owner owner = new Owner();
                    owners.add(owner);
                    return owner;
                };
                installed[0] = true;
            });
            for (int count : new int[]{1, 10, 30}) measure(count);
        } finally {
            if (installed[0]) {
                try {
                    getInstrumentation().runOnMainSync(() -> {
                        RuntimeException failure = null;
                        for (Owner owner : owners) {
                            try { owner.releaseControls(); } catch (RuntimeException error) {
                                if (failure == null) failure = error; else failure.addSuppressed(error);
                            } finally {
                                if (owner.activity != null && !owner.activity.isDestroyed()) {
                                    owner.activity.finish();
                                }
                            }
                        }
                        if (failure != null) throw failure;
                    });
                    getInstrumentation().waitForIdleSync();
                    for (Owner owner : owners) {
                        assertTrue("Debug host destruction timed out",
                                owner.destroyed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
                    }
                } finally {
                    getInstrumentation().runOnMainSync(() ->
                            LifecycleTestActivity.factory = previous[0]);
                }
            }
        }
    }

    private void measure(int count) throws Throwable {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), LifecycleTestActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        LifecycleTestActivity activity = (LifecycleTestActivity)
                getInstrumentation().startActivitySync(intent);
        final Owner[] selectedOwner = new Owner[1];
        getInstrumentation().runOnMainSync(() -> {
            for (Owner owner : owners) if (owner.activity == activity) selectedOwner[0] = owner;
        });
        Owner owner = selectedOwner[0];
        assertNotNull("Debug host was not attached", owner);
        try {
            long[] baselinePss = sampleMainProcessPss();
            for (int i = 0; i < count; i++) createLocalPage(owner, i);
            getInstrumentation().waitForIdleSync();
            for (int i = 0; i < WARMUP; i++) switchOnce(owner, i % count, null, 0);
            long[] nanos = new long[SAMPLES];
            // One main-loop dispatch per sample. Dispatch/idle waits are outside the timer.
            for (int i = 0; i < SAMPLES; i++) {
                switchOnce(owner, (WARMUP + i) % count, nanos, i);
            }
            long[] loadedPss = sampleMainProcessPss();
            Bundle result = new Bundle();
            result.putString("benchmark", "webview_control_sync_swap_debug_only_v1");
            result.putInt("controls", count);
            result.putString("operation", count == 1 ? "same_selection_noop" : "detach_pause_attach_resume");
            result.putInt("switch_samples", nanos.length);
            result.putInt("warmup_samples", WARMUP);
            result.putString("percentile_method", "nearest_rank_ceil_n_times_percent_over_100");
            result.putDouble("sync_p50_ms", percentile(nanos, 50) / 1000000.0);
            result.putDouble("sync_p95_ms", percentile(nanos, 95) / 1000000.0);
            // am instrument -w renders primitive arrays as object identities; export values.
            result.putString("sync_samples_ns", Arrays.toString(nanos));
            result.putString("baseline_main_process_pss_kib", Arrays.toString(baselinePss));
            result.putString("loaded_main_process_pss_kib", Arrays.toString(loadedPss));
            result.putInt("pss_samples_each", PSS_SAMPLES);
            result.putLong("loaded_main_process_pss_p50_kib", percentile(loadedPss, 50));
            result.putInt("sdk", Build.VERSION.SDK_INT);
            result.putString("abi", Build.SUPPORTED_ABIS[0]);
            result.putBoolean("debuggable", (activity.getApplicationInfo().flags
                    & ApplicationInfo.FLAG_DEBUGGABLE) != 0);
            getInstrumentation().runOnMainSync(() -> {
                PackageInfo provider = WebView.getCurrentWebViewPackage();
                result.putString("webview_provider", provider == null ? "unknown" : provider.packageName);
                result.putString("webview_version", provider == null ? "unknown" : provider.versionName);
                result.putInt("host_width_px", owner.root.getWidth());
                result.putInt("host_height_px", owner.root.getHeight());
                result.putInt("density_dpi", activity.getResources().getDisplayMetrics().densityDpi);
                assertFalse("Host unexpectedly destroyed/recreated", owner.released);
                owner.checkRenderer();
            });
            result.putString("limits", "control_only;sync_not_frame;debug_not_release;"
                    + "main_pss_excludes_renderer;no_natural_pressure;warm_process;"
                    + "default_webview_profile;no_forced_gc;pss_samples_not_independent");
            getInstrumentation().sendStatus(0, result);
        } finally {
            getInstrumentation().runOnMainSync(() -> {
                try { owner.releaseControls(); } finally { activity.finish(); }
            });
            getInstrumentation().waitForIdleSync();
            assertTrue("Debug host did not finish",
                    owner.destroyed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    private void createLocalPage(Owner owner, int index) throws Throwable {
        CountDownLatch loaded = new CountDownLatch(1);
        runTestOnUiThread(() -> {
            WebView web = new WebView(owner.activity);
            owner.controls.add(web); // Own immediately, including failures configuring/loading it.
            WebSettings settings = web.getSettings();
            settings.setJavaScriptEnabled(false);
            settings.setDomStorageEnabled(false);
            settings.setDatabaseEnabled(false);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setBlockNetworkLoads(true);
            settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
            web.setWebViewClient(new WebViewClient() {
                @Override public WebResourceResponse shouldInterceptRequest(
                        WebView view, WebResourceRequest request) {
                    // Defense in depth: synthetic markup has no subresources or links.
                    return new WebResourceResponse("text/plain", "UTF-8",
                            new ByteArrayInputStream(new byte[0]));
                }
                @Override public void onPageFinished(WebView view, String url) { loaded.countDown(); }
                @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                    if (!owner.controls.contains(view)) return false;
                    owner.rendererFailure.compareAndSet(null, new AssertionError(
                            "Owned synthetic renderer exited; crashed=" + detail.didCrash()
                                    + "; no retries or replacement; samples invalid"));
                    loaded.countDown(); // Wake the barrier to fail promptly, never retry.
                    // The affected control remains owned and is destroyed in stage finally.
                    return true;
                }
            });
            owner.select(index);
            web.loadData(syntheticPage(index), "text/html", "UTF-8");
        });
        assertTrue("Synthetic local document did not finish: " + index,
                loaded.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        owner.checkRenderer();
    }

    private void switchOnce(Owner owner, int index, long[] samples, int sample) throws Throwable {
        runTestOnUiThread(() -> {
            long start = SystemClock.elapsedRealtimeNanos();
            owner.select(index);
            long elapsed = SystemClock.elapsedRealtimeNanos() - start;
            if (samples != null) samples[sample] = elapsed;
            // Functional validity only; no environment-dependent latency/memory thresholds.
            assertEquals(1, owner.root.getChildCount());
            assertSame(owner.controls.get(index), owner.root.getChildAt(0));
        });
        getInstrumentation().waitForIdleSync();
    }

    private static long[] sampleMainProcessPss() {
        long[] samples = new long[PSS_SAMPLES];
        for (int i = 0; i < samples.length; i++) {
            Debug.MemoryInfo info = new Debug.MemoryInfo();
            Debug.getMemoryInfo(info); // Calling process only; no renderer/other PID inspection.
            samples[i] = info.getTotalPss();
        }
        return samples;
    }

    private static long percentile(long[] samples, int percent) {
        long[] sorted = samples.clone();
        Arrays.sort(sorted);
        return sorted[(int) Math.ceil(sorted.length * percent / 100.0) - 1];
    }

    private static String syntheticPage(int index) {
        StringBuilder html = new StringBuilder("<!doctype html><meta charset='utf-8'>"
                + "<meta http-equiv='Content-Security-Policy' content=\"default-src 'none'; style-src 'unsafe-inline'\">"
                + "<style>body{font-family:sans-serif}div{padding:8px;border-bottom:1px solid gray}</style>"
                + "<h1>Synthetic control " + index + "</h1>");
        for (int row = 0; row < 100; row++) html.append("<div>Local synthetic row ").append(row).append("</div>");
        return html.toString();
    }
}
