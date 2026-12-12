package com.mica.browser.plugin;

import org.junit.Test;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import static org.junit.Assert.*;

public final class BuiltinSeedTransactionTest {
    @Test public void partialCopyOrCloseFailureNeverPublishesAndNextAttemptSucceeds() throws Exception {
        File root = Files.createTempDirectory("builtin-seed-test").toFile();
        try {
            File staging = new File(root, "staging"), live = new File(root, "plugins/builtin-test");
            BuiltinSeedTransaction.prepare(staging);
            for (String failure : new String[]{"read", "close"}) {
                try {
                    BuiltinSeedTransaction.seed(staging, live, payload -> {
                        try (java.io.InputStream input = new java.io.ByteArrayInputStream(new byte[]{1}) {
                            @Override public int read(byte[] bytes, int offset, int length) {
                                if (failure.equals("read")) throw new IllegalStateException("synthetic read failure");
                                return super.read(bytes, offset, length);
                            }
                            @Override public void close() throws IOException {
                                if (failure.equals("close")) throw new IOException("synthetic close failure");
                            }
                        }) {
                            write(payload, "main.js", "partial");
                            try { input.read(new byte[8]); }
                            catch (IllegalStateException broken) { throw new IOException(broken.getMessage(), broken); }
                        }
                    });
                    fail("Must reject incomplete payload");
                } catch (IOException expected) { assertTrue(expected.getMessage().contains(failure)); }
                assertFalse(live.exists());
                assertEquals(0, staging.list().length);
            }
            BuiltinSeedTransaction.seed(staging, live, BuiltinSeedTransactionTest::build);
            assertEquals("complete", read(live, "main.js"));
            assertEquals("new manifest", read(live, "manifest.json"));
        } finally { BuiltinSeedTransaction.remove(root); }
    }

    @Test public void existingCodeIsPreservedAndMissingResourcesAreFilled() throws Exception {
        File root = Files.createTempDirectory("builtin-seed-existing").toFile();
        try {
            File staging = new File(root, "staging"), live = new File(root, "live");
            BuiltinSeedTransaction.prepare(staging);
            assertTrue(live.mkdir());
            write(live, "main.js", "user modification or legacy truncation");
            write(live, "manifest.json", "old manifest");
            BuiltinSeedTransaction.seed(staging, live, BuiltinSeedTransactionTest::build);
            assertEquals("user modification or legacy truncation", read(live, "main.js"));
            assertEquals("complete css", read(live, "style.css"));
            assertEquals("new manifest", read(live, "manifest.json"));
        } finally { BuiltinSeedTransaction.remove(root); }
    }

    @Test public void failedManifestMoveLeavesOldBytesAndRetryWorks() throws Exception {
        File root = Files.createTempDirectory("builtin-seed-move").toFile();
        try {
            File staging = new File(root, "staging"), live = new File(root, "live");
            BuiltinSeedTransaction.prepare(staging);
            assertTrue(live.mkdir());
            byte[] previous = new byte[]{0, 1, (byte) 0xff, 13, 10, 7};
            Files.write(new File(live, "manifest.json").toPath(), previous);
            try {
                BuiltinSeedTransaction.seed(staging, live, BuiltinSeedTransactionTest::build, (from, to) -> {
                    if (to.getName().equals("manifest.json")) throw new IOException("synthetic move denial");
                    BuiltinSeedTransaction.move(from, to);
                });
                fail("Must propagate publication failure");
            } catch (IOException expected) { assertTrue(expected.getMessage().contains("denial")); }
            assertArrayEquals(previous, Files.readAllBytes(new File(live, "manifest.json").toPath()));
            assertEquals(0, staging.list().length);
            BuiltinSeedTransaction.seed(staging, live, BuiltinSeedTransactionTest::build);
            assertEquals("new manifest", read(live, "manifest.json"));
        } finally { BuiltinSeedTransaction.remove(root); }
    }

    @Test public void failedFirstPublishLeavesNoLiveDirectory() throws Exception {
        File root = Files.createTempDirectory("builtin-seed-publish").toFile();
        try {
            File staging = new File(root, "staging"), live = new File(root, "live");
            BuiltinSeedTransaction.prepare(staging);
            try {
                BuiltinSeedTransaction.seed(staging, live, BuiltinSeedTransactionTest::build,
                        (from, to) -> { throw new IOException("synthetic rename failure"); });
                fail("Must propagate rename failure");
            } catch (IOException expected) { assertTrue(expected.getMessage().contains("rename")); }
            assertFalse(live.exists());
            assertEquals(0, staging.list().length);
        } finally { BuiltinSeedTransaction.remove(root); }
    }

    @Test public void prepareRemovesCrashLeftoversOnlyInsideDedicatedRoot() throws Exception {
        File root = Files.createTempDirectory("builtin-seed-crash").toFile();
        try {
            File staging = new File(root, "staging"), leftover = new File(staging, "seed-crashed/payload");
            assertTrue(leftover.mkdirs());
            write(leftover, "main.js", "partial");
            write(root, "unrelated", "preserve");
            BuiltinSeedTransaction.prepare(staging);
            assertEquals(0, staging.list().length);
            assertEquals("preserve", read(root, "unrelated"));
        } finally { BuiltinSeedTransaction.remove(root); }
    }

    private static void build(File payload) throws Exception {
        write(payload, "manifest.json", "new manifest");
        write(payload, "main.js", "complete");
        write(payload, "style.css", "complete css");
    }
    private static void write(File parent, String name, String value) throws IOException {
        Files.write(new File(parent, name).toPath(), value.getBytes(StandardCharsets.UTF_8));
    }
    private static String read(File parent, String name) throws IOException {
        return new String(Files.readAllBytes(new File(parent, name).toPath()), StandardCharsets.UTF_8);
    }
}
