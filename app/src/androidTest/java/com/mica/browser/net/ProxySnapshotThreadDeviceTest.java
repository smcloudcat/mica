package com.mica.browser.net;

import android.content.Context;
import android.content.ContextWrapper;
import android.os.Handler;
import android.os.Looper;
import android.os.StrictMode;
import android.test.InstrumentationTestCase;

import com.mica.browser.proxy.ProxyEntry;
import com.mica.browser.proxy.ProxyStore;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Device coverage of the production owner + checked snapshot path, NOT Activity startup.
 * Delivery is an observation-only fake: never restores a proxy, starts a core/VPN, invokes
 * ProxyCoordinator/ProxyManager, or reads the application's real proxy configuration.
 */
@SuppressWarnings("deprecation")
public final class ProxySnapshotThreadDeviceTest extends InstrumentationTestCase {
    private static final long TIMEOUT_SECONDS = 10;
    private static final String SELECTED = "http|example.invalid|8080|fixture";
    private static final String CONFIG = "{\"selected\":\"" + SELECTED + "\","
            + "\"entries\":[{\"name\":\"fixture\",\"type\":\"http\","
            + "\"server\":\"example.invalid\",\"port\":8080,\"subName\":\"fixture-sub\"}],"
            + "\"subs\":[{\"id\":\"fixture-id\",\"name\":\"fixture-sub\","
            + "\"url\":\"https://example.invalid/sub\",\"ts\":42,\"count\":1}]}";

    private static final class Fixture implements AutoCloseable {
        final File directory;
        final File config;
        final Context context;

        Fixture(Context target) throws IOException {
            directory = new File(target.getCacheDir(), "proxy-thread-" + UUID.randomUUID());
            if (!directory.mkdir()) throw new IOException("Cannot create isolated fixture");
            config = new File(directory, "mica_proxies.json");
            context = new ContextWrapper(target) {
                @Override public File getFilesDir() { return directory; }
            };
            write(CONFIG);
        }

        void write(String value) throws IOException {
            Files.write(config.toPath(), value.getBytes(StandardCharsets.UTF_8));
        }

        @Override public void close() throws IOException {
            Files.deleteIfExists(config.toPath());
            Files.delete(directory.toPath());
        }
    }

    private static final class Observation implements ProxyStartupOwner.Delivery<ProxyStore.StartupSnapshot> {
        final AtomicInteger restores = new AtomicInteger();
        final AtomicInteger updates = new AtomicInteger();
        final AtomicInteger failures = new AtomicInteger();
        final AtomicReference<Thread> readThread = new AtomicReference<>();
        final AtomicReference<Thread> restoreThread = new AtomicReference<>();
        final AtomicReference<Thread> updateThread = new AtomicReference<>();
        final AtomicReference<Thread> failureThread = new AtomicReference<>();
        final AtomicReference<RuntimeException> failure = new AtomicReference<>();
        final AtomicReference<ProxyStore.StartupSnapshot> restored = new AtomicReference<>();
        final AtomicReference<ProxyStore.StartupSnapshot> updated = new AtomicReference<>();
        final AtomicReference<String> deliveredSelected = new AtomicReference<>();
        final AtomicReference<List<ProxyEntry>> deliveredEntries = new AtomicReference<>();
        final AtomicReference<List<ProxyStore.Sub>> deliveredSubs = new AtomicReference<>();
        final AtomicInteger reads = new AtomicInteger();
        final CountDownLatch completed = new CountDownLatch(1);

        @Override public void restore(ProxyStore.StartupSnapshot value) {
            restoreThread.set(Thread.currentThread());
            restored.set(value);
            deliveredSelected.set(value.selectedId());
            deliveredEntries.set(value.entries());
            deliveredSubs.set(value.subs());
            restores.incrementAndGet();
        }

        @Override public void update(ProxyStore.StartupSnapshot value) {
            updateThread.set(Thread.currentThread());
            updated.set(value);
            updates.incrementAndGet();
            completed.countDown();
        }

        void failed(RuntimeException value) {
            failureThread.set(Thread.currentThread());
            failure.set(value);
            failures.incrementAndGet();
            completed.countDown();
        }

