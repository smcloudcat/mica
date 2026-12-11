package com.mica.browser.app;

import android.content.Context;
import android.content.ContextWrapper;
import android.test.InstrumentationTestCase;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.UUID;

/** Public Android wrapper checks; all crash paths are under an owned UUID test directory. */
@SuppressWarnings("deprecation")
public final class CrashLogSnapshotDeviceTest extends InstrumentationTestCase {
    public void testSnapshotCreatesEmptyPrimaryDirectory() throws Exception {
        File root = newRoot();
        try {
            File files = new File(root, "files");
            File cache = new File(root, "cache");
            CrashLog.Snapshot result = CrashLog.snapshot(isolatedContext(files, cache));
            assertEquals(0, result.count);
            assertEquals(0L, result.latestTime);
            assertTrue(new File(files, "crash").isDirectory());
            assertFalse("Successful primary must not create cache crash directory",
                    new File(cache, "crash").exists());
        } finally {
            deleteOwnedRoot(root);
        }
    }

    public void testSnapshotCountsRegularLogsAndMaximumTime() throws Exception {
        File root = newRoot();
        try {
            File files = new File(root, "files");
            File crash = new File(files, "crash");
            assertTrue(crash.mkdirs());
            createLog(crash, "crash-middle.txt", 20000L);
            createLog(crash, "crash-newest.txt", 30000L);
            createLog(crash, "crash-oldest.txt", 10000L);
            createLog(crash, "unrelated.txt", 90000L);
            createLog(crash, "crash-wrong.json", 90000L);
            assertTrue(new File(crash, "crash-directory.txt").mkdir());
            CrashLog.Snapshot result = CrashLog.snapshot(
                    isolatedContext(files, new File(root, "cache")));
            assertEquals(3, result.count);
            assertEquals(30000L, result.latestTime);
        } finally {
            deleteOwnedRoot(root);
        }
    }

    public void testPrimaryMkdirFailureFallsBackToCache() throws Exception {
        File root = newRoot();
        try {
            // A file in place of the parent makes primary/crash mkdirs fail deterministically.
            File files = new File(root, "blocked-files-parent");
            assertTrue(files.createNewFile());
            File cache = new File(root, "cache");
            File cacheCrash = new File(cache, "crash");
            assertTrue(cacheCrash.mkdirs());
            createLog(cacheCrash, "crash-fallback.txt", 40000L);
            CrashLog.Snapshot result = CrashLog.snapshot(isolatedContext(files, cache));
            assertEquals(1, result.count);
            assertEquals(40000L, result.latestTime);
            assertTrue(cacheCrash.isDirectory());
            assertFalse(new File(files, "crash").exists());
        } finally {
            deleteOwnedRoot(root);
        }
    }

    public void testPrimaryCrashPathIsFileReportsFailure() throws Exception {
        File root = newRoot();
        try {
            File files = new File(root, "files");
            assertTrue(files.mkdir());
            assertTrue(new File(files, "crash").createNewFile());
            File cache = new File(root, "cache");
            try {
                CrashLog.snapshot(isolatedContext(files, cache));
                fail("Existing primary crash file must be an IOException, not an empty snapshot");
            } catch (IOException failure) {
                assertNotNull(failure.getMessage());
            }
            assertFalse("Existing invalid primary path must not silently switch to cache",
                    cache.exists());
        } finally {
            deleteOwnedRoot(root);
        }
    }

    private Context isolatedContext(File files, File cache) {
        return new ContextWrapper(getInstrumentation().getTargetContext()) {
            @Override public File getFilesDir() { return files; }
            @Override public File getCacheDir() { return cache; }
        };
    }

    private File newRoot() throws IOException {
        // Use the running target UID's cache only to anchor an owned UUID directory.
        // Wrapped files/cache paths remain beneath this root, never the real crash directory.
        File root = new File(getInstrumentation().getTargetContext().getCacheDir(),
                "crash-snapshot-test-" + UUID.randomUUID());
        if (!root.mkdir()) throw new IOException("Cannot create isolated test root: " + root);
        return root;
    }

    private static void createLog(File directory, String name, long time) throws IOException {
        File file = new File(directory, name);
        Files.createFile(file.toPath());
        Files.setLastModifiedTime(file.toPath(), FileTime.fromMillis(time));
    }

    private static void deleteOwnedRoot(File root) throws IOException {
        if (!root.getName().startsWith("crash-snapshot-test-")) {
            throw new IOException("Refusing to clean non-test root: " + root);
        }
        deleteTree(root);
    }

    private static void deleteTree(File file) throws IOException {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) throw new IOException("Cannot list owned test directory: " + file);
            for (File child : children) deleteTree(child);
        }
        if (!file.delete() && file.exists()) {
            throw new IOException("Cannot delete owned test path: " + file);
        }
    }
}
