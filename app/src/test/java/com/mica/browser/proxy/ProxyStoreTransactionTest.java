package com.mica.browser.proxy;

import org.junit.Rule;
import org.junit.Test;
import org.junit.Assume;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import static org.junit.Assert.*;

public final class ProxyStoreTransactionTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void completedCommitReplacesBothFiles() throws Exception {
        File root = folder.newFolder();
        write(root, "mica_proxies.json", "old-json");
        write(root, "sub_1.yaml", "old-yaml");
        ProxyStoreTransaction.commit(root, "mica_proxies.json", bytes("new-json"),
                "sub_1.yaml", bytes("new-yaml"), null);
        ProxyStoreTransaction.recover(root);
        assertEquals("new-json", read(root, "mica_proxies.json"));
        assertEquals("new-yaml", read(root, "sub_1.yaml"));
        assertFalse(new File(root, ProxyStoreTransaction.TRANSACTION_DIR).exists());
    }

    @Test public void interruptionAfterYamlRestoresPreviousPairOnRecovery() throws Exception {
        File root = folder.newFolder();
        write(root, "mica_proxies.json", "old-json");
        write(root, "sub_1.yaml", "old-yaml");
        try {
            ProxyStoreTransaction.commit(root, "mica_proxies.json", bytes("new-json"),
                    "sub_1.yaml", bytes("new-yaml"), new CrashAfter("yaml"));
            fail("Expected simulated process interruption");
        } catch (SimulatedCrash expected) { }
        assertEquals("new-yaml", read(root, "sub_1.yaml"));
        assertEquals("old-json", read(root, "mica_proxies.json"));
        ProxyStoreTransaction.recover(root);
        assertEquals("old-json", read(root, "mica_proxies.json"));
        assertEquals("old-yaml", read(root, "sub_1.yaml"));
        assertFalse(new File(root, ProxyStoreTransaction.TRANSACTION_DIR).exists());
    }

    @Test public void interruptionAfterBothWritesButBeforeCommitRollsBackIdempotently() throws Exception {
        File root = folder.newFolder();
        write(root, "mica_proxies.json", "old-json");
        write(root, "sub_1.yaml", "old-yaml");
        try {
            ProxyStoreTransaction.commit(root, "mica_proxies.json", bytes("new-json"),
                    "sub_1.yaml", bytes("new-yaml"), new CrashAfter("json"));
            fail("Expected simulated process interruption");
        } catch (SimulatedCrash expected) { }
        ProxyStoreTransaction.recover(root);
        ProxyStoreTransaction.recover(root);
        assertEquals("old-json", read(root, "mica_proxies.json"));
        assertEquals("old-yaml", read(root, "sub_1.yaml"));
    }

    @Test public void interruptionAfterCommitMarkerKeepsNewPair() throws Exception {
        File root = folder.newFolder();
        write(root, "mica_proxies.json", "old-json");
        write(root, "sub_1.yaml", "old-yaml");
        try {
            ProxyStoreTransaction.commit(root, "mica_proxies.json", bytes("new-json"),
                    "sub_1.yaml", bytes("new-yaml"), new CrashAfter("committed"));
            fail("Expected simulated process interruption");
        } catch (SimulatedCrash expected) { }
        ProxyStoreTransaction.recover(root);
        assertEquals("new-json", read(root, "mica_proxies.json"));
        assertEquals("new-yaml", read(root, "sub_1.yaml"));
        assertFalse(new File(root, ProxyStoreTransaction.TRANSACTION_DIR).exists());
    }

    @Test public void rollbackRestoresPreviouslyAbsentFiles() throws Exception {
        File root = folder.newFolder();
        try {
            ProxyStoreTransaction.commit(root, "mica_proxies.json", bytes("new-json"),
                    "sub_1.yaml", bytes("new-yaml"), new CrashAfter("yaml"));
            fail("Expected simulated process interruption");
        } catch (SimulatedCrash expected) { }
        ProxyStoreTransaction.recover(root);
        assertFalse(new File(root, "mica_proxies.json").exists());
        assertFalse(new File(root, "sub_1.yaml").exists());
    }

    @Test public void symlinkTargetIsRejectedWithoutFollowingIt() throws Exception {
        File root = folder.newFolder();
        File outside = folder.newFolder("outside");
        File outsideJson = new File(outside, "mica_proxies.json");
        write(outside, outsideJson.getName(), "outside-data");
        try {
            Files.createSymbolicLink(new File(root, "mica_proxies.json").toPath(), outsideJson.toPath());
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException unavailable) {
            Assume.assumeNoException("Symbolic links unavailable on this host", unavailable);
        }
        try {
            ProxyStoreTransaction.commit(root, "mica_proxies.json", bytes("new-json"),
                    "sub_1.yaml", bytes("new-yaml"), null);
            fail("Expected symbolic target rejection");
        } catch (java.io.IOException expected) { }
        assertEquals("outside-data", read(outside, outsideJson.getName()));
    }

    @Test public void transactionPathMustBeDirectory() throws Exception {
        File root = folder.newFolder();
        write(root, ProxyStoreTransaction.TRANSACTION_DIR, "do not replace");
        try {
            ProxyStoreTransaction.recover(root);
            fail("Expected non-directory transaction path rejection");
        } catch (java.io.IOException expected) { }
        assertEquals("do not replace", read(root, ProxyStoreTransaction.TRANSACTION_DIR));
    }

    @Test public void malformedPreparedManifestDoesNotEscapeRoot() throws Exception {
        File root = folder.newFolder();
        File journal = new File(root, ProxyStoreTransaction.TRANSACTION_DIR);
        assertTrue(journal.mkdir());
        write(journal, "state", "prepared");
        write(journal, "manifest.bin", "not a valid manifest");
        try {
            ProxyStoreTransaction.recover(root);
            fail("Expected invalid manifest rejection");
        } catch (java.io.IOException expected) { }
        assertTrue(journal.exists());
    }

    private static final class SimulatedCrash extends RuntimeException { }
    private static final class CrashAfter implements ProxyStoreTransaction.CrashHook {
        private final String point;
        CrashAfter(String point) { this.point = point; }
        @Override public void afterPrepared() { crash("prepared"); }
        @Override public void afterYaml() { crash("yaml"); }
        @Override public void afterJson() { crash("json"); }
        @Override public void afterCommitted() { crash("committed"); }
        private void crash(String actual) { if (point.equals(actual)) throw new SimulatedCrash(); }
    }

    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static void write(File root, String name, String value) throws Exception {
        Files.write(new File(root, name).toPath(), bytes(value));
    }
    private static String read(File root, String name) throws Exception {
        return new String(Files.readAllBytes(new File(root, name).toPath()), StandardCharsets.UTF_8);
    }
}