        ProxyStore.StartupSnapshot read(Fixture fixture) {
            reads.incrementAndGet();
            readThread.set(Thread.currentThread());
            try {
                return ProxyStore.startupSnapshotChecked(fixture.context);
            } catch (IOException failure) {
                // The same checked-to-runtime adapter used by the production owner caller.
                throw new UncheckedIOException(failure);
            }
        }
    }

    /** Set/restore the actual main thread's policy, never the instrumentation thread's. */
    private final class MainDiskGuard implements AutoCloseable {
        final AtomicInteger violations = new AtomicInteger();
        private StrictMode.ThreadPolicy previous;
        private final StrictMode.ThreadPolicy measured = new StrictMode.ThreadPolicy.Builder()
                .detectDiskReads().detectDiskWrites()
                .penaltyListener(Runnable::run, violation -> violations.incrementAndGet()).build();

        void install() {
            onMain(() -> {
                previous = StrictMode.getThreadPolicy();
                StrictMode.setThreadPolicy(measured);
            });
        }

        @Override public void close() {
            onMain(() -> StrictMode.setThreadPolicy(previous));
        }
    }

    private void onMain(Runnable action) {
        getInstrumentation().runOnMainSync(action);
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue("Timed out waiting for asynchronous owner work",
                latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    private ProxyStartupOwner<ProxyStore.StartupSnapshot> owner(ExecutorService worker,
            Handler main, Observation result, CountDownLatch posted) {
        AtomicReference<ProxyStartupOwner<ProxyStore.StartupSnapshot>> reference = new AtomicReference<>();
        onMain(() -> reference.set(new ProxyStartupOwner<>(worker, task -> {
            if (!main.post(task)) throw new RejectedExecutionException("Main handler rejected delivery");
            if (posted != null) posted.countDown();
        }, result, result::failed)));
        return reference.get();
    }

    /** Warm class loading, JSON/model parsing, worker creation and Handler delivery before policy. */
    private void warm(Fixture fixture, ExecutorService worker, Handler main) throws Exception {
        Observation result = new Observation();
        ProxyStartupOwner<ProxyStore.StartupSnapshot> owner = owner(worker, main, result, null);
        try {
            onMain(() -> owner.request(() -> result.read(fixture)));
            await(result.completed);
            assertNull(result.failure.get());
            assertSnapshot(result.restored.get());
            // Also warm in-memory snapshot access on main (it must not consult disk).
            onMain(() -> {
                result.restored.get().selectedId();
                result.restored.get().entries();
                result.restored.get().subs();
            });
            getInstrumentation().waitForIdleSync();
        } finally {
            onMain(owner::dispose);
        }
    }

    private static void assertSnapshot(ProxyStore.StartupSnapshot snapshot) {
        assertNotNull(snapshot);
        assertEquals(SELECTED, snapshot.selectedId());
        List<ProxyEntry> entries = snapshot.entries();
        List<ProxyStore.Sub> subs = snapshot.subs();
        assertEquals(1, entries.size());
        assertEquals(1, subs.size());
        ProxyEntry entry = entries.get(0);
        ProxyStore.Sub sub = subs.get(0);
        assertEquals(snapshot.selectedId(), entry.id());
        assertEquals("fixture", entry.name);
        assertEquals("http", entry.type);
        assertEquals("example.invalid", entry.server);
        assertEquals(8080, entry.port);
        assertEquals("fixture-id", sub.id);
        assertEquals("fixture-sub", sub.name);
        assertEquals(sub.name, entry.subName);
        assertEquals("https://example.invalid/sub", sub.url);
        assertEquals(42L, sub.ts);
        assertEquals(entries.size(), sub.count);
    }

    public void testNonEmptySnapshotReadsOffMainAndDeliversOnMainWithoutMainDiskIo() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        Handler main = new Handler(Looper.getMainLooper());
        try (Fixture fixture = new Fixture(getInstrumentation().getTargetContext())) {
            warm(fixture, worker, main);
            Observation result = new Observation();
            ProxyStartupOwner<ProxyStore.StartupSnapshot> owner = owner(worker, main, result, null);
            MainDiskGuard guard = new MainDiskGuard();
            try {
                guard.install();
                onMain(() -> {
                    assertTrue(owner.request(() -> result.read(fixture)));
                    assertFalse(owner.request(() -> result.read(fixture)));
                });
                await(result.completed);
                getInstrumentation().waitForIdleSync();
            } finally {
                guard.close();
                onMain(owner::dispose);
            }
            assertEquals(0, guard.violations.get());
            assertEquals(1, result.reads.get());
            assertNotSame(Looper.getMainLooper().getThread(), result.readThread.get());
            assertSame(Looper.getMainLooper().getThread(), result.restoreThread.get());
            assertSame(Looper.getMainLooper().getThread(), result.updateThread.get());
            assertEquals(1, result.restores.get());
            assertEquals(1, result.updates.get());
            assertEquals(0, result.failures.get());
            assertSame(result.restored.get(), result.updated.get());
            assertEquals(SELECTED, result.deliveredSelected.get());
            assertEquals(1, result.deliveredEntries.get().size());
            assertEquals(1, result.deliveredSubs.get().size());
            assertEquals(result.deliveredSelected.get(), result.deliveredEntries.get().get(0).id());
            assertEquals(result.deliveredSubs.get().get(0).name,
                    result.deliveredEntries.get().get(0).subName);
            // Delete the isolated disk generation: all three getters must remain consistent.
            Files.delete(fixture.config.toPath());
            assertSnapshot(result.restored.get());
        } finally {
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    public void testCorruptConfigurationFailsRatherThanDeliveringEmptySnapshot() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        Handler main = new Handler(Looper.getMainLooper());
        try (Fixture fixture = new Fixture(getInstrumentation().getTargetContext())) {
            warm(fixture, worker, main);
            fixture.write("{ not valid JSON");
            Observation result = new Observation();
            ProxyStartupOwner<ProxyStore.StartupSnapshot> owner = owner(worker, main, result, null);
            try {
                onMain(() -> assertTrue(owner.request(() -> result.read(fixture))));
                await(result.completed);
                worker.submit(() -> {}).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                getInstrumentation().waitForIdleSync();
                assertEquals(1, result.reads.get());
                assertEquals(1, result.failures.get());
                assertTrue(result.failure.get() instanceof UncheckedIOException);
                assertTrue(result.failure.get().getCause() instanceof IOException);
                assertNotSame(Looper.getMainLooper().getThread(), result.failureThread.get());
                assertSame(result.readThread.get(), result.failureThread.get());
                assertEquals(0, result.restores.get());
                assertEquals(0, result.updates.get());
                assertNull(result.restored.get());
                assertNull(result.updated.get());
            } finally {
                onMain(owner::dispose);
            }
        } finally {
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }

    public void testDisposedOwnerDropsSnapshotAlreadyReadByBackgroundWorker() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        Handler main = new Handler(Looper.getMainLooper());
        CountDownLatch release = new CountDownLatch(1);
        try (Fixture fixture = new Fixture(getInstrumentation().getTargetContext())) {
            warm(fixture, worker, main);
            Observation result = new Observation();
            CountDownLatch read = new CountDownLatch(1);
            CountDownLatch posted = new CountDownLatch(1);
            ProxyStartupOwner<ProxyStore.StartupSnapshot> owner = owner(worker, main, result, posted);
            try {
                onMain(() -> assertTrue(owner.request(() -> {
                    ProxyStore.StartupSnapshot snapshot = result.read(fixture);
                    read.countDown();
                    try {
                        if (!release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
                            throw new IllegalStateException("Test did not release snapshot");
                    } catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(failure);
                    }
                    return snapshot;
                })));
                await(read);
                onMain(owner::dispose);
                release.countDown();
                await(posted); // Even after disposal, the real Handler receives the late result.
                worker.submit(() -> {}).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                getInstrumentation().waitForIdleSync();
                assertEquals(1, result.reads.get());
                assertNotSame(Looper.getMainLooper().getThread(), result.readThread.get());
                assertEquals(0, result.restores.get());
                assertEquals(0, result.updates.get());
                assertEquals(0, result.failures.get());
                assertNull(result.restored.get());
                assertNull(result.updated.get());
            } finally {
                release.countDown();
                onMain(owner::dispose);
            }
        } finally {
            release.countDown();
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
    }
}
