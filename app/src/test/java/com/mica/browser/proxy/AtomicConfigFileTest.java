package com.mica.browser.proxy;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import static org.junit.Assert.*;

public final class AtomicConfigFileTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void partialWriteFailureKeepsOldBytes() throws Exception { failure("write"); }
    @Test public void closeFailureKeepsOldBytes() throws Exception { failure("close"); }
    @Test public void renameFailureKeepsOldBytes() throws Exception { failure("rename"); }

    private void failure(String point) throws Exception {
        File target = folder.newFile("config.json");
        byte[] original = "complete old configuration".getBytes(StandardCharsets.UTF_8);
        Files.write(target.toPath(), original);
        int[] replacements = {0};
        AtomicConfigFile.Operations operations = new AtomicConfigFile.Operations() {
            @Override public OutputStream open(File staging) throws IOException {
                return new FilterOutputStream(AtomicConfigFile.SYSTEM.open(staging)) {
                    @Override public void write(byte[] data) throws IOException {
                        if (point.equals("write")) {
                            out.write(data, 0, 3);
                            throw new IOException("injected partial write failure");
                        }
                        out.write(data);
                    }
                    @Override public void close() throws IOException {
                        super.close();
                        if (point.equals("close")) throw new IOException("injected close failure");
                    }
                };
            }
            @Override public void replace(File staging, File live) throws IOException {
                replacements[0]++;
                throw new IOException("injected rename failure");
            }
        };
        try {
            AtomicConfigFile.write(target, "replacement data".getBytes(StandardCharsets.UTF_8), operations);
            fail("Failure must propagate");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains(point));
        }
        assertArrayEquals(original, Files.readAllBytes(target.toPath()));
        assertEquals(point.equals("rename") ? 1 : 0, replacements[0]);
        assertEquals("No abandoned staging files", 1, folder.getRoot().list().length);
    }

    @Test public void successReplacesCompleteFileAndCleansStaging() throws Exception {
        File target = folder.newFile("config.json");
        Files.write(target.toPath(), "old".getBytes(StandardCharsets.UTF_8));
        byte[] next = "complete replacement".getBytes(StandardCharsets.UTF_8);
        AtomicConfigFile.write(target, next);
        assertArrayEquals(next, Files.readAllBytes(target.toPath()));
        assertEquals(1, folder.getRoot().list().length);
    }
}
