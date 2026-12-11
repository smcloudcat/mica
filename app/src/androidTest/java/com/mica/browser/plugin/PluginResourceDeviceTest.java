package com.mica.browser.plugin;

import android.test.InstrumentationTestCase;
import android.system.Os;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

@SuppressWarnings("deprecation")
public final class PluginResourceDeviceTest extends InstrumentationTestCase {
    public void testTraversalAndSymlinkCannotReadSyntheticSecret() throws Exception {
        File root = new File(getInstrumentation().getTargetContext().getCacheDir(),
                "resource-test-" + System.nanoTime());
        assertTrue(root.mkdir());
        File plugin = new File(root, "plugin");
        assertTrue(plugin.mkdir());
        File secret = new File(root, "fake-secret.txt");
        try {
            try (FileOutputStream out = new FileOutputStream(secret)) {
                out.write("synthetic-private-data".getBytes("UTF-8"));
            }
            reject(plugin, "../fake-secret.txt");
            reject(plugin, secret.getAbsolutePath());
            File link = new File(plugin, "main.css");
            Os.symlink(secret.getAbsolutePath(), link.getAbsolutePath());
            reject(plugin, "main.css");
            assertTrue(link.delete());
            try (FileOutputStream out = new FileOutputStream(link)) {
                out.write("safe".getBytes("UTF-8"));
            }
            assertEquals("safe", PluginResource.read(plugin, "main.css"));
            assertTrue(link.delete());
            Os.symlink(secret.getAbsolutePath(), link.getAbsolutePath());
            reject(plugin, "main.css");
            assertTrue(link.delete());
        } finally {
            File link = new File(plugin, "main.css");
            if (link.exists()) assertTrue(link.delete());
            assertTrue(secret.delete());
            assertTrue(plugin.delete());
            assertTrue(root.delete());
        }
    }

    private void reject(File root, String path) throws Exception {
        try {
            PluginResource.read(root, path);
            fail("Unsafe reference was accepted");
        } catch (IOException expected) {
            assertNotNull(expected.getMessage());
        }
    }
}
