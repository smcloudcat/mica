package com.mica.browser.app;

import android.content.Context;
import android.content.ContextWrapper;
import android.test.InstrumentationTestCase;
import com.mica.browser.proxy.ProxyEntry;
import com.mica.browser.proxy.ProxyStore;
import com.mica.browser.proxy.ProxySubscriptionName;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.UUID;

/** Every fixture lives in a fresh target-cache UUID directory, never real user files. */
@SuppressWarnings("deprecation")
public final class ProxyStoreCheckedDeviceTest extends InstrumentationTestCase {
    private File directory;
    private Context isolated;

    @Override protected void setUp() throws Exception {
        super.setUp();
        directory = new File(getInstrumentation().getTargetContext().getCacheDir(),
                "proxy-store-checked-" + UUID.randomUUID());
        assertTrue(directory.mkdir());
        isolated = new ContextWrapper(getInstrumentation().getTargetContext()) {
            @Override public File getFilesDir() { return directory; }
        };
    }

    @Override protected void tearDown() throws Exception {
        try { deleteTree(directory); } finally { super.tearDown(); }
    }

    public void testYamlCommitFailureThrowsAndKeepsJsonAndPreviousYaml() throws Exception {
        ProxyStore.Sub sub = original();
        ProxyStore.saveAllChecked(isolated, Collections.singletonList(sub), Collections.emptyList(), "selected");
        byte[] before = Files.readAllBytes(config().toPath());
        // A nonempty directory at the destination forces an actual filesystem rename failure.
        File yaml = yaml();
        assertTrue(yaml.mkdir());
        File marker = new File(yaml, "old-yaml-marker");
        Files.write(marker.toPath(), "old".getBytes(StandardCharsets.UTF_8));
        try {
            ProxyStore.mergeSubIfCurrentChecked(isolated, sub, Collections.emptyList(), "new yaml");
            fail("Must report persistence failure rather than accepted");
        } catch (IOException expected) {
            assertNotNull(expected.getMessage());
        }
        assertTrue(marker.isFile());
        assertEquals("old", new String(Files.readAllBytes(marker.toPath()), StandardCharsets.UTF_8));
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(config().toPath())));
        assertEquals(10L, ProxyStore.subs(isolated).get(0).ts);
        assertFalse(ProxyStore.mergeSubIfCurrent(isolated, sub, Collections.emptyList(), "new yaml"));
        assertEquals(2, directory.list().length);
    }

    public void testStaleResultDoesNotTouchEitherFileAndSuccessPreservesSelection() throws Exception {
        ProxyStore.Sub sub = original();
        ProxyStore.saveAllChecked(isolated, Collections.singletonList(sub), Collections.emptyList(), "selected");
        ProxyStore.saveSubYamlChecked(isolated, sub.name, "original yaml");
        byte[] before = Files.readAllBytes(config().toPath());
        ProxyStore.Sub stale = original(); stale.url = "https://example.invalid/stale";
        assertFalse(ProxyStore.mergeSubIfCurrentChecked(isolated, stale, Collections.emptyList(), "stale yaml"));
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(config().toPath())));
        assertEquals("original yaml", ProxyStore.subYaml(isolated, sub.name));
        assertEquals(2, directory.list().length);
        assertTrue(ProxyStore.mergeSubIfCurrentChecked(isolated, sub, Collections.emptyList(), "updated yaml"));
        assertEquals("selected", ProxyStore.selectedId(isolated));
        assertEquals("updated yaml", ProxyStore.subYaml(isolated, sub.name));
        assertTrue(ProxyStore.subs(isolated).get(0).ts > 10);
    }

    public void testSerializationFailureDoesNotReplaceConfigurationWithPartialJson() throws Exception {
        ProxyStore.saveAllChecked(isolated, Collections.singletonList(original()), Collections.emptyList(), "selected");
        byte[] before = Files.readAllBytes(config().toPath());
        try {
            ProxyStore.saveAllChecked(isolated, Collections.singletonList(original()),
                    Collections.<ProxyEntry>singletonList(null), "lost");
            fail("Serialization failure must propagate");
        } catch (IOException expected) {
            assertNotNull(expected.getCause());
        }
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(config().toPath())));
    }

    public void testUnreadableGenerationIsNotOverwrittenByReadModifyWrite() throws Exception {
        byte[] invalid = "not JSON".getBytes(StandardCharsets.UTF_8);
        Files.write(config().toPath(), invalid);
        try {
            ProxyStore.setSelectedChecked(isolated, "new");
            fail("Corrupt generation must not become empty configuration");
        } catch (IOException expected) {
            assertNotNull(expected.getCause());
        }
        assertTrue(java.util.Arrays.equals(invalid, Files.readAllBytes(config().toPath())));
    }

    public void testConditionalMergeClearsOnlySelectionRemovedFromThisSubscription() throws Exception {
        ProxyEntry old = new ProxyEntry();
        old.name = "old"; old.type = "http"; old.server = "example.invalid";
        old.port = 80; old.subName = "sub";
        ProxyStore.saveAllChecked(isolated, Collections.singletonList(original()),
                Collections.singletonList(old), old.id());
        assertTrue(ProxyStore.mergeSubIfCurrentChecked(isolated, original(), Collections.emptyList(), "new yaml"));
        assertEquals("", ProxyStore.selectedId(isolated));

        // The same id still present must survive the update.
        ProxyStore.saveAllChecked(isolated, Collections.singletonList(original()),
                Collections.singletonList(old), old.id());
        assertTrue(ProxyStore.mergeSubIfCurrentChecked(isolated, original(), Collections.singletonList(old), "new yaml"));
        assertEquals(old.id(), ProxyStore.selectedId(isolated));

        // Selection from another subscription/user intent must not be cleared by this result.
        ProxyStore.saveAllChecked(isolated, Collections.singletonList(original()),
                Collections.singletonList(old), "other-selection");
        assertTrue(ProxyStore.mergeSubIfCurrentChecked(isolated, original(), Collections.emptyList(), "new yaml"));
        assertEquals("other-selection", ProxyStore.selectedId(isolated));
    }

    public void testSameIdInAnotherSubscriptionKeepsSelection() throws Exception {
        ProxyEntry removed = new ProxyEntry();
        removed.name = "shared"; removed.type = "http"; removed.server = "example.invalid";
        removed.port = 80; removed.subName = "sub";
        ProxyEntry retained = new ProxyEntry();
        retained.name = removed.name; retained.type = removed.type; retained.server = removed.server;
        retained.port = removed.port; retained.subName = "other-subscription";
        assertEquals(removed.id(), retained.id());
        ProxyStore.saveAllChecked(isolated, Collections.singletonList(original()),
                java.util.Arrays.asList(removed, retained), removed.id());
        assertTrue(ProxyStore.mergeSubIfCurrentChecked(isolated, original(),
                Collections.emptyList(), "updated yaml"));
        assertEquals(retained.id(), ProxyStore.selectedId(isolated));
        assertEquals(1, ProxyStore.entries(isolated).size());
        assertEquals("other-subscription", ProxyStore.entries(isolated).get(0).subName);
    }

    public void testDirectoryConfigurationIsReadFailureNotMissingGeneration() throws Exception {
        assertTrue(config().mkdir());
        try {
            ProxyStore.setSelectedChecked(isolated, "new");
            fail("Directory must not be treated as an absent configuration");
        } catch (IOException expected) {
            assertNotNull(expected.getMessage());
        }
        assertTrue(config().isDirectory());
        assertEquals(1, directory.list().length);
    }

    public void testImportBadJsonDoesNotTouchYaml() throws Exception {
        ProxyStore.saveSubYamlChecked(isolated, "sub", "old yaml");
        byte[] invalid = "broken JSON".getBytes(StandardCharsets.UTF_8);
        Files.write(config().toPath(), invalid);
        try {
            ProxyStore.importSubChecked(isolated, original(), Collections.emptyList(), "new yaml");
            fail("Invalid generation must fail before YAML replacement");
        } catch (IOException expected) { assertNotNull(expected.getCause()); }
        assertEquals("old yaml", ProxyStore.subYaml(isolated, "sub"));
        assertTrue(java.util.Arrays.equals(invalid, Files.readAllBytes(config().toPath())));
    }

    public void testImportYamlFailureKeepsJson() throws Exception {
        ProxyStore.saveAllChecked(isolated, Collections.singletonList(original()), Collections.emptyList(), "selected");
        byte[] before = Files.readAllBytes(config().toPath());
        assertTrue(yaml().mkdir());
        File marker = new File(yaml(), "marker");
        Files.write(marker.toPath(), new byte[]{1});
        try {
            ProxyStore.importSubChecked(isolated, original(), Collections.emptyList(), "new yaml");
            fail("YAML failure must not report imported");
        } catch (IOException expected) { assertNotNull(expected.getMessage()); }
        assertTrue(marker.exists());
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(config().toPath())));
    }

    public void testImportSerializationFailureKeepsBothPreviousFiles() throws Exception {
        ProxyStore.saveAllChecked(isolated, Collections.singletonList(original()), Collections.emptyList(), "selected");
        byte[] before = Files.readAllBytes(config().toPath());
        ProxyStore.saveSubYamlChecked(isolated, "sub", "old yaml");
        try {
            ProxyStore.importSubChecked(isolated, original(), Collections.<ProxyEntry>singletonList(null), "new yaml");
            fail("JSON failure must propagate without replacing either file");
        } catch (IOException expected) { assertNotNull(expected.getCause()); }
        assertEquals("old yaml", ProxyStore.subYaml(isolated, "sub"));
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(config().toPath())));
    }

    public void testImportPreservesOtherSubscriptionsAndSelection() throws Exception {
        ProxyStore.Sub other = original(); other.id = "other"; other.name = "other";
        ProxyEntry entry = new ProxyEntry(); entry.name = "other-node"; entry.subName = "other";
        ProxyStore.saveAllChecked(isolated, Collections.singletonList(other), Collections.singletonList(entry), "selected");
        ProxyStore.importSubChecked(isolated, original(), Collections.emptyList(), "new yaml");
        assertEquals(2, ProxyStore.subs(isolated).size());
        assertEquals("other-node", ProxyStore.entries(isolated).get(0).name);
        assertEquals("selected", ProxyStore.selectedId(isolated));
        assertEquals("new yaml", ProxyStore.subYaml(isolated, "sub"));
    }

    public void testRemoveBadJsonDoesNotDeleteYaml() throws Exception {
        ProxyStore.saveSubYamlChecked(isolated, "sub", "old yaml");
        Files.write(config().toPath(), "broken".getBytes(StandardCharsets.UTF_8));
        try { ProxyStore.removeSubChecked(isolated, "sub"); fail("Must fail checked read"); }
        catch (IOException expected) { assertNotNull(expected.getCause()); }
        assertEquals("old yaml", ProxyStore.subYaml(isolated, "sub"));
    }

    public void testRemoveYamlConflictKeepsJsonSubscriptionAndExistingPath() throws Exception {
        ProxyStore.saveAllChecked(isolated, Collections.singletonList(original()), Collections.emptyList(), "selected");
        byte[] before = Files.readAllBytes(config().toPath());
        assertTrue(yaml().mkdir());
        Files.write(new File(yaml(), "marker").toPath(), new byte[]{1});
        try { ProxyStore.removeSubChecked(isolated, "sub"); fail("Directory conflict must be reported"); }
        catch (IOException expected) { assertNotNull(expected.getMessage()); }
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(config().toPath())));
        assertEquals(1, ProxyStore.subs(isolated).size());
        assertTrue(yaml().isDirectory());
        assertTrue(new File(yaml(), "marker").isFile());
    }

    public void testImportUsesFreeNameInsteadOfReplacingNumberedSubscription() throws Exception {
        java.util.List<ProxyStore.Sub> existing = new java.util.ArrayList<>();
        for (String name : java.util.Arrays.asList("Subscription 1", "Subscription 2", "Subscription 4")) {
            ProxyStore.Sub sub = new ProxyStore.Sub();
            sub.id = name; sub.name = name; sub.url = "https://example.invalid/" + name; sub.ts = 10;
            existing.add(sub);
        }
        ProxyStore.saveAllChecked(isolated, existing, Collections.emptyList(), "selected");
        ProxyStore.saveSubYamlChecked(isolated, "Subscription 4", "preserve existing yaml");
        java.util.List<String> names = new java.util.ArrayList<>();
        for (ProxyStore.Sub sub : ProxyStore.startupSnapshotChecked(isolated).subs()) names.add(sub.name);
        ProxySubscriptionName.Allocator allocator = new ProxySubscriptionName.Allocator();
        String newName = allocator.reserve(names.size() + 1L, names,
                ordinal -> "Subscription " + ordinal);
        assertEquals("Subscription 5", newName);

        ProxyStore.Sub imported = new ProxyStore.Sub();
        imported.id = "new"; imported.name = newName;
        imported.url = "https://example.invalid/new"; imported.ts = 20;
        ProxyStore.importSubChecked(isolated, imported, Collections.emptyList(), "new yaml");

        java.util.List<String> after = new java.util.ArrayList<>();
        for (ProxyStore.Sub sub : ProxyStore.startupSnapshotChecked(isolated).subs()) after.add(sub.name);
        assertTrue(after.containsAll(existingNames("Subscription 1", "Subscription 2", "Subscription 4", "Subscription 5")));
        assertEquals("preserve existing yaml", ProxyStore.subYaml(isolated, "Subscription 4"));
        assertEquals("new yaml", ProxyStore.subYaml(isolated, newName));
    }

    private java.util.List<String> existingNames(String... values) {
        return java.util.Arrays.asList(values);
    }

    private ProxyStore.Sub original() {
        ProxyStore.Sub sub = new ProxyStore.Sub();
        sub.id = "id"; sub.name = "sub"; sub.url = "https://example.invalid/sub"; sub.ts = 10;
        return sub;
    }
    private File config() { return new File(directory, "mica_proxies.json"); }
    private File yaml() { return new File(directory, "sub_" + Integer.toHexString("sub".hashCode()) + ".yaml"); }
    private void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        assertTrue("Delete fixture " + file, file.delete());
    }
}
