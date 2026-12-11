package com.mica.browser.plugin;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Test;

public final class PluginImportBudgetTest {
    @Test public void quotaRegression() throws Exception {
        int one = PluginImportBudget.MAX_FILE_BYTES;
        int input = PluginImportBudget.MAX_INPUT_BYTES;
        int manifest = PluginImportBudget.MAX_MANIFEST_BYTES;
        check(PluginImportBudget.readManifest(new ByteArrayInputStream(new byte[manifest])).length() == manifest);
        reject(() -> PluginImportBudget.readManifest(new ByteArrayInputStream(new byte[manifest + 1])));
        PluginImportBudget.validateManifest(new String(new char[manifest]).replace('\0', 'a'));
        reject(() -> PluginImportBudget.validateManifest(new String(new char[manifest + 1])));
        check(PluginImportBudget.readInput(new ByteArrayInputStream(new byte[input])).length == input);
        reject(() -> PluginImportBudget.readInput(new ByteArrayInputStream(new byte[input + 1])));
        check(PluginImportBudget.readText(new ByteArrayInputStream(new byte[one])).length() == one);
        reject(() -> PluginImportBudget.readText(new ByteArrayInputStream(new byte[one + 1])));
        PluginImportBudget.validateText(new String(new char[one]).replace('\0', 'a'));
        reject(() -> PluginImportBudget.validateText(new String(new char[one / 2]).replace('\0', '\u4e2d')));
        // Broken/temporary zero-length bulk reads must not be mistaken for EOF.
        byte[] small = new byte[] {1, 2, 3};
        InputStream zero = new ByteArrayInputStream(small) {
            boolean first = true;
            @Override public synchronized int read(byte[] b, int off, int len) {
                if (first) { first = false; return 0; }
                return super.read(b, off, len);
            }
        };
        check(Arrays.equals(small, PluginImportBudget.readInput(zero)));
        stage(zip(1, one, false), true);
        stage(zip(1, one + 1, false), false); // high compression ratio; unknown data-descriptor size
        stage(zip(8, one, false), true); // total boundary, despite tiny compressed input
        stage(zip(9, one, false), false);
        stage(zip(PluginImportBudget.MAX_ENTRIES, 0, false), true);
        stage(zip(PluginImportBudget.MAX_ENTRIES + 1, 0, false), false);
        stage(zip(1, one + 1, true), false); // directory payload must not be drained unmetered
        byte[] emptyZip = zip(1, 0, false);
        stage(Arrays.copyOf(emptyZip, input), true); // trailing data participates in input quota
        stage(Arrays.copyOf(emptyZip, input + 1), false);
        byte[] truncated = zip(1, 8192, false);
        stage(Arrays.copyOf(truncated, 40), false); // never publish a partial inflate
        ByteArrayOutputStream unsafe = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(unsafe)) {
            zip.putNextEntry(new ZipEntry("../escape.js"));
            zip.closeEntry();
        }
        stage(unsafe.toByteArray(), false);
    }

    @Test public void deadlineRegression() throws Exception {
        FakeClock clock = new FakeClock();
        PluginImportBudget.Deadline deadline = new PluginImportBudget.Deadline(clock, 10);
        InputStream late = new ByteArrayInputStream(new byte[] {1}) {
            @Override public synchronized int read(byte[] b, int off, int len) {
                clock.now = 10;
                return super.read(b, off, len);
            }
        };
        reject(() -> PluginImportBudget.readInput(late, deadline)); // returning late must not succeed
        check(clock.now == 10);
        InputStream untouched = new InputStream() {
            @Override public int read() { throw new AssertionError("Expired budget must not read"); }
        };
        reject(() -> PluginImportBudget.readInput(untouched, deadline));
        clock.now = 0;
        PluginImportBudget.Deadline eofDeadline = new PluginImportBudget.Deadline(clock, 10);
        InputStream lateEof = new ByteArrayInputStream(new byte[0]) {
            @Override public synchronized int read(byte[] b, int off, int len) {
                clock.now = 10;
                return -1;
            }
        };
        reject(() -> PluginImportBudget.readInput(lateEof, eofDeadline));

        clock.now = 0;
        PluginImportBudget.Deadline fallbackDeadline = new PluginImportBudget.Deadline(clock, 10);
        InputStream lateSingleRead = new InputStream() {
            @Override public int read(byte[] b, int off, int len) { return 0; }
            @Override public int read() { clock.now = 10; return 1; }
        };
        reject(() -> PluginImportBudget.readInput(lateSingleRead, fallbackDeadline));

        clock.now = 0;
        PluginImportBudget.Deadline shared = new PluginImportBudget.Deadline(clock, 10);
        PluginImportBudget.readInput(new ByteArrayInputStream(new byte[] {1}), shared);
        clock.now = 9;
        PluginImportBudget.readText(new ByteArrayInputStream(new byte[] {2}), shared);
        clock.now = 10;
        reject(() -> PluginImportBudget.readText(new ByteArrayInputStream(new byte[0]), shared));

        File root = Files.createTempDirectory("plugin-deadline-test-").toFile();
        try {
            File old = new File(root, "old.js");
            Files.write(old.toPath(), new byte[] {42});
            File stage = new File(root, "stage");
            check(stage.mkdir());
            check(new File(stage, "metadata").createNewFile());
            clock.now = 0;
            PluginImportBudget.Deadline extraction = new PluginImportBudget.Deadline(clock, 10);
            InputStream slowZip = new ByteArrayInputStream(zip(1, 128, false)) {
                @Override public synchronized int read(byte[] b, int off, int len) {
                    clock.now = 10;
                    return super.read(b, off, len);
                }
            };
            reject(() -> PluginImportBudget.stageZip(slowZip, stage, extraction));
            check(!stage.exists());
            check(Arrays.equals(new byte[] {42}, Files.readAllBytes(old.toPath())));

            // Resource checks consume the existing operation's budget, not a fresh one.
            final long[] ticks = {0};
            PluginImportBudget.Deadline resources = new PluginImportBudget.Deadline(() -> ticks[0]++, 3);
            reject(() -> PluginResource.validate(root, "old.js", "old.js", resources));
            check(Arrays.equals(new byte[] {42}, Files.readAllBytes(old.toPath())));
        } finally { delete(root); }
    }

    private static final class FakeClock implements PluginImportBudget.Clock {
        long now;
        @Override public long nanoTime() { return now; }
    }

    private static byte[] zip(int entries, int size, boolean directory) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            byte[] data = new byte[8192];
            for (int i = 0; i < entries; i++) {
                zip.putNextEntry(new ZipEntry("file" + i + (directory ? "/" : ".js")));
                for (int remaining = size; remaining > 0;) {
                    int count = Math.min(remaining, data.length);
                    zip.write(data, 0, count);
                    remaining -= count;
                }
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static void stage(byte[] bytes, boolean expectedSuccess) throws Exception {
        File root = Files.createTempDirectory("plugin-budget-test-").toFile();
        try {
            File installed = new File(root, "installed");
            check(installed.mkdir());
            File old = new File(installed, "old.js");
            Files.write(old.toPath(), new byte[] {42});
            File stage = new File(root, "stage");
            check(stage.mkdir());
            // Simulate other staged metadata to ensure cleanup removes the whole stage.
            check(new File(stage, "metadata").createNewFile());
            try {
                File payload = PluginImportBudget.stageZip(new ByteArrayInputStream(bytes), stage);
                check(expectedSuccess);
                check(payload.isDirectory());
            } catch (IOException failure) {
                if (expectedSuccess) throw failure;
                check(!stage.exists());
                check(root.list().length == 1);
            }
            check(old.isFile());
            check(Arrays.equals(new byte[] {42}, Files.readAllBytes(old.toPath())));
        } finally {
            delete(root);
        }
    }

    private interface Action { void run() throws Exception; }
    private static void reject(Action action) throws Exception {
        try { action.run(); } catch (IOException expected) { return; }
        throw new AssertionError("Expected explicit limit failure, not truncated success");
    }
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Regression check failed");
    }
    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        if (!file.delete()) throw new AssertionError("Test cleanup failed: " + file);
    }
}
