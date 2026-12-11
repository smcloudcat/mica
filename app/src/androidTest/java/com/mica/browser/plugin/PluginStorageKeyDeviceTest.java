package com.mica.browser.plugin;

import android.content.Context;
import android.content.SharedPreferences;
import android.test.InstrumentationTestCase;
import java.util.UUID;

/** Synthetic data in a uniquely named target-UID preferences file; never reads real settings. */
@SuppressWarnings("deprecation")
public final class PluginStorageKeyDeviceTest extends InstrumentationTestCase {
    public void testSharedPreferencesIsolationAndLegacyValueRejection() {
        // Instrumentation executes under the target UID; test-APK context storage is not writable.
        Context context = getInstrumentation().getTargetContext();
        String name = "plugin_storage_key_test_" + UUID.randomUUID();
        SharedPreferences prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE);
        try {
            assertTrue(prefs.edit().putString("plg_a_b_c", "ambiguous-legacy").commit());
            assertEquals("", prefs.getString(PluginStorageKey.encode("a", "b_c"), ""));
            assertEquals("", prefs.getString(PluginStorageKey.encode("a_b", "c"), ""));

            assertTrue(prefs.edit()
                    .putString(PluginStorageKey.encode("a", "b_c"), "first")
                    .putString(PluginStorageKey.encode("a_b", "c"), "second")
                    .putString(PluginStorageKey.encode("a", ""), "empty-key")
                    .putString(PluginStorageKey.encode("插件_:", "键_:\ud83d\ude00\u0000"), "unicode")
                    .commit());
            assertEquals("first", prefs.getString(PluginStorageKey.encode("a", "b_c"), ""));
            assertEquals("second", prefs.getString(PluginStorageKey.encode("a_b", "c"), ""));
            assertEquals("empty-key", prefs.getString(PluginStorageKey.encode("a", ""), ""));
            assertEquals("unicode", prefs.getString(PluginStorageKey.encode("插件_:", "键_:\ud83d\ude00\u0000"), ""));
            assertEquals("", prefs.getString(PluginStorageKey.encode("a_b", "b_c"), ""));

            assertTrue(prefs.edit().putString(PluginStorageKey.encode("a", "b_c"), "updated").commit());
            assertEquals("second", prefs.getString(PluginStorageKey.encode("a_b", "c"), ""));
            assertEquals("ambiguous-legacy", prefs.getString("plg_a_b_c", ""));
        } finally {
            context.deleteSharedPreferences(name);
        }
    }
}
