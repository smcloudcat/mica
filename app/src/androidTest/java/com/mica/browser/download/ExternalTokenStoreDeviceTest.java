package com.mica.browser.download;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.SecretKey;

/**
 * Real AndroidKeyStore AES/GCM + AtomicFile, exclusively synthetic, per-test resources.
 * Instrumentation runs under the target UID, so test-APK storage is not writable.
 * Only UUID-named target preferences, a UUID cache child, and a UUID Keystore alias
 * are injected; the production Context overloads are never given a real Context.
 */
@SuppressWarnings("deprecation")
public final class ExternalTokenStoreDeviceTest extends InstrumentationTestCase {
    private interface Scenario { void run(Fixture fixture) throws Exception; }
    private interface Operation { void run() throws Exception; }

    private static final class Fixture {
        final Context context;
        final String id = "external_token_device_" + UUID.randomUUID();
        final String alias = id + "_key";
        final File directory;
        final File file;
        final SharedPreferences prefs;

        Fixture(Context context) {
            this.context = context;
            directory = new File(context.getCacheDir(), id);
            file = new File(directory, "synthetic.enc");
            prefs = context.getSharedPreferences(id, Context.MODE_PRIVATE);
        }

        void save(String value) throws Exception {
            ExternalTokenStore.save(file, prefs, alias, value);
        }

        String load() throws Exception {
            return ExternalTokenStore.load(file, prefs, alias);
        }

        SecretKey key() throws Exception {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            return (SecretKey) store.getKey(alias, null);
        }

        void cleanup() throws Exception {
            try {
                KeyStore store = KeyStore.getInstance("AndroidKeyStore");
                store.load(null);
                // Delete this fixture's unpredictable alias only; never enumerate aliases.
                if (store.containsAlias(alias)) store.deleteEntry(alias);
            } finally {
                try {
                    context.deleteSharedPreferences(id);
                } finally {
                    // Only known files created within this fixture's private directory.
                    for (String suffix : new String[] {"", ".bak", ".new"}) {
                        File owned = new File(file.getPath() + suffix);
                        if (owned.exists() && !owned.delete()) {
                            throw new AssertionError("Cannot delete test token file");
                        }
                    }
                    if (directory.exists() && !directory.delete()) {
                        throw new AssertionError("Cannot delete test token directory");
                    }
                }
            }
        }
    }

    private void isolated(Scenario scenario) throws Exception {
        // Never opens the production preference name, token directory/file, alias or database.
        Fixture fixture = new Fixture(getInstrumentation().getTargetContext());
        try {
            assertTrue("Cannot create isolated test directory", fixture.directory.mkdir());
            scenario.run(fixture);
        } finally {
            fixture.cleanup();
        }
    }

    private static byte[] read(File file) throws Exception {
        try (FileInputStream input = new FileInputStream(file)) {
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toByteArray();
        }
    }

    private static void expectFailure(Operation operation) throws Exception {
        try {
            operation.run();
        } catch (Exception expected) {
            return;
        }
        fail("Expected fail-closed storage exception");
    }

    public void testRealKeyEncryptedPersistenceAndReopen() throws Exception {
        isolated(f -> {
            assertEquals("", f.load());
            assertFalse(f.file.exists());
            assertNull(f.key());
            String token = "synthetic-token-中文-" + UUID.randomUUID();
            f.save("  " + token + "  ");
            byte[] first = read(f.file);
            assertEquals(1, first[0]);
            assertFalse(new String(first, StandardCharsets.UTF_8).contains(token));
            assertTrue("Must use a real AndroidKeyStore key",
                    f.key().getClass().getName().contains("AndroidKeyStore"));
            assertNull("Keystore key must not be exportable", f.key().getEncoded());
            assertEquals(token, ExternalTokenStore.decode(f.key(), first));
            assertEquals(token, f.load()); // creates a fresh AndroidBackend and reads disk again
            f.save(token);
            assertFalse("GCM nonce must be randomized", Arrays.equals(first, read(f.file)));
            assertEquals(token, f.load());
            assertFalse(new File(f.file.getPath() + ".new").exists());
            assertFalse(new File(f.file.getPath() + ".bak").exists());
        });
    }

    public void testPlaintextMigrationVerifiedAndCleaned() throws Exception {
        isolated(f -> {
            assertTrue(f.prefs.edit().putString("extdl_token", "  synthetic-legacy  ").commit());
            assertEquals("synthetic-legacy", f.load());
            assertFalse(f.prefs.contains("extdl_token"));
            assertTrue(f.file.isFile());
            assertEquals("synthetic-legacy", ExternalTokenStore.decode(f.key(), read(f.file)));
            assertEquals("synthetic-legacy", f.load());
        });
    }

