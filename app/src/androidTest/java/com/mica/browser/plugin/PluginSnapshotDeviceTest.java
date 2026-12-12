package com.mica.browser.plugin;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.os.Looper;
import android.test.InstrumentationTestCase;

import com.mica.browser.data.Prefs;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Real snapshot loader on UUID files, no seeding, user files or user preferences.
 * Prefs' process singleton is temporarily replaced by a read-defaults-only fake and
 * restored in finally. Normal target Application startup is outside this isolation.
 */
@SuppressWarnings("deprecation")
public final class PluginSnapshotDeviceTest extends InstrumentationTestCase {
    public void testEntryFreezesManifestMatchesPermissionsAndRunAt() throws Exception {
        PluginManifest source = new PluginManifest();
        source.id = "immutable";
        source.name = "original";
        source.runAt = "start";
        source.matches.add("https://snapshot.invalid/*");
        source.permissions = new ArrayList<>(Arrays.asList(PluginPermissions.STORE));
        PluginSnapshot.Entry entry = new PluginSnapshot.Entry(source, "html{}", "void 0;");
        String shim = entry.shim;
        assertTrue(shim.contains("n.storeFor(t,k,v)"));
        source.id = "changed";
        source.name = "changed";
        source.runAt = "end";
        source.matches.clear();
        source.matches.add("https://elsewhere.invalid/*");
        source.permissions.clear();
        source.userscript = true;
        assertEquals("immutable", entry.id);
        assertEquals("original", entry.name);
        assertTrue(entry.atStart);
        assertTrue(entry.matches("https://snapshot.invalid/page"));
        assertFalse(entry.matches("https://elsewhere.invalid/page"));
        assertEquals(shim, entry.shim);
        assertTrue(entry.shim.contains("n.storeFor(t,k,v)"));
        assertEquals("html{}", entry.css);
        assertEquals("void 0;", entry.code);
    }

    public void testRealLoaderAcceptsNestedResourcesAndSkipsOnlyUnsafePlugin() throws Exception {
        try (FilesFixture f = new FilesFixture()) {
            File good = f.plugin("good", "assets/nested/main.js", "assets/nested/style.css");
            File nested = new File(good, "assets/nested");
            assertTrue(nested.mkdirs());
            write(new File(nested, "main.js"), "window.synthetic=1;");
            write(new File(nested, "style.css"), "body{color:rgb(1,2,3);}");
            f.plugin("bad", "../synthetic-secret.js", "");
            write(new File(f.root, "synthetic-secret.js"), "must-not-escape");
            PluginSnapshot snapshot = f.load();
            assertEquals(1, snapshot.entries.size());
            assertEquals("good", snapshot.entries.get(0).id);
            assertEquals("window.synthetic=1;", snapshot.entries.get(0).code);
            assertEquals("body{color:rgb(1,2,3);}", snapshot.entries.get(0).css);
            // The published immutable value must not observe later edits on disk.
            write(new File(nested, "main.js"), "changed-after-snapshot");
            assertEquals("window.synthetic=1;", snapshot.entries.get(0).code);
            try {
                snapshot.entries.clear();
                fail("snapshot entries must be immutable");
            } catch (UnsupportedOperationException expected) { }
        }
    }

