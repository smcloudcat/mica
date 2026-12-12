package com.mica.browser.plugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;

/** Seed-only publication; no preferences or user-import transaction state is touched. */
final class BuiltinSeedTransaction {
    interface Builder { void build(File payload) throws Exception; }
    interface Mover { void move(File source, File target) throws IOException; }
    private BuiltinSeedTransaction() { }

    static void move(File source, File target) throws IOException {
        // Fail rather than degrade to delete/copy into live files on unsupported filesystems.
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    static void prepare(File staging) throws IOException {
        if (Files.isSymbolicLink(staging.toPath())) throw new IOException("Invalid builtin staging root");
        Files.createDirectories(staging.toPath());
        File[] abandoned = staging.listFiles();
        if (abandoned == null) throw new IOException("Cannot enumerate builtin seed staging");
        for (File entry : abandoned) remove(entry);
    }

    static void seed(File staging, File destination, Builder builder) throws Exception {
        seed(staging, destination, builder, BuiltinSeedTransaction::move);
    }

    static void seed(File staging, File destination, Builder builder, Mover mover) throws Exception {
        File work = Files.createTempDirectory(staging.toPath(), "seed-").toFile();
        Throwable failure = null;
        try {
            File payload = new File(work, "payload");
            Files.createDirectory(payload.toPath());
            builder.build(payload); // Includes manifest normalization and complete resource validation.
            if (!Files.exists(destination.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(destination.getParentFile().toPath());
                mover.move(payload, destination);
            } else {
                if (Files.isSymbolicLink(destination.toPath()) || !destination.isDirectory())
                    throw new IOException("Invalid builtin destination");
                File[] files = payload.listFiles();
                if (files == null) throw new IOException("Cannot enumerate builtin payload");
                // Only fill absent resources. Nonempty legacy truncation cannot be distinguished
                // from intentional user changes and must not be silently overwritten.
                for (File file : files) {
                    if ("manifest.json".equals(file.getName())) continue;
                    File target = new File(destination, file.getName());
                    if (!Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) mover.move(file, target);
                }
                mover.move(new File(payload, "manifest.json"), new File(destination, "manifest.json"));
            }
        } catch (Exception | Error thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            try { remove(work); }
            catch (IOException cleanup) {
                if (failure != null) failure.addSuppressed(cleanup);
                else throw cleanup;
            }
        }
    }

    /** Never traverse symlinks, including crash leftovers in the dedicated staging root. */
    static void remove(File file) throws IOException {
        try {
            if (Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                File[] children = file.listFiles();
                if (children == null) throw new IOException("Cannot enumerate builtin seed cleanup");
                for (File child : children) remove(child);
            }
            Files.deleteIfExists(file.toPath());
        } catch (SecurityException denied) {
            throw new IOException("Cannot access builtin seed cleanup", denied);
        }
    }
}