    public void testTamperingFailsClosedWithoutReplacingOrCleaningLegacy() throws Exception {
        isolated(f -> {
            f.save("synthetic-original");
            byte[] tampered = read(f.file);
            tampered[tampered.length - 1] ^= 1;
            try (FileOutputStream output = new FileOutputStream(f.file)) {
                output.write(tampered);
                output.getFD().sync();
            }
            assertTrue(f.prefs.edit().putString("extdl_token", "synthetic-original").commit());
            expectFailure(f::load);
            expectFailure(() -> f.save("replacement-must-not-win"));
            assertArrayEqualsBytes(tampered, read(f.file));
            assertEquals("synthetic-original", f.prefs.getString("extdl_token", null));
        });
    }

    public void testMissingRealKeyCannotOverwriteCiphertext() throws Exception {
        isolated(f -> {
            f.save("synthetic-original");
            byte[] original = read(f.file);
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            store.deleteEntry(f.alias);
            expectFailure(f::load);
            expectFailure(() -> f.save(""));
            assertArrayEqualsBytes(original, read(f.file));
            assertNull(f.key());
        });
    }

    public void testConcurrentRealBackendCallsRemainReadableAndSerialized() throws Exception {
        isolated(f -> {
            ExecutorService workers = Executors.newFixedThreadPool(4);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>();
            try {
                for (int i = 0; i < 12; i++) {
                    final String value = "synthetic-concurrent-" + i;
                    futures.add(workers.submit(() -> {
                        if (!start.await(10, TimeUnit.SECONDS)) throw new AssertionError("Start timeout");
                        f.save(value);
                        assertTrue(f.load().startsWith("synthetic-concurrent-"));
                        return null;
                    }));
                }
                start.countDown();
                for (Future<?> future : futures) future.get(30, TimeUnit.SECONDS);
                assertTrue(f.load().startsWith("synthetic-concurrent-"));
                assertEquals(f.load(), ExternalTokenStore.decode(f.key(), read(f.file)));
                // A final serial write/read must still work after all concurrent operations.
                f.save("synthetic-final");
                assertEquals("synthetic-final", f.load());
            } finally {
                start.countDown();
                workers.shutdownNow();
                assertTrue("Workers must stop before cleanup", workers.awaitTermination(30, TimeUnit.SECONDS));
            }
        });
    }

    public void testMainThreadRejectsBeforeContextDiskOrVaultLock() throws Exception {
        isolated(f -> {
            AtomicReference<Throwable> failure = new AtomicReference<>();
            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            ExecutorService holder = Executors.newSingleThreadExecutor();
            Future<?> held = holder.submit(() -> {
                synchronized (ExternalTokenStore.class) {
                    locked.countDown();
                    // Bounded hold avoids deadlocking instrumentation if the guard regresses.
                    release.await(5, TimeUnit.SECONDS);
                }
                return null;
            });
            try {
                assertTrue(locked.await(10, TimeUnit.SECONDS));
                getInstrumentation().runOnMainSync(() -> {
                    try {
                        long before = SystemClock.uptimeMillis();
                        expectMainRejection(() -> ExternalTokenStore.load((Context) null));
                        expectMainRejection(() -> ExternalTokenStore.save((Context) null, "synthetic"));
                        expectMainRejection(f::load);
                        expectMainRejection(() -> f.save("synthetic"));
                        assertTrue("Main rejection must be fast", SystemClock.uptimeMillis() - before < 1000);
                    } catch (Throwable error) {
                        failure.set(error);
                    }
                });
            } finally {
                release.countDown();
                holder.shutdown();
                assertTrue(holder.awaitTermination(10, TimeUnit.SECONDS));
                held.get(1, TimeUnit.SECONDS);
            }
            if (failure.get() != null) throw new AssertionError("Main-thread guard failed", failure.get());
            assertFalse(f.file.exists());
            assertNull(f.key());
            assertTrue(f.prefs.getAll().isEmpty());
        });
    }

    private static void expectMainRejection(Operation operation) throws Exception {
        try {
            operation.run();
        } catch (IllegalStateException expected) {
            assertEquals("Token storage requires a worker thread", expected.getMessage());
            return;
        }
        fail("Expected main-thread rejection");
    }

    private static void assertArrayEqualsBytes(byte[] expected, byte[] actual) {
        assertTrue("Ciphertext must remain byte-for-byte unchanged", Arrays.equals(expected, actual));
    }
}
