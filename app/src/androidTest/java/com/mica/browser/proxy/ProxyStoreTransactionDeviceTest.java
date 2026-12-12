package com.mica.browser.proxy;

import android.content.Context;
import android.content.ContextWrapper;
import android.test.InstrumentationTestCase;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.UUID;

/** Store integration tests use a fresh target-cache directory, never user proxy state. */
@SuppressWarnings("deprecation")
public final class ProxyStoreTransactionDeviceTest extends InstrumentationTestCase {
    private File directory;
    private Context isolated;

    @Override protected void setUp() throws Exception {
        super.setUp();
        directory = new File(getInstrumentation().getTargetContext().getCacheDir(),
                "proxy-tx-device-" + UUID.randomUUID());
        assertTrue(directory.mkdir());
        isolated = new ContextWrapper(getInstrumentation().getTargetContext()) {
            @Override public File getFilesDir() { return directory; }
        };
    }

    @Override protected void tearDown() throws Exception {
        try { deleteTree(directory); } finally { super.tearDown(); }
    }

    public void testProxyStoreReadRecoversInterruptedYamlAndJsonCommit() throws Exception {
        ProxyStore.Sub sub = new ProxyStore.Sub();
        sub.id = "id"; sub.name = "sub"; sub.url = "https://example.invalid/sub"; sub.ts = 1;
        ProxyStore.saveAllChecked(isolated, Collections.singletonList(sub), Collections.emptyList(), "old-selected");
        ProxyStore.saveSubYamlChecked(isolated, "sub", "old-yaml");
        byte[] oldJson = Files.readAllBytes(new File(directory, "mica_proxies.json").toPath());
        ProxyStore.setSelectedChecked(isolated, "new-selected");
        byte[] newJson = Files.readAllBytes(new File(directory, "mica_proxies.json").toPath());
        String yamlName = yamlName();
        File journal = new File(directory, ProxyStoreTransaction.TRANSACTION_DIR);
        assertTrue(journal.mkdir());
        write(journal, "new-0", new String(newJson, StandardCharsets.UTF_8));
        write(journal, "new-1", "new-yaml");
        Files.write(new File(journal, "old-0").toPath(), oldJson);
        write(journal, "old-1", "old-yaml");
        writeManifest(journal, "mica_proxies.json", true, yamlName, true);
        write(journal, "state", "prepared");
        write(yamlName, "new-yaml");

        assertEquals("old-selected", ProxyStore.selectedId(isolated));
        assertEquals("old-yaml", ProxyStore.subYamlChecked(isolated, "sub"));
        assertFalse(journal.exists());
    }

    public void testProxyStoreReadKeepsCommittedYamlAndJson() throws Exception {
        ProxyStore.Sub sub = new ProxyStore.Sub();
        sub.id = "id"; sub.name = "sub"; sub.url = "https://example.invalid/sub"; sub.ts = 1;
        ProxyStore.saveAllChecked(isolated, Collections.singletonList(sub), Collections.emptyList(), "old-selected");
        ProxyStore.saveSubYamlChecked(isolated, "sub", "old-yaml");
        byte[] oldJson = Files.readAllBytes(new File(directory, "mica_proxies.json").toPath());
        ProxyStore.setSelectedChecked(isolated, "new-selected");
        byte[] newJson = Files.readAllBytes(new File(directory, "mica_proxies.json").toPath());
        String yamlName = yamlName();
        write(yamlName, "new-yaml");
        File journal = new File(directory, ProxyStoreTransaction.TRANSACTION_DIR);
        assertTrue(journal.mkdir());
        Files.write(new File(journal, "new-0").toPath(), newJson);
        write(journal, "new-1", "new-yaml");
        Files.write(new File(journal, "old-0").toPath(), oldJson);
        write(journal, "old-1", "old-yaml");
        writeManifest(journal, "mica_proxies.json", true, yamlName, true);
        write(journal, "state", "committed");

        assertEquals("new-yaml", ProxyStore.subYamlChecked(isolated, "sub"));
        assertEquals("new-selected", ProxyStore.selectedId(isolated));
        assertFalse(journal.exists());
    }

    private String yamlName() {
        return "sub_" + Integer.toHexString("sub".hashCode()) + ".yaml";
    }
    private void writeManifest(File journal, String first, boolean firstExisted,
            String second, boolean secondExisted) throws Exception {
        File manifest = new File(journal, "manifest.bin");
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(new FileOutputStream(manifest))) {
            out.writeInt(0x4d505458); out.writeInt(1);
            out.writeUTF(first); out.writeBoolean(firstExisted);
            out.writeUTF(second); out.writeBoolean(secondExisted);
        }
    }
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private void write(String name, String value) throws Exception { write(directory, name, value); }
    private void write(File parent, String name, String value) throws Exception {
        Files.write(new File(parent, name).toPath(), bytes(value));
    }
    private String text(String name) throws Exception {
        return new String(Files.readAllBytes(new File(directory, name).toPath()), StandardCharsets.UTF_8);
    }
    private void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        assertTrue("Delete fixture " + file, file.delete());
    }
}
