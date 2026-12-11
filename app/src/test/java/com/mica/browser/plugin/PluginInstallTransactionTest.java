package com.mica.browser.plugin;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.IOException;
import static org.junit.Assert.*;

public final class PluginInstallTransactionTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @Test public void freshInstallPublishesWholeDirectory() throws Exception {
        File payload = tmp.newFolder("payload");
        assertTrue(new File(payload, "new.js").createNewFile());
        File dest = new File(tmp.getRoot(), "installed");
        PluginInstallTransaction.publish(payload, dest, new File(tmp.getRoot(), "backup"));
        assertTrue(new File(dest, "new.js").isFile());
        assertFalse(payload.exists());
    }

    @Test public void updateRetainsCompletePreviousVersionAsBackup() throws Exception {
        File payload = tmp.newFolder("payload");
        File dest = tmp.newFolder("installed");
        File backup = new File(tmp.getRoot(), "backup");
        assertTrue(new File(payload, "new.js").createNewFile());
        assertTrue(new File(dest, "old.js").createNewFile());
        PluginInstallTransaction.publish(payload, dest, backup);
        assertTrue(new File(dest, "new.js").isFile());
        assertFalse(new File(dest, "old.js").exists());
        assertTrue(new File(backup, "old.js").isFile());
    }

    @Test public void failedPublicationRollsBackWithoutCopyingPartialFiles() throws Exception {
        File payload = tmp.newFolder("payload");
        File dest = tmp.newFolder("installed");
        File backup = new File(tmp.getRoot(), "backup");
        assertTrue(new File(dest, "old.js").createNewFile());
        try {
            PluginInstallTransaction.publish(payload, dest, backup,
                    (from, to) -> !from.equals(payload) && from.renameTo(to));
            fail("Expected publish failure");
        } catch (IOException expected) {
            assertTrue(new File(dest, "old.js").isFile());
            assertTrue(payload.isDirectory());
            assertFalse(backup.exists());
        }
    }

    @Test public void failedBackupLeavesOldVersionUntouched() throws Exception {
        File payload = tmp.newFolder("payload");
        File dest = tmp.newFolder("installed");
        assertTrue(new File(dest, "old.js").createNewFile());
        try {
            PluginInstallTransaction.publish(payload, dest, new File(tmp.getRoot(), "backup"),
                    (from, to) -> false);
            fail("Expected backup failure");
        } catch (IOException expected) {
            assertTrue(new File(dest, "old.js").isFile());
            assertTrue(payload.isDirectory());
        }
    }
}
