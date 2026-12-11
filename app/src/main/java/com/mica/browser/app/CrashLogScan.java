package com.mica.browser.app;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;

/** Pure Java directory scan shared by the Android API and isolated filesystem tests. */
final class CrashLogScan {
    final int count;
    final long latestTime;

    private CrashLogScan(int count, long latestTime) {
        this.count = count;
        this.latestTime = latestTime;
    }

    static CrashLogScan scan(File directory) throws IOException {
        try {
            File[] files = directory.listFiles();
            if (files == null) {
                // A never-created log directory is empty; an unreadable/existing path is not.
                if (Files.notExists(directory.toPath())) return new CrashLogScan(0, 0);
                throw new IOException("Cannot list crash log directory: " + directory);
            }
            int count = 0;
            long latestTime = 0;
            for (File file : files) {
                String name = file.getName();
                if (!name.startsWith("crash-") || !name.endsWith(".txt")) continue;
                BasicFileAttributes attributes;
                try {
                    attributes = Files.readAttributes(file.toPath(), BasicFileAttributes.class);
                } catch (NoSuchFileException disappeared) {
                    // Concurrent clear/prune removed this entry, so it is no longer a log to count.
                    continue;
                }
                if (!attributes.isRegularFile()) continue;
                count++;
                long modifiedTime = attributes.lastModifiedTime().toMillis();
                latestTime = count == 1 ? modifiedTime : Math.max(latestTime, modifiedTime);
            }
            return new CrashLogScan(count, latestTime);
        } catch (SecurityException e) {
            throw new IOException("Cannot access crash log directory: " + directory, e);
        }
    }
}
