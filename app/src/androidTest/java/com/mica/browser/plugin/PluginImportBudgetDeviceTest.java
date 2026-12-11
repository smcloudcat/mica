package com.mica.browser.plugin;

import android.content.Context;
import android.test.InstrumentationTestCase;
import com.mica.browser.data.Prefs;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Only synthetic cache stages and a unique test plugin ID are touched. */
@SuppressWarnings("deprecation")
public final class PluginImportBudgetDeviceTest extends InstrumentationTestCase {
    private Context context;
    private File cache;
    private String id;

    @Override protected void setUp() throws Exception {
        super.setUp();
        context = getInstrumentation().getTargetContext();
        id = "budget-test-" + Long.toHexString(System.nanoTime());
        cache = new File(context.getCacheDir(), id);
        assertTrue(cache.mkdir());
    }

    @Override protected void tearDown() throws Exception {
        PluginStore.deleteDir(cache);
        PluginStore.deleteDir(new File(PluginStore.root(context), id));
        PluginStore.deleteDir(new File(context.getFilesDir(), "plugins-backup/" + id));
        Prefs.remove(context, "plugin_on_" + id);
        super.tearDown();
    }

    public void testSharedInputDeadlineRejectsZipWithoutReplacingOld() throws Exception {
        installOld();
        final long[] now = {0};
        PluginImportBudget.Deadline deadline = new PluginImportBudget.Deadline(() -> now[0], 10);
        byte[] bytes = PluginImportBudget.readInput(new ByteArrayInputStream(pluginZip(0, 3)), deadline);
        now[0] = 10;
        PluginStore.Result result = PluginStore.installZip(context, new ByteArrayInputStream(bytes), deadline);
        assertFalse(result.ok);
        assertTrue(result.message.contains("deadline exceeded"));
        assertOld();
    }

    public void testZipDeadlineDuringExtractionCleansStageAndPreservesOld() throws Exception {
        installOld();
        File staging = new File(context.getFilesDir(), "plugins-staging");
        final java.util.Set<String> existing = new java.util.HashSet<>();
        String[] before = staging.list();
        if (before != null) java.util.Collections.addAll(existing, before);
        PluginImportBudget.Deadline deadline = new PluginImportBudget.Deadline(() -> {
            File[] stages = staging.listFiles();
            if (stages != null) for (File stage : stages) {
                if (!existing.contains(stage.getName()) && new File(stage, "payload/main.js").isFile()) return 10;
            }
            return 0;
        }, 10);
        PluginStore.Result result = PluginStore.installZip(context,
                new ByteArrayInputStream(pluginZip(0, 3)), deadline);
        assertFalse(result.ok);
        assertTrue(result.message.contains("deadline exceeded"));
        java.util.Set<String> remaining = new java.util.HashSet<>();
        String[] after = staging.list();
        if (after != null) java.util.Collections.addAll(remaining, after);
        assertEquals(existing, remaining);
        assertOld();
    }

    public void testUserscriptDeadlineAfterStageWriteCleansStageAndPreservesOld() throws Exception {
        installOld();
        File staging = new File(context.getFilesDir(), "plugins-staging");
        String[] before = staging.list();
        final java.util.Set<String> existing = new java.util.HashSet<>();
        if (before != null) java.util.Collections.addAll(existing, before);
        PluginImportBudget.Deadline deadline = new PluginImportBudget.Deadline(() -> {
            File[] stages = staging.listFiles();
            if (stages != null) for (File stage : stages) {
                if (!existing.contains(stage.getName()) && new File(stage, "payload/main.js").isFile()) return 10;
            }
            return 0;
        }, 10);
        PluginStore.Result result = PluginStore.installUserscript(context, "synthetic.user.js",
                "// ==UserScript==\n// @name Synthetic\n// ==/UserScript==\nvoid 0;", deadline);
        assertFalse(result.ok);
        assertTrue(result.message.contains("deadline exceeded"));
        String[] after = staging.list();
        java.util.Set<String> remaining = new java.util.HashSet<>();
        if (after != null) java.util.Collections.addAll(remaining, after);
        assertEquals(existing, remaining);
        assertOld();
    }

