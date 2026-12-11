package com.mica.browser.plugin;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.test.InstrumentationTestCase;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Public summary API, unique temporary files only; preferences are forbidden. */
@SuppressWarnings("deprecation")
public final class PluginCountDeviceTest extends InstrumentationTestCase {
    private Context isolated(File files) {
        return new ContextWrapper(getInstrumentation().getTargetContext()) {
            @Override public File getFilesDir() { return files; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                throw new AssertionError("Summary must not access preferences");
            }
        };
    }
    private void write(File file, String text) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
    private void remove(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) remove(child);
        file.delete();
    }
    public void testMissingEmptyValidAndDamagedPackagesWithoutPreferencesOrRecovery() throws Exception {
        File files = new File(getInstrumentation().getTargetContext().getCacheDir(),
                "plugin-count-" + java.util.UUID.randomUUID());
        assertTrue(files.mkdirs());
        try {
            Context c = isolated(files);
            assertEquals(0, PluginStore.countChecked(c));
            File root = new File(files, "plugins"); assertTrue(root.mkdir());
            assertEquals(0, PluginStore.countChecked(c));
            File valid = new File(root, "valid"); assertTrue(valid.mkdir());
            write(new File(valid, "manifest.json"), "{\"id\":\"valid\",\"name\":\"Valid\"}");
            File second = new File(root, "second"); assertTrue(second.mkdir());
            write(new File(second, "manifest.json"), "{\"id\":\"second\",\"name\":\"Second\"}");
            File broken = new File(root, "broken"); assertTrue(broken.mkdir());
            write(new File(broken, "manifest.json"), "not json");
            File noManifest = new File(root, "empty"); assertTrue(noManifest.mkdir());
            File backup = new File(files, "plugins-backup/pending"); assertTrue(backup.mkdirs());
            write(new File(backup, "manifest.json"), "{\"id\":\"pending\"}");
            assertEquals(2, PluginStore.countChecked(c));
            File unreadable = new File(root, "read-error"); assertTrue(unreadable.mkdir());
            assertTrue(new File(unreadable, "manifest.json").mkdir());
            try { PluginStore.countChecked(c); fail("manifest IO must not become a smaller count"); }
            catch (IOException expected) { }
            assertTrue("summary must not recover/mutate backup", backup.isDirectory());
            assertFalse(new File(root, "pending").exists());
        } finally { remove(files); }
    }
    public void testNonDirectoryAndAccessDenialAreErrorsNotZero() throws Exception {
        File files = new File(getInstrumentation().getTargetContext().getCacheDir(),
                "plugin-count-error-" + java.util.UUID.randomUUID());
        assertTrue(files.mkdirs());
        try {
            File root = new File(files, "plugins"); write(root, "not directory");
            try { PluginStore.countChecked(isolated(files)); fail("must reject file root"); }
            catch (IOException expected) { }
            assertTrue(root.delete());
            Context denied = new ContextWrapper(isolated(files)) {
                @Override public File getFilesDir() { throw new SecurityException("fake denial"); }
            };
            try { PluginStore.countChecked(denied); fail("must wrap access denial"); }
            catch (IOException expected) { assertTrue(expected.getCause() instanceof SecurityException); }
        } finally { remove(files); }
    }
}
