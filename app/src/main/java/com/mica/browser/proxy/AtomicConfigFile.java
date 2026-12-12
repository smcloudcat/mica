package com.mica.browser.proxy;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** Single-file replacement only: never delete/truncate the live file before commit. */
final class AtomicConfigFile {
    interface Operations {
        OutputStream open(File staging) throws IOException;
        void replace(File staging, File target) throws IOException;
    }

    static final Operations SYSTEM = new Operations() {
        @Override public OutputStream open(File staging) throws IOException {
            return new FileOutputStream(staging);
        }
        @Override public void replace(File staging, File target) throws IOException {
            // No non-atomic fallback: unsupported filesystems must report failure.
            Files.move(staging.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        }
    };

    private AtomicConfigFile() {}

    static void write(File target, byte[] bytes) throws IOException {
        write(target, bytes, SYSTEM);
    }

    static void write(File target, byte[] bytes, Operations operations) throws IOException {
        File staging = File.createTempFile(target.getName() + ".", ".pending", target.getParentFile());
        try {
            // A close failure is a write failure; replacement is deliberately outside this block.
            try (OutputStream out = operations.open(staging)) {
                out.write(bytes);
                out.flush();
            }
            operations.replace(staging, target);
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(staging.toPath());
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }
}