    public void testRealLoaderAllows128ButRejects129PluginDirectories() throws Exception {
        try (FilesFixture f = new FilesFixture()) {
            for (int i = 0; i < PluginSnapshot.MAX_PLUGINS; i++)
                f.plugin("bounded-" + i, "", "");
            assertEquals(128, f.load().entries.size());
            f.plugin("one-too-many", "", "");
            try {
                f.load();
                fail("129 directories must fail closed instead of publishing a partial snapshot");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("128"));
            }
        }
    }

    public void testRealLoaderRejectsAggregateTextAboveEightMiB() throws Exception {
        try (FilesFixture f = new FilesFixture()) {
            assertEquals(8L * 1024 * 1024, PluginSnapshot.MAX_TEXT_BYTES);
            File first = f.plugin("large-a", "main.js", "style.css");
            writeMegabyte(new File(first, "main.js"));
            writeMegabyte(new File(first, "style.css"));
            // Each resource is exactly the permitted per-file size. Four MiB of
            // retained UTF-16 text plus small generated shim is safely below 8 MiB.
            assertEquals(1, f.load().entries.size());
            for (String id : Arrays.asList("large-b", "large-c")) {
                File plugin = f.plugin(id, "main.js", "style.css");
                writeMegabyte(new File(plugin, "main.js"));
                writeMegabyte(new File(plugin, "style.css"));
            }
            try {
                f.load();
                fail("aggregate text over 8 MiB must not publish a partial snapshot");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("8 MiB"));
            }
        }
    }

    private final class FilesFixture implements AutoCloseable {
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        final File files;
        File root;
        Context context;
        Field prefs;
        Object previousPrefs;
        boolean replaced;

        FilesFixture() throws Exception {
            files = new File(getInstrumentation().getTargetContext().getCacheDir(),
                    "plugin-snapshot-" + UUID.randomUUID());
            try {
                assertTrue(files.mkdir());
                root = new File(files, "plugins");
                assertTrue(root.mkdir());
                context = new ContextWrapper(getInstrumentation().getTargetContext()) {
                    @Override public File getFilesDir() { return files; }
                    @Override public Context getApplicationContext() { return this; }
                    @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                        throw new AssertionError("snapshot must use isolated in-memory preferences");
                    }
                };
                prefs = Prefs.class.getDeclaredField("sp");
                prefs.setAccessible(true);
                SharedPreferences defaults = (SharedPreferences) Proxy.newProxyInstance(
                        SharedPreferences.class.getClassLoader(), new Class<?>[]{SharedPreferences.class},
                        (proxy, method, args) -> {
                            if (method.getName().equals("getBoolean")) return args[1];
                            throw new AssertionError("unexpected snapshot preferences call: " + method.getName());
                        });
                getInstrumentation().runOnMainSync(() -> {
                    try {
                        previousPrefs = prefs.get(null);
                        prefs.set(null, defaults);
                        replaced = true;
                    } catch (IllegalAccessException error) { throw new AssertionError(error); }
                });
            } catch (Exception | Error failure) {
                try { close(); }
                catch (Exception | Error cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }

        File plugin(String id, String js, String css) throws Exception {
            File directory = new File(root, id);
            assertTrue(directory.mkdir());
            write(new File(directory, "manifest.json"), "{\"id\":\"" + id
                    + "\",\"name\":\"" + id + "\",\"js\":\"" + js
                    + "\",\"css\":\"" + css + "\",\"permissions\":[],"
                    + "\"matches\":[\"https://snapshot.invalid/*\"]}");
            return directory;
        }

        PluginSnapshot load() throws Exception {
            try {
                return worker.submit(() -> {
                    assertFalse("real snapshot IO must not run on main", Looper.myLooper() == Looper.getMainLooper());
                    return PluginSnapshot.load(context);
                }).get(15, TimeUnit.SECONDS);
            } catch (ExecutionException failure) {
                Throwable cause = failure.getCause();
                if (cause instanceof Exception) throw (Exception) cause;
                if (cause instanceof Error) throw (Error) cause;
                throw new AssertionError(cause);
            }
        }

        @Override public void close() throws Exception {
            worker.shutdownNow();
            try {
                assertTrue("snapshot worker did not stop", worker.awaitTermination(15, TimeUnit.SECONDS));
            } finally {
                try {
                    getInstrumentation().runOnMainSync(() -> {
                        try {
                            if (replaced) prefs.set(null, previousPrefs);
                        } catch (IllegalAccessException error) { throw new AssertionError(error); }
                    });
                } finally { remove(files); }
            }
        }
    }

    private static void write(File file, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes("UTF-8"));
        }
    }

    private static void writeMegabyte(File file) throws IOException {
        byte[] chunk = new byte[8192];
        Arrays.fill(chunk, (byte) 'x');
        try (FileOutputStream out = new FileOutputStream(file)) {
            for (int i = 0; i < PluginResource.MAX_BYTES / chunk.length; i++) out.write(chunk);
        }
    }

    private static void remove(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) remove(child);
        assertTrue("cannot delete isolated snapshot file " + file, !file.exists() || file.delete());
    }
}
