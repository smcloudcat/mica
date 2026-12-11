package com.mica.browser.app;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class CrashLogScanTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void emptyDirectoryHasZeroSummary() throws IOException {
        CrashLogScan result = CrashLogScan.scan(temporary.newFolder());
        assertEquals(0, result.count);
        assertEquals(0, result.latestTime);
    }

    @Test public void missingDirectoryHasZeroSummary() {
        File missing = new File(temporary.getRoot(), "not-created");
        try {
            CrashLogScan result = CrashLogScan.scan(missing);
            assertEquals(0, result.count);
            assertEquals(0, result.latestTime);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test public void countsOnlyRegularLogsAndTakesMaximumTime() throws IOException {
        File root = temporary.newFolder();
        log(root, "crash-middle.txt", 20000);
        log(root, "crash-newest.txt", 30000);
        log(root, "crash-oldest.txt", 10000);
        log(root, "other.txt", 90000);
        log(root, "crash-wrong.json", 90000);
        Files.createDirectory(new File(root, "crash-directory.txt").toPath());
        CrashLogScan result = CrashLogScan.scan(root);
        assertEquals(3, result.count);
        assertEquals(30000, result.latestTime);
    }

    @Test public void existingNonDirectoryIsAnError() throws IOException {
        File file = temporary.newFile();
        assertThrows(IOException.class, () -> CrashLogScan.scan(file));
    }

    @Test public void failedListingIsNotReportedAsEmpty() {
        File unreadable = new File(temporary.getRoot(), "denied") {
            @Override public File[] listFiles() { return null; }
            @Override public java.nio.file.Path toPath() { return temporary.getRoot().toPath(); }
        };
        assertThrows(IOException.class, () -> CrashLogScan.scan(unreadable));
    }

    @Test public void securityFailureIsReportedAsIoError() {
        File denied = new File(temporary.getRoot(), "denied") {
            @Override public File[] listFiles() { throw new SecurityException("denied"); }
        };
        IOException error = assertThrows(IOException.class, () -> CrashLogScan.scan(denied));
        assertEquals(SecurityException.class, error.getCause().getClass());
    }

    @Test public void listsExactlyOnceAndDoesNotSortEntries() throws IOException {
        File root = temporary.newFolder();
        File first = log(root, "crash-old.txt", 10000);
        File second = log(root, "crash-new.txt", 30000);
        File[] entries = {first, second};
        int[] calls = {0};
        File directory = new File(root.getPath()) {
            @Override public File[] listFiles() {
                calls[0]++;
                return entries;
            }
        };
        CrashLogScan result = CrashLogScan.scan(directory);
        assertEquals(1, calls[0]);
        assertEquals(first, entries[0]);
        assertEquals(second, entries[1]);
        assertEquals(2, result.count);
        assertEquals(30000, result.latestTime);
    }

    @Test public void concurrentlyDeletedEntryIsSkipped() throws IOException {
        File root = temporary.newFolder();
        File vanished = new File(root, "crash-deleted.txt");
        File retained = log(root, "crash-kept.txt", 10000);
        File directory = new File(root.getPath()) {
            @Override public File[] listFiles() { return new File[]{vanished, retained}; }
        };
        CrashLogScan result = CrashLogScan.scan(directory);
        assertEquals(1, result.count);
        assertEquals(10000, result.latestTime);
    }

    private static File log(File root, String name, long time) throws IOException {
        File file = new File(root, name);
        Files.createFile(file.toPath());
        Files.setLastModifiedTime(file.toPath(), FileTime.fromMillis(time));
        return file;
    }
}
