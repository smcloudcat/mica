package com.mica.browser.app;

import android.content.Context;
import android.content.ContextWrapper;
import android.test.InstrumentationTestCase;
import com.mica.browser.proxy.ProxyEntry;
import com.mica.browser.proxy.ProxyStore;
import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

/** Test-owned files only: never reads or replaces the app's actual proxy configuration. */
@SuppressWarnings("deprecation")
public final class ProxyStartupSnapshotDeviceTest extends InstrumentationTestCase {
    public void testConditionalMergeRejectsDeletedChangedAndNewerSubscriptionsBeforeYamlWrite() throws Exception {
        File directory = new File(getInstrumentation().getTargetContext().getCacheDir(),
                "startup-commit-" + System.nanoTime());
        assertTrue(directory.mkdir());
        Context isolated = new ContextWrapper(getInstrumentation().getTargetContext()) {
            @Override public File getFilesDir() { return directory; }
        };
        ProxyStore.Sub original = new ProxyStore.Sub();
        original.id = "id"; original.name = "sub";
        original.url = "https://example.invalid/original"; original.ts = 10;
        List<ProxyEntry> entries = new java.util.ArrayList<>();
        File config = new File(directory, "mica_proxies.json");
        File yaml = new File(directory, "sub_" + Integer.toHexString("sub".hashCode()) + ".yaml");
        try {
            ProxyStore.saveAll(isolated, new java.util.ArrayList<>(), entries, "");
            assertFalse(ProxyStore.mergeSubIfCurrent(isolated, original, entries, "stale"));
            assertFalse(yaml.exists());
            ProxyStore.Sub changed = new ProxyStore.Sub();
            changed.id = original.id; changed.name = original.name;
            changed.url = "https://example.invalid/changed"; changed.ts = original.ts;
            ProxyStore.saveAll(isolated, java.util.Collections.singletonList(changed), entries, "");
            assertFalse(ProxyStore.mergeSubIfCurrent(isolated, original, entries, "stale"));
            assertFalse(yaml.exists());
            changed.url = original.url; changed.ts = original.ts + 1;
            ProxyStore.saveAll(isolated, java.util.Collections.singletonList(changed), entries, "");
            assertFalse(ProxyStore.mergeSubIfCurrent(isolated, original, entries, "stale"));
            assertFalse(yaml.exists());
            ProxyStore.saveAll(isolated, java.util.Collections.singletonList(original), entries, "selected");
            assertTrue(ProxyStore.mergeSubIfCurrent(isolated, original, entries, "accepted"));
            assertEquals("accepted", ProxyStore.subYaml(isolated, "sub"));
            assertEquals("selected", ProxyStore.selectedId(isolated));
            assertTrue(ProxyStore.subs(isolated).get(0).ts > original.ts);
            assertFalse(ProxyStore.mergeSubIfCurrent(isolated, original, entries, "stale-again"));
            assertEquals("accepted", ProxyStore.subYaml(isolated, "sub"));
        } finally {
            if (yaml.exists()) assertTrue(yaml.delete());
            if (config.exists()) assertTrue(config.delete());
            assertTrue(directory.delete());
        }
    }

    public void testSnapshotIsDetachedFromDiskAndEveryGetterReturnsDeepCopies() throws Exception {
        File directory = new File(getInstrumentation().getTargetContext().getCacheDir(),
                "startup-snapshot-" + System.nanoTime());
        assertTrue(directory.mkdir());
        Context isolated = new ContextWrapper(getInstrumentation().getTargetContext()) {
            @Override public File getFilesDir() { return directory; }
        };
        File config = new File(directory, "mica_proxies.json");
        try {
            try (FileOutputStream out = new FileOutputStream(config)) {
                out.write(("{\"selected\":\"http|example.invalid|80|test\","
                        + "\"entries\":[{\"name\":\"test\",\"type\":\"http\",\"server\":\"example.invalid\",\"port\":80}],"
                        + "\"subs\":[{\"id\":\"sub\",\"name\":\"original\",\"url\":\"https://example.invalid/sub\",\"ts\":5,\"count\":1}]}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            ProxyStore.StartupSnapshot snapshot = ProxyStore.startupSnapshot(isolated);
            assertTrue(config.delete()); // All getters must now depend solely on captured JSON.
            List<ProxyEntry> first = snapshot.entries();
            assertEquals(1, first.size());
            first.get(0).name = "mutated";
            first.get(0).raw.put("test", "mutated");
            first.clear();
            assertEquals("test", snapshot.entries().get(0).name);
            assertFalse(snapshot.entries().get(0).raw.containsKey("test"));
            List<ProxyStore.Sub> subs = snapshot.subs();
            subs.get(0).name = "mutated";
            subs.clear();
            assertEquals("original", snapshot.subs().get(0).name);
            assertEquals("http|example.invalid|80|test", snapshot.selectedId());
        } finally {
            if (config.exists()) assertTrue(config.delete());
            assertTrue(directory.delete());
        }
    }
}
