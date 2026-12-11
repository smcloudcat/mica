package com.mica.browser.plugin;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Import limits are measured on bytes actually read, never ZIP header size claims. */
public final class PluginImportBudget {
    public static final int MAX_INPUT_BYTES = 8 * 1024 * 1024;
    public static final int MAX_FILE_BYTES = 1024 * 1024;
    public static final int MAX_MANIFEST_BYTES = 64 * 1024;
    public static final int MAX_TOTAL_BYTES = 8 * 1024 * 1024;
    public static final int MAX_ENTRIES = 256;

    private PluginImportBudget() {}

    /** Does not close the caller's stream. Limit + 1 is an error, not truncated success. */
    public static byte[] readInput(InputStream in) throws IOException {
        return readBytes(in, MAX_INPUT_BYTES, "Plugin input exceeds limit");
    }

    public static String readText(InputStream in) throws IOException {
        return new String(readBytes(in, MAX_FILE_BYTES, "Plugin text exceeds limit"),
                StandardCharsets.UTF_8);
    }

    public static String readManifest(InputStream in) throws IOException {
        return new String(readBytes(in, MAX_MANIFEST_BYTES, "Plugin manifest exceeds limit"),
                StandardCharsets.UTF_8);
    }

    static void validateManifest(String text) throws IOException {
        validateText(text, MAX_MANIFEST_BYTES, "Plugin manifest exceeds limit");
    }

    static void validateText(String text) throws IOException {
        validateText(text, MAX_FILE_BYTES, "Plugin text exceeds limit");
    }

    private static void validateText(String text, int max, String message) throws IOException {
        // Check chars first so encoding cannot allocate unbounded temporary memory.
        if (text.length() > max || text.getBytes(StandardCharsets.UTF_8).length > max) {
            throw new IOException(message);
        }
    }

    private static byte[] readBytes(InputStream in, int max, String message) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        InputStream bounded = new LimitedInput(in, max, message);
        byte[] buffer = new byte[8192];
        int count;
        while ((count = readProgress(bounded, buffer)) != -1) out.write(buffer, 0, count);
        return out.toByteArray();
    }

    /** Owns the new stage on failure; only a complete payload may reach the consent flow. */
    static File stageZip(InputStream in, File stage) throws IOException {
        try {
            File payload = new File(stage, "payload");
            if (!payload.mkdir()) throw new IOException("Cannot create payload directory");
            extract(in, payload);
            return payload;
        } catch (IOException | RuntimeException failure) {
            try { deleteTree(stage); }
            catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private static void extract(InputStream in, File root) throws IOException {
        LimitedInput raw = new LimitedInput(in, MAX_INPUT_BYTES, "Plugin input exceeds limit");
        try (ZipInputStream zip = new ZipInputStream(raw)) {
            String prefix = root.getCanonicalPath() + File.separator;
            byte[] buffer = new byte[8192];
            long total = 0;
            int entries = 0;
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > MAX_ENTRIES) throw new IOException("Too many ZIP entries");
                String name = entry.getName();
                if (name.contains("..") || name.startsWith("/") || name.contains("\\")
                        || name.contains(":") || name.indexOf('\0') >= 0) {
                    throw new IOException("Unsafe ZIP path");
                }
                File target = new File(root, name);
                if (!target.getCanonicalPath().startsWith(prefix)) {
                    throw new IOException("ZIP entry escapes staging directory");
                }
                if (entry.isDirectory()) {
                    // closeEntry/getNextEntry would silently inflate and discard directory data.
                    if (readProgress(zip, buffer) != -1) throw new IOException("ZIP directory contains data");
                    if (!target.isDirectory() && !target.mkdirs()) throw new IOException("Cannot create ZIP directory");
                    continue;
                }
                File parent = target.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create ZIP directory");
                try (OutputStream out = new FileOutputStream(target)) {
                    int count;
                    long size = 0;
                    while ((count = readProgress(zip, buffer)) != -1) {
                        size += count;
                        total += count;
                        if (size > MAX_FILE_BYTES) throw new IOException("ZIP file exceeds limit");
                        if (total > MAX_TOTAL_BYTES) throw new IOException("ZIP expanded data exceeds limit");
                        out.write(buffer, 0, count);
                    }
                }
            }
            // ZIP parsing stops at the central directory. Count the remaining input too,
            // including padding/trailing garbage; inflater read-ahead is already counted.
            while (readProgress(raw, buffer) != -1) { /* count only */ }
        }
    }

    private static int readProgress(InputStream in, byte[] buffer) throws IOException {
        int count = in.read(buffer);
        if (count != 0) return count;
        int value = in.read();
        if (value == -1) return -1;
        buffer[0] = (byte) value;
        return 1;
    }

    private static void deleteTree(File file) throws IOException {
        IOException failure = null;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) {
            try { deleteTree(child); }
            catch (IOException cleanup) {
                if (failure == null) failure = cleanup;
                else failure.addSuppressed(cleanup);
            }
        }
        if (file.exists() && !file.delete()) {
            IOException cleanup = new IOException("Cannot clean plugin stage: " + file);
            if (failure == null) failure = cleanup;
            else failure.addSuppressed(cleanup);
        }
        if (failure != null) throw failure;
    }

    private static final class LimitedInput extends FilterInputStream {
        private final long max;
        private final String message;
        private long count;

        LimitedInput(InputStream in, long max, String message) {
            super(in);
            this.max = max;
            this.message = message;
        }

        @Override public int read() throws IOException {
            int value = in.read();
            if (value != -1 && ++count > max) throw new IOException(message);
            return value;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            int requested = (int) Math.min((long) length, max - count + 1);
            int n = in.read(buffer, offset, requested);
            if (n > 0) {
                count += n;
                if (count > max) throw new IOException(message);
            }
            return n;
        }
    }
}
