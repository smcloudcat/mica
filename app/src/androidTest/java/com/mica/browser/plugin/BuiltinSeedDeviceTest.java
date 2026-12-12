package com.mica.browser.plugin;

import android.content.Context;
import android.content.ContextWrapper;
import android.test.InstrumentationTestCase;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Real APK assets, isolated UUID files root; never loads plugins or accesses preferences. */
@SuppressWarnings("deprecation")
public final class BuiltinSeedDeviceTest extends InstrumentationTestCase {
    public void testRealAssetsPublishNormalizePreserveAndRepairMissingFile() throws Exception {
        Context target = getInstrumentation().getTargetContext();
        File root = new File(target.getCacheDir(), "builtin-seed-" + java.util.UUID.randomUUID());
        assertTrue(root.mkdir());
        Context isolated = new ContextWrapper(target) {
            @Override public File getFilesDir() { return root; }
            @Override public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
                throw new AssertionError("Seed must not read or write preferences");
            }
        };
        try {
            PluginStore.seedBuiltinsChecked(isolated);
            String[] ids = target.getAssets().list("plugins");
            assertNotNull(ids);
            assertTrue(ids.length > 0);
            for (String id : ids) {
                File live = new File(root, "plugins/builtin-" + id);
                PluginManifest manifest = PluginManifest.parse(PluginStore.readManifest(new File(live, "manifest.json")));
                assertEquals("builtin-" + id, manifest.id);
                PluginResource.validate(live, manifest.js, manifest.css);
            }
            File live = new File(root, "plugins/builtin-copy-unlock");
            File code = new File(live, "main.js"), css = new File(live, "style.css");
            Files.write(code.toPath(), "user modified code".getBytes(StandardCharsets.UTF_8));
            assertTrue(css.delete());
            Files.write(new File(live, "manifest.json").toPath(), "broken old manifest".getBytes(StandardCharsets.UTF_8));
            File leftover = new File(root, "plugins-builtin-staging/seed-crashed/payload");
            assertTrue(leftover.mkdirs());
            Files.write(new File(leftover, "partial").toPath(), new byte[]{1});
            PluginStore.seedBuiltinsChecked(isolated);
            assertEquals("user modified code", new String(Files.readAllBytes(code.toPath()), StandardCharsets.UTF_8));
            assertTrue(css.isFile());
            assertEquals("builtin-copy-unlock", PluginManifest.parse(
                    PluginStore.readManifest(new File(live, "manifest.json"))).id);
            assertEquals(0, new File(root, "plugins-builtin-staging").list().length);
        } finally { BuiltinSeedTransaction.remove(root); }
    }
}
