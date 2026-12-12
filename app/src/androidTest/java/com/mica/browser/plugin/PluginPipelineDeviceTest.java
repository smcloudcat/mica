package com.mica.browser.plugin;

import android.content.Context;
import android.os.Looper;
import android.test.InstrumentationTestCase;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Real WebView, synthetic pipeline source and UUID-owned resource directory only.
 * Never calls PluginStore, production seed/list, Prefs, BrowserFactory or MainActivity.
 * The instrumentation runner still starts the normal target Application: this is NOT
 * a claim that MicaApp startup is side-effect free. No whole-application StrictMode.
 */
@SuppressWarnings("deprecation")
public final class PluginPipelineDeviceTest extends InstrumentationTestCase {
    private static final String URL = "https://pipeline.invalid/local";
    private static final long TIMEOUT = 10;

    public void testColdSeedQueuesStartAndFinishAndReadsResourcesOnlyOnWorker() throws Exception {
        try (Fixture f = new Fixture()) {
            f.install(f.delivery);
            f.request(true);
            await(f.seedEntered, "seed did not start");
            // This main-thread request and sentinel must complete while the worker is blocked.
            f.request(false);
            CountDownLatch responsive = new CountDownLatch(1);
            getInstrumentation().runOnMainSync(responsive::countDown);
            await(responsive, "main blocked behind cold seeding");
            assertEquals(0, f.reads.get());
            assertEquals(0, f.web.evaluations.get());
            assertEquals(0, f.tokenCount());
            f.seedRelease.countDown();
            f.workerIdle();
            assertEquals(2, f.delivery.size());
            assertEquals(1, f.seeds.get());
            assertEquals(1, f.reads.get());
            assertSame(f.seedThread.get(), f.sourceThread.get());
            assertFalse(f.sourceThread.get() == Looper.getMainLooper().getThread());
            f.drainDelivery();
            assertEquals(2, f.web.evaluations.get());
            assertEquals("1:1", f.marker());
            assertEquals(2, f.tokenCount());
            assertNull(f.failure.get());
            assertEquals(0, f.web.offMainEvaluations.get());
        }
    }

    public void testSameUrlNavigationRejectsOldQueuedResultWithoutIssuingToken() throws Exception {
        try (Fixture f = new Fixture()) {
            f.seedRelease.countDown();
            f.install(f.delivery);
            f.request(false);
            f.workerIdle();
            assertEquals(1, f.delivery.size());
            getInstrumentation().runOnMainSync(() -> PluginBridge.navigated(f.web, URL));
            f.drainDelivery();
            assertEquals(0, f.web.evaluations.get());
            assertEquals(0, f.tokenCount());
            assertEquals("0:0", f.marker());
            // Positive control: the new document can use the exact same cached snapshot.
            f.request(false);
            f.workerIdle();
            f.drainDelivery();
            assertEquals(1, f.web.evaluations.get());
            assertEquals("0:1", f.marker());
            assertEquals(1, f.tokenCount());
        }
    }

    public void testReplacementBridgeWithSameGenerationRejectsOldQueuedResult() throws Exception {
        try (Fixture f = new Fixture()) {
            f.seedRelease.countDown();
            f.install(f.delivery);
            f.request(false);
            f.workerIdle();
            long oldDocument = f.bridge.document(URL);
            getInstrumentation().runOnMainSync(() -> {
                PluginBridge replacement = new PluginBridge(null);
                replacement.attach(f.web);
                PluginBridge.navigated(f.web, URL);
                f.bridge = replacement;
            });
            assertEquals("fixture must reproduce colliding bridge-local generations",
                    oldDocument, f.bridge.document(URL));
            f.drainDelivery();
            assertEquals(0, f.web.evaluations.get());
            assertEquals(0, f.tokenCount());
            assertEquals("0:0", f.marker());
            f.request(false);
            f.workerIdle();
            f.drainDelivery();
            assertEquals("0:1", f.marker());
        }
    }

