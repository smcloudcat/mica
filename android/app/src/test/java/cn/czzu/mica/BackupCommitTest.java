package cn.czzu.mica;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class BackupCommitTest {
    private static final class Sink implements BackupCommit.Sink {
        byte[] stored;
        boolean failWriteScripts, failPrefs, failRestore;
        int scriptWrites, prefWrites, restores;
        Map<String,String> lastPrefs;
        @Override public byte[] readScripts() throws Exception { return stored; }
        @Override public void writeScripts(byte[] bytes) throws Exception {
            scriptWrites++;
            if (failWriteScripts) throw new IOException("disk full");
            stored = bytes;
        }
        @Override public void restoreScripts(byte[] previous) throws Exception {
            restores++;
            if (failRestore) throw new IOException("rollback failed");
            stored = previous;
        }
        @Override public boolean writePrefs(Map<String,String> values) throws Exception {
            prefWrites++;
            if (failPrefs) throw new IOException("prefs commit failed");
            lastPrefs = new LinkedHashMap<>(values);
            return true;
        }
    }

    private static Map<String,String> prefs() {
        Map<String,String> values = new LinkedHashMap<>();
        values.put("bookmarks", "[]");
        values.put("history", "[]");
        return values;
    }

    @Test public void commitsScriptsAndPreferencesTogether() {
        Sink sink = new Sink();
        BackupCommit.Result result = BackupCommit.commit(sink, prefs(), "new-scripts".getBytes(StandardCharsets.UTF_8));
        assertTrue(result.ok);
        assertEquals("", result.stage);
        assertFalse(result.rollbackFailed);
        assertNull(result.code);
        assertArrayEquals("new-scripts".getBytes(StandardCharsets.UTF_8), sink.stored);
        assertEquals(1, sink.scriptWrites);
        assertEquals(1, sink.prefWrites);
        assertEquals(0, sink.restores);
        assertEquals("[]", sink.lastPrefs.get("bookmarks"));
    }

    @Test public void scriptsWriteFailureNeverTouchesPreferences() {
        Sink sink = new Sink();
        sink.failWriteScripts = true;
        BackupCommit.Result result = BackupCommit.commit(sink, prefs(), "new-scripts".getBytes(StandardCharsets.UTF_8));
        assertFalse(result.ok);
        assertEquals("scripts", result.stage);
        assertEquals(ActionErrors.Code.DISK_FULL, result.code);
        assertFalse(result.rollbackFailed);
        assertEquals(0, sink.prefWrites);
        assertEquals(0, sink.restores);
        assertNull(sink.stored);
    }

    @Test public void preferencesFailureRestoresPreviousScriptsFile() {
        Sink sink = new Sink();
        sink.stored = "old-scripts".getBytes(StandardCharsets.UTF_8);
        sink.failPrefs = true;
        BackupCommit.Result result = BackupCommit.commit(sink, prefs(), "new-scripts".getBytes(StandardCharsets.UTF_8));
        assertFalse(result.ok);
        assertEquals("prefs", result.stage);
        assertEquals(ActionErrors.Code.SAVE_FAILED, result.code);
        assertFalse(result.rollbackFailed);
        assertEquals(1, sink.restores);
        assertArrayEquals("old-scripts".getBytes(StandardCharsets.UTF_8), sink.stored);
    }

    @Test public void unsuccessfulRollbackIsReportedRatherThanHidden() {
        Sink sink = new Sink();
        sink.stored = "old-scripts".getBytes(StandardCharsets.UTF_8);
        sink.failPrefs = true;
        sink.failRestore = true;
        BackupCommit.Result result = BackupCommit.commit(sink, prefs(), "new-scripts".getBytes(StandardCharsets.UTF_8));
        assertFalse(result.ok);
        assertEquals("prefs", result.stage);
        assertTrue(result.rollbackFailed);
        assertEquals(ActionErrors.Code.ROLLBACK_FAILED, result.code);
        assertEquals(1, sink.restores);
        assertArrayEquals("new-scripts".getBytes(StandardCharsets.UTF_8), sink.stored);
    }

    @Test public void preferencesFailureWithoutNewScriptsNeedsNoRollback() {
        Sink sink = new Sink();
        sink.failPrefs = true;
        BackupCommit.Result result = BackupCommit.commit(sink, prefs(), null);
        assertFalse(result.ok);
        assertEquals("prefs", result.stage);
        assertFalse(result.rollbackFailed);
        assertEquals(0, sink.scriptWrites);
        assertEquals(0, sink.restores);
    }

    @Test public void emptyPlanStillCommitsNothing() {
        Sink sink = new Sink();
        BackupCommit.Result result = BackupCommit.commit(sink, Map.of(), null);
        assertTrue(result.ok);
        assertEquals(0, sink.scriptWrites);
        assertEquals(0, sink.prefWrites);
    }

    @Test public void atomicWriteReplacesFileWithoutLeavingTempsAndRestoreDeletesNewFiles() throws Exception {
        File dir = Files.createTempDirectory("mica-backup-commit-").toFile();
        File target = new File(dir, "userscripts.json");
        try {
            target.createNewFile();
            BackupCommit.writeAtomic(target, "first".getBytes(StandardCharsets.UTF_8));
            BackupCommit.writeAtomic(target, "second".getBytes(StandardCharsets.UTF_8));
            assertEquals("second", new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8));
            assertEquals(1, dir.listFiles().length);

            BackupCommit.restoreFile(target, null);
            assertFalse(target.exists());
            assertEquals(0, dir.listFiles().length);

            BackupCommit.restoreFile(target, "restored".getBytes(StandardCharsets.UTF_8));
            assertEquals("restored", new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8));
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File file : files) file.delete();
            dir.delete();
        }
    }

    @Test public void atomicWriteFailureLeavesExistingContentAndNoTemporaryFile() throws Exception {
        File dir = Files.createTempDirectory("mica-backup-commit-").toFile();
        File occupied = new File(dir, "target-is-directory");
        assertTrue(occupied.mkdir());
        File marker = new File(occupied, "keep");
        assertTrue(marker.createNewFile());
        try {
            try {
                BackupCommit.writeAtomic(occupied, "x".getBytes(StandardCharsets.UTF_8));
                fail("expected atomic write into a directory to fail");
            } catch (IOException expected) { /* Directory target cannot be replaced by a file. */ }
            assertTrue(occupied.isDirectory());
            assertTrue(marker.isFile());
            assertEquals(0, dir.listFiles(path -> path.getName().contains(".txn")).length);
            // Reading a directory as a "script file" must also fail rather than pretend it was empty.
            try { BackupCommit.readFile(occupied); fail("directory was read as scripts"); }
            catch (IOException expected) { /* Not a regular file. */ }
            assertNull(BackupCommit.readFile(new File(dir, "missing.json")));
        } finally {
            marker.delete();
            occupied.delete();
            dir.delete();
        }
    }
}