    public void testZipDeadlineAfterResourceValidationCleansStage() throws Exception {
        installOld();
        File staging = new File(context.getFilesDir(), "plugins-staging");
        final java.util.Set<String> existing = new java.util.HashSet<>();
        String[] before = staging.list();
        if (before != null) java.util.Collections.addAll(existing, before);
        // Input fixture has no version key; toJson writes it only after resource validation.
        PluginImportBudget.Deadline deadline = new PluginImportBudget.Deadline(() -> {
            File[] stages = staging.listFiles();
            if (stages != null) for (File stage : stages) {
                if (existing.contains(stage.getName())) continue;
                File manifest = new File(stage, "payload/manifest.json");
                if (manifest.isFile()) try {
                    byte[] data = java.nio.file.Files.readAllBytes(manifest.toPath());
                    if (new String(data, java.nio.charset.StandardCharsets.UTF_8).contains("\"version\"")) return 10;
                } catch (IOException failure) { throw new AssertionError(failure); }
            }
            return 0;
        }, 10);
        PluginStore.Result result = PluginStore.installZip(context,
                new ByteArrayInputStream(pluginZip(0, 3)), deadline);
        assertFalse(result.ok);
        assertTrue(result.message.contains("deadline exceeded"));
        java.util.Set<String> remaining = new java.util.HashSet<>();
        String[] after = staging.list();
        if (after != null) java.util.Collections.addAll(remaining, after);
        assertEquals(existing, remaining);
        assertOld();
    }

    public void testHighCompressionPayloadFailsAndCleansWholeStage() throws Exception {
        expectHelperFailure(zipEntries(1, PluginImportBudget.MAX_FILE_BYTES + 1));
    }

    public void testTooManyEntriesFailsAndCleansWholeStage() throws Exception {
        expectHelperFailure(zipEntries(257, 0));
    }

    public void testNormalPackageExtractsCompletely() throws Exception {
        File stage = new File(cache, "normal");
        assertTrue(stage.mkdir());
        File payload = PluginImportBudget.stageZip(new ByteArrayInputStream(zipEntries(1, 128)), stage);
        assertEquals(128L, new File(payload, "file0.js").length());
    }

    public void testOversizedManifestAndResourceDoNotReplaceOldVersion() throws Exception {
        installOld();
        PluginStore.Result manifest = PluginStore.installZip(context,
                new ByteArrayInputStream(pluginZip(PluginImportBudget.MAX_MANIFEST_BYTES + 1, 3)));
        assertFalse(manifest.ok);
        assertTrue(manifest.message.contains("manifest exceeds limit"));
        assertOld();
        PluginStore.Result resource = PluginStore.installZip(context,
                new ByteArrayInputStream(pluginZip(0, PluginImportBudget.MAX_FILE_BYTES + 1)));
        assertFalse(resource.ok);
        assertOld();
    }

    public void testCommitRechecksManifestLimitAndCleansStage() throws Exception {
        installOld();
        PluginStore.Result staged = PluginStore.installZip(context,
                new ByteArrayInputStream(pluginZip(0, 3)));
        assertTrue(staged.message, staged.ok);
        File payload = staged.preview().dir;
        File stage = payload.getParentFile();
        try {
            try (FileOutputStream out = new FileOutputStream(new File(payload, "manifest.json"))) {
                out.write(new byte[PluginImportBudget.MAX_MANIFEST_BYTES + 1]);
            }
            PluginStore.Result result = PluginStore.commit(context, staged);
            assertFalse(result.ok);
            assertTrue(result.message.contains("manifest exceeds limit"));
            assertFalse(stage.exists());
            assertOld();
        } finally { PluginStore.cancel(staged); }
    }

    private void installOld() throws Exception {
        PluginStore.Result stage = PluginStore.installZip(context,
                new ByteArrayInputStream(pluginZip(0, 3)));
        try {
            assertTrue(stage.message, stage.ok);
            assertTrue(PluginStore.commit(context, stage).ok);
        } finally { PluginStore.cancel(stage); }
        PluginStore.setEnabled(context, id, false);
    }

    private void assertOld() throws Exception {
        File installed = new File(PluginStore.root(context), id);
        assertEquals(3L, new File(installed, "main.js").length());
        assertFalse(PluginStore.isEnabled(context, id, true));
    }

    private void expectHelperFailure(byte[] bytes) throws Exception {
        File stage = new File(cache, "failure");
        assertTrue(stage.mkdir());
        assertTrue(new File(stage, "metadata").createNewFile());
        try {
            PluginImportBudget.stageZip(new ByteArrayInputStream(bytes), stage);
            fail("Expected explicit quota failure");
        } catch (IOException expected) {
            assertFalse(stage.exists());
            assertEquals(0, cache.list().length);
        }
    }

    private byte[] pluginZip(int manifestSize, int scriptSize) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            byte[] json = ("{\"id\":\"" + id + "\",\"name\":\"Synthetic\",\"js\":\"main.js\"}").getBytes("UTF-8");
            zip.write(json);
            for (int i = json.length; i < manifestSize; i++) zip.write(' ');
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("main.js"));
            writeZeros(zip, scriptSize);
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    private static byte[] zipEntries(int count, int size) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (int i = 0; i < count; i++) {
                zip.putNextEntry(new ZipEntry("file" + i + ".js"));
                writeZeros(zip, size);
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static void writeZeros(ZipOutputStream zip, int size) throws IOException {
        byte[] block = new byte[8192];
        while (size > 0) {
            int n = Math.min(size, block.length);
            zip.write(block, 0, n);
            size -= n;
        }
    }
}
