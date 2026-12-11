package com.mica.browser.plugin;

import android.content.Context;
import android.test.InstrumentationTestCase;
import com.mica.browser.data.Prefs;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Synthetic unique IDs only; never removes or overwrites real user plugins. */
@SuppressWarnings("deprecation")
public final class PluginInstallDeviceTest extends InstrumentationTestCase {
    private Context context;
    private String id;

    @Override protected void setUp() throws Exception {
        super.setUp();
        context = getInstrumentation().getTargetContext();
        id = "transaction-test-" + Long.toHexString(System.nanoTime());
    }

    @Override protected void tearDown() throws Exception {
        PluginStore.deleteDir(new File(PluginStore.root(context), id));
        PluginStore.deleteDir(new File(context.getFilesDir(), "plugins-backup/" + id));
        Prefs.remove(context, "plugin_on_" + id);
        super.tearDown();
    }

    public void testStageInvisibleAndCancelPreservesOldEnabledVersion() throws Exception {
        install("old", false);
        PluginStore.setEnabled(context, id, false);
        PluginStore.Result stage = stage(id, "new", true);
        assertTrue(stage.message, stage.ok);
        assertFalse(stage.preview().enabled);
        assertEquals("old", PluginResource.read(PluginStore.find(context, id).dir, "main.js"));
        File completeStageRoot = stage.preview().dir.getParentFile().getParentFile();
        assertTrue(completeStageRoot.getName().startsWith("install-"));
        PluginStore.cancel(stage);
        assertFalse(completeStageRoot.exists());
        assertEquals("old", PluginResource.read(PluginStore.find(context, id).dir, "main.js"));
        assertFalse(PluginStore.find(context, id).enabled);
        assertFalse(PluginStore.commit(context, stage).ok);
    }

    public void testNewStageNotListedUntilExplicitCommit() throws Exception {
        PluginStore.Result stage = stage(id, "new", false);
        try {
            assertTrue(stage.message, stage.ok);
            assertNull(PluginStore.find(context, id));
            assertFalse(stage.preview().enabled);
            assertTrue(PluginStore.commit(context, stage).ok);
            assertEquals("new", PluginResource.read(PluginStore.find(context, id).dir, "main.js"));
            assertTrue(PluginStore.find(context, id).enabled);
        } finally { PluginStore.cancel(stage); }
    }

    public void testConfirmedUpdatePreservesDisabledStateEvenWithoutPreference() throws Exception {
        install("old", false);
        Prefs.remove(context, "plugin_on_" + id);
        // The installed default can be false without an explicit preference.
        Plugin old = PluginStore.find(context, id);
        old.manifest.defaultEnabled = false;
        PluginStore.writeText(new File(old.dir, "manifest.json"), old.manifest.toJson());
        assertFalse(PluginStore.find(context, id).enabled);
        PluginStore.Result stage = stage(id, "new", true);
        try {
            assertTrue(PluginStore.commit(context, stage).ok);
            assertEquals("new", PluginResource.read(PluginStore.find(context, id).dir, "main.js"));
            assertFalse(PluginStore.find(context, id).enabled);
        } finally { PluginStore.cancel(stage); }
    }

    public void testMissingPayloadFailsWithoutLosingPreviousVersion() throws Exception {
        install("old", true);
        PluginStore.Result stage = stage(id, "new", true);
        assertTrue(stage.preview().jsFile().delete());
        assertFalse(PluginStore.commit(context, stage).ok);
        assertEquals("old", PluginResource.read(PluginStore.find(context, id).dir, "main.js"));
        assertTrue(PluginStore.find(context, id).enabled);
    }

    public void testUserscriptCancelAndConfirmedUpdate() throws Exception {
        String text = "// ==UserScript==\n// @name " + id + "\n// ==/UserScript==\nold();";
        PluginStore.Result first = PluginStore.installUserscript(context, id + ".user.js", text);
        String scriptId = first.id;
        try {
            assertTrue(first.message, first.ok);
            assertNull(PluginStore.find(context, scriptId));
            PluginStore.cancel(first);
            assertNull(PluginStore.find(context, scriptId));
            first = PluginStore.installUserscript(context, id + ".user.js", text);
            assertTrue(PluginStore.commit(context, first).ok);
            PluginStore.setEnabled(context, scriptId, false);
            PluginStore.Result update = PluginStore.installUserscript(context, id + ".user.js", text + "\nnewCode();");
            try {
                assertTrue(PluginStore.commit(context, update).ok);
                assertFalse(PluginStore.find(context, scriptId).enabled);
                assertTrue(PluginResource.read(PluginStore.find(context, scriptId).dir, "main.js").contains("newCode"));
            } finally { PluginStore.cancel(update); }
        } finally {
            PluginStore.cancel(first);
            if (scriptId != null) {
                PluginStore.deleteDir(new File(PluginStore.root(context), scriptId));
                Prefs.remove(context, "plugin_on_" + scriptId);
            }
        }
    }

    public void testReservedBuiltinIdIsRejected() throws Exception {
        PluginStore.Result stage = stage("builtin-" + id, "new", true);
        assertFalse(stage.ok);
        assertFalse(PluginStore.safeId("BUILTIN-" + id));
    }

    public void testRecoveryRestoresBackupBeforeListing() throws Exception {
        install("old", true);
        File root = new File(context.getFilesDir(), "plugins-backup");
        assertTrue(root.isDirectory() || root.mkdirs());
        assertTrue(new File(PluginStore.root(context), id).renameTo(new File(root, id)));
        assertEquals("old", PluginResource.read(PluginStore.find(context, id).dir, "main.js"));
    }

    private void install(String script, boolean enabled) throws Exception {
        PluginStore.Result stage = stage(id, script, enabled);
        assertTrue(stage.message, stage.ok);
        assertTrue(PluginStore.commit(context, stage).ok);
    }

    private PluginStore.Result stage(String pluginId, String script, boolean enabled) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("wrapper/manifest.json"));
            zip.write(("{\"id\":\"" + pluginId + "\",\"name\":\"Synthetic\",\"js\":\"main.js\","
                    + "\"default_enabled\":" + enabled + "}").getBytes("UTF-8"));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("wrapper/main.js"));
            zip.write(script.getBytes("UTF-8"));
            zip.closeEntry();
        }
        return PluginStore.installZip(context, new ByteArrayInputStream(bytes.toByteArray()));
    }
}