    public void testRevokeWhileSeedBlockedRejectsLateSnapshot() throws Exception {
        try (Fixture f = new Fixture()) {
            f.install(f.delivery);
            f.request(false);
            await(f.seedEntered, "seed did not start");
            getInstrumentation().runOnMainSync(() -> PluginBridge.revoke(f.web));
            f.seedRelease.countDown();
            f.workerIdle();
            f.drainDelivery();
            assertEquals(0, f.web.evaluations.get());
            assertEquals(0, f.tokenCount());
            assertEquals("0:0", f.marker());
            assertNull(f.failure.get());
        }
    }

    public void testInvalidationRejectsAlreadyQueuedMainDeliveryAndReloadsSource() throws Exception {
        try (Fixture f = new Fixture()) {
            f.seedRelease.countDown();
            f.install(f.delivery);
            f.request(false);
            f.workerIdle();
            assertEquals(1, f.delivery.size());
            getInstrumentation().runOnMainSync(PluginEngine::clearCache);
            assertNull(f.pipeline.current());
            f.drainDelivery();
            assertEquals(0, f.web.evaluations.get());
            assertEquals(0, f.tokenCount());
            assertEquals("0:0", f.marker());
            f.request(false);
            f.workerIdle();
            f.drainDelivery();
            assertEquals(2, f.reads.get());
            assertEquals(1, f.seeds.get());
            assertEquals("0:1", f.marker());
            assertNull(f.failure.get());
        }
    }

