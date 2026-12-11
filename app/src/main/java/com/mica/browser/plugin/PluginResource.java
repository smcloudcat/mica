package com.mica.browser.plugin;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Files referenced by a plugin manifest are confined to that plugin's directory. */
public final class PluginResource {
    public static final int MAX_BYTES = 1024 * 1024;

    private PluginResource() {}

    /** Empty references are optional; nonempty references must identify a bounded regular file. */
    public static File resolve(File root, String reference) throws IOException {
        if (reference == null) throw new IOException("Null plugin resource reference");
        if (reference.isEmpty()) return null;
        if (root == null || reference.indexOf('\\') >= 0 || reference.indexOf(':') >= 0
                || reference.indexOf('\0') >= 0 || new File(reference).isAbsolute()) {
            throw new IOException("Invalid plugin resource path");
        }
        File canonicalRoot = root.getCanonicalFile();
        File resource = new File(canonicalRoot, reference).getCanonicalFile();
        String prefix = canonicalRoot.getPath() + File.separator;
        if (!canonicalRoot.isDirectory() || !resource.getPath().startsWith(prefix)
                || !resource.isFile()) {
            throw new IOException("Plugin resource is not a file within its directory");
        }
        if (resource.length() > MAX_BYTES) throw new IOException("Plugin resource exceeds size limit");
        return resource;
    }

    /** Call before replacing an installed plugin so invalid packages cannot remove its old version. */
    public static void validate(File root, String js, String css) throws IOException {
        resolve(root, js);
        resolve(root, css);
    }

    static void validate(File root, String js, String css, PluginImportBudget.Deadline deadline)
            throws IOException {
        deadline.check();
        resolve(root, js);
        deadline.check();
        resolve(root, css);
        deadline.check();
    }

    public static String read(File root, String reference) throws IOException {
        File resource = resolve(root, reference);
        if (resource == null) return "";
        try (InputStream in = new FileInputStream(resource)) {
            return readBounded(in);
        }
    }

    /** Enforce the limit while reading too: file length can change after validation. */
    static String readBounded(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) != -1) {
            if (count > MAX_BYTES - out.size()) {
                throw new IOException("Plugin resource exceeds size limit");
            }
            out.write(buffer, 0, count);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