    public void testDeliveryConsumerDoesNotHoldPipelineMonitor() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ExecutorService invalidator = Executors.newSingleThreadExecutor();
        QueuedExecutor delivery = new QueuedExecutor();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<PluginSnapshotPipeline<String>> reference = new AtomicReference<>();
        AtomicInteger delivered = new AtomicInteger();
        PluginSnapshotPipeline<String> pipeline = new PluginSnapshotPipeline<>(
                worker, delivery, () -> { }, () -> "synthetic", failure::set);
        reference.set(pipeline);
        try {
            getInstrumentation().runOnMainSync(() -> pipeline.request(value -> {
                try {
                    invalidator.submit(() -> reference.get().invalidate()).get(2, TimeUnit.SECONDS);
                    delivered.incrementAndGet();
                } catch (Exception error) {
                    failure.set(error);
                }
            }));
            worker.submit(() -> { }).get(TIMEOUT, TimeUnit.SECONDS);
            getInstrumentation().runOnMainSync(() -> {
                Runnable task = delivery.tasks.poll();
                assertNotNull(task);
                task.run();
            });
            assertNull("consumer must not hold monitor blocking concurrent invalidation", failure.get());
            assertEquals(1, delivered.get());
            assertNull(pipeline.current());
        } finally {
            worker.shutdownNow();
            invalidator.shutdownNow();
            try {
                assertTrue(worker.awaitTermination(TIMEOUT, TimeUnit.SECONDS));
                assertTrue(invalidator.awaitTermination(TIMEOUT, TimeUnit.SECONDS));
            } finally { delivery.tasks.clear(); }
        }
    }

    public void testRejectedMainDeliveryNeverFallsBackToWorkerEvaluate() throws Exception {
        try (Fixture f = new Fixture()) {
            f.seedRelease.countDown();
            f.install(task -> { throw new RejectedExecutionException("synthetic main rejection"); });
            f.request(false);
            f.workerIdle();
            assertTrue(f.failure.get() instanceof RejectedExecutionException);
            assertEquals(1, f.reads.get());
            assertEquals(0, f.web.evaluations.get());
            assertEquals(0, f.web.offMainEvaluations.get());
            assertEquals(0, f.tokenCount());
            assertEquals("0:0", f.marker());
        }
    }

    private final class Fixture implements AutoCloseable {
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        final QueuedExecutor delivery = new QueuedExecutor();
        final CountDownLatch seedEntered = new CountDownLatch(1);
        final CountDownLatch seedRelease = new CountDownLatch(1);
        final AtomicInteger seeds = new AtomicInteger();
        final AtomicInteger reads = new AtomicInteger();
        final AtomicReference<Thread> seedThread = new AtomicReference<>();
        final AtomicReference<Thread> sourceThread = new AtomicReference<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final File resources;
        RecordingWebView web;
        PluginBridge bridge;
        PluginSnapshotPipeline<PluginSnapshot> pipeline;
        Object previous;
        boolean installed;

        Fixture() throws Exception {
            resources = new File(getInstrumentation().getTargetContext().getCacheDir(),
                    "plugin-pipeline-" + UUID.randomUUID());
            assertTrue(resources.mkdir());
            try {
                write(new File(resources, "main.js"),
                        "window.__pipelineEnd=(window.__pipelineEnd||0)+1;");
                write(new File(resources, "style.css"), "html{--pipeline-test:1;}");
                CountDownLatch loaded = new CountDownLatch(1);
                getInstrumentation().runOnMainSync(() -> {
                    web = new RecordingWebView(getInstrumentation().getTargetContext());
                    web.getSettings().setJavaScriptEnabled(true);
                    web.getSettings().setBlockNetworkLoads(true);
                    web.getSettings().setAllowFileAccess(false);
                    web.getSettings().setAllowContentAccess(false);
                    bridge = new PluginBridge(null);
                    bridge.attach(web);
                    web.setWebViewClient(new WebViewClient() {
                        @Override public void onPageFinished(WebView view, String url) {
                            if (URL.equals(url)) loaded.countDown();
                        }
                    });
                    web.loadDataWithBaseURL(URL, "<!doctype html><html><head></head>"
                            + "<body>isolated pipeline test</body></html>", "text/html", "UTF-8", URL);
                });
                await(loaded, "local HTML did not load");
                getInstrumentation().runOnMainSync(() -> {
                    assertEquals("local HTML must expose the exact native URL used by Engine", URL, web.getUrl());
                    PluginBridge.navigated(web, URL);
                    assertSame("fixture bridge must remain registered", bridge, PluginBridge.of(web));
                    assertTrue("fixture needs an active document", bridge.document(URL) >= 0);
                });
                assertEquals("local HTML must expose the exact renderer location used by Engine",
                        URL, javascript("String(location.href)"));
            } catch (Exception | Error failure) {
                close();
                throw failure;
            }
        }

        void install(Executor main) throws Exception {
            pipeline = new PluginSnapshotPipeline<>(worker, main, () -> {
                seedThread.set(Thread.currentThread());
                seeds.incrementAndGet();
                seedEntered.countDown();
                try {
                    if (!seedRelease.await(TIMEOUT, TimeUnit.SECONDS))
                        throw new IllegalStateException("seed release timeout");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }, () -> {
                sourceThread.set(Thread.currentThread());
                if (Looper.myLooper() == Looper.getMainLooper())
                    throw new IllegalStateException("resource source ran on main");
                // Actual bounded resource IO, but never production store/list/preferences.
                String code = PluginResource.read(resources, "main.js");
                String css = PluginResource.read(resources, "style.css");
                reads.incrementAndGet();
                List<PluginSnapshot.Entry> entries = new ArrayList<>();
                PluginManifest start = manifest("pipeline-start", "start");
                entries.add(new PluginSnapshot.Entry(start, "",
                        "window.__pipelineStart=(window.__pipelineStart||0)+1;"));
                entries.add(new PluginSnapshot.Entry(manifest("pipeline-end", "end"), css, code));
                Constructor<PluginSnapshot> constructor =
                        PluginSnapshot.class.getDeclaredConstructor(List.class);
                constructor.setAccessible(true);
                return constructor.newInstance(entries);
            }, failure::set);
            Field slot = field(PluginEngine.class, "pipeline");
            getInstrumentation().runOnMainSync(() -> {
                try {
                    synchronized (PluginEngine.class) {
                        previous = slot.get(null);
                        slot.set(null, pipeline);
                        installed = true;
                    }
                } catch (IllegalAccessException error) { throw new AssertionError(error); }
            });
        }

        void request(boolean start) {
            getInstrumentation().runOnMainSync(() -> {
                if (start) PluginEngine.onPageStarted(web.getContext(), web, URL);
                else PluginEngine.onPageFinished(web.getContext(), web, URL);
            });
        }

        void workerIdle() throws Exception {
            worker.submit(() -> { }).get(TIMEOUT, TimeUnit.SECONDS);
        }

        void drainDelivery() {
            getInstrumentation().runOnMainSync(() -> {
                assertNull("fake source failed before delivery", failure.get());
                assertEquals("fixture native URL changed before delivery", URL, web.getUrl());
                if (pipeline.current() != null) {
                    assertTrue("published snapshot must be current", pipeline.isCurrent(pipeline.current()));
                    assertEquals(2, pipeline.current().entries.size());
                    assertTrue("synthetic start entry must match", pipeline.current().entries.get(0).matches(URL));
                    assertTrue("synthetic end entry must match", pipeline.current().entries.get(1).matches(URL));
                }
                Runnable task;
                while ((task = delivery.tasks.poll()) != null) task.run();
            });
        }

        int tokenCount() throws Exception {
            Object tokens = field(PluginBridge.class, "tokens").get(bridge);
            synchronized (tokens) {
                return ((Map<?, ?>) field(PluginDocumentTokens.class, "tokens").get(tokens)).size();
            }
        }

        String marker() throws Exception {
            return javascript("String(window.__pipelineStart||0)+':'+String(window.__pipelineEnd||0)");
        }

        String javascript(String script) throws Exception {
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<String> value = new AtomicReference<>();
            getInstrumentation().runOnMainSync(() -> web.query(script, result -> {
                        value.set(result);
                        done.countDown();
                    }));
            await(done, "WebView evaluate callback missing");
            String json = value.get();
            return json == null ? null : json.replace("\"", "");
        }

        @Override public void close() throws Exception {
            seedRelease.countDown();
            worker.shutdownNow();
            try {
                assertTrue("test worker did not stop", worker.awaitTermination(TIMEOUT, TimeUnit.SECONDS));
            } finally {
                cleanupMainAndFiles();
            }
        }

        private void cleanupMainAndFiles() throws Exception {
            try {
                getInstrumentation().runOnMainSync(() -> {
                    try {
                        // Worker is stopped; reject all remaining test-owned queued consumers
                        // before restoring the process pipeline for the next fixture.
                        delivery.tasks.clear();
                        if (installed) {
                            synchronized (PluginEngine.class) {
                                field(PluginEngine.class, "pipeline").set(null, previous);
                            }
                        }
                    } catch (Exception error) { throw new AssertionError(error); }
                    finally {
                        if (web != null) {
                            PluginBridge.revoke(web);
                            web.stopLoading();
                            web.destroy();
                        }
                    }
                });
            } finally {
                delete(resources);
            }
        }
    }

    private static final class QueuedExecutor implements Executor {
        final LinkedBlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
        @Override public void execute(Runnable task) { tasks.add(task); }
        int size() { return tasks.size(); }
    }

    private static final class RecordingWebView extends WebView {
        final AtomicInteger evaluations = new AtomicInteger();
        final AtomicInteger offMainEvaluations = new AtomicInteger();
        RecordingWebView(Context context) { super(context); }
        @Override public void evaluateJavascript(String script, ValueCallback<String> callback) {
            evaluations.incrementAndGet();
            if (Looper.myLooper() != Looper.getMainLooper()) {
                offMainEvaluations.incrementAndGet();
                return;
            }
            super.evaluateJavascript(script, callback);
        }
        void query(String script, ValueCallback<String> callback) {
            super.evaluateJavascript(script, callback);
        }
    }

    private static PluginManifest manifest(String id, String at) {
        PluginManifest manifest = new PluginManifest();
        manifest.id = id;
        manifest.name = id;
        manifest.runAt = at;
        manifest.matches.add(URL);
        manifest.permissions = new ArrayList<>();
        return manifest;
    }

    private static Field field(Class<?> owner, String name) throws Exception {
        Field value = owner.getDeclaredField(name);
        value.setAccessible(true);
        return value;
    }

    private static void await(CountDownLatch latch, String message) throws InterruptedException {
        assertTrue(message, latch.await(TIMEOUT, TimeUnit.SECONDS));
    }

    private static void write(File file, String value) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(value.getBytes("UTF-8"));
        }
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        assertTrue("Cannot delete test-owned resource: " + file, !file.exists() || file.delete());
    }
}
