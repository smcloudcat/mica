package com.mica.browser.proxy;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardCopyOption;

/**
 * Recoverable two-file commit for the JSON index and a subscription YAML file.
 * Provides process-crash consistency, not a power-loss durability guarantee.
 */
final class ProxyStoreTransaction {
    static final String TRANSACTION_DIR = ".proxy-store-transaction";
    private static final String MANIFEST = "manifest.bin";
    private static final String STATE = "state";
    private static final String PREPARED = "prepared";
    private static final String COMMITTED = "committed";
    private static final String ROLLED_BACK = "rolled-back";
    private static final int MAGIC = 0x4d505458;
    private static final int VERSION = 1;

    interface CrashHook {
        void afterPrepared();
        void afterYaml();
        void afterJson();
        void afterCommitted();
    }

    private static final class Manifest {
        String first;
        boolean firstExisted;
        String second;
        boolean secondExisted;
    }

    private ProxyStoreTransaction() {}

    static void commit(File root, String jsonName, byte[] json, String yamlName, byte[] yaml,
            CrashHook hook) throws IOException {
        validateTargetPair(jsonName, yamlName);
        if (json == null) throw new IOException("Invalid transaction content");
        File journal = new File(root, TRANSACTION_DIR);
        if (Files.isSymbolicLink(journal.toPath())) {
            throw new IOException("Proxy transaction directory must not be a symbolic link");
        }
        if (journal.exists() && !Files.isDirectory(journal.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Proxy transaction path is not a directory");
        }
        File firstTarget = new File(root, jsonName);
        File secondTarget = new File(root, yamlName);
        rejectSymbolicTarget(root, firstTarget);
        rejectSymbolicTarget(root, secondTarget);
        if (journal.exists()) recover(root);
        if (!journal.mkdir()) throw new IOException("Cannot create proxy transaction directory");
        try {
            boolean firstExisted = firstTarget.exists();
            boolean secondExisted = secondTarget.exists();
            writeStage(journal, "new-0", json);
            if (yaml != null) writeStage(journal, "new-1", yaml);
            if (firstExisted) copyDurably(firstTarget, new File(journal, "old-0"));
            if (secondExisted) copyDurably(secondTarget, new File(journal, "old-1"));
            writeManifest(journal, jsonName, firstExisted, yamlName, secondExisted);
            writeState(journal, PREPARED);
            if (hook != null) hook.afterPrepared();

            replaceFromStage(journal, "new-1", secondTarget, yaml != null);
            if (hook != null) hook.afterYaml();
            replaceFromStage(journal, "new-0", firstTarget, true);
            if (hook != null) hook.afterJson();
            writeState(journal, COMMITTED);
            if (hook != null) hook.afterCommitted();
            try {
                clean(journal);
            } catch (IOException cleanupFailure) {
                com.mica.browser.app.Logs.w("proxy", "Committed transaction cleanup deferred", cleanupFailure);
            }

        } catch (IOException failure) {
            try {
                recover(root);
            } catch (IOException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            throw failure;
        }
    }

    static void recover(File root) throws IOException {
        File journal = new File(root, TRANSACTION_DIR);
        if (Files.isSymbolicLink(journal.toPath())) {
            throw new IOException("Proxy transaction directory must not be a symbolic link");
        }
        if (!journal.exists()) return;
        if (!Files.isDirectory(journal.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Proxy transaction path is not a directory");
        }
        File stateFile = new File(journal, STATE);
        if (!stateFile.exists()) {
            // No target is changed until the prepared marker exists.
            clean(journal);
            return;
        }
        if (!stateFile.isFile()) throw new IOException("Invalid proxy transaction state file");
        String state = new String(Files.readAllBytes(stateFile.toPath()), StandardCharsets.US_ASCII);
        if (COMMITTED.equals(state) || ROLLED_BACK.equals(state)) {
            clean(journal);
            return;
        }
        if (!PREPARED.equals(state)) throw new IOException("Invalid proxy transaction state");
        Manifest manifest = readManifest(journal);
        File firstTarget = new File(root, manifest.first);
        File secondTarget = new File(root, manifest.second);
        rejectSymbolicTarget(root, firstTarget);
        rejectSymbolicTarget(root, secondTarget);
        restore(root, journal, manifest.first, manifest.firstExisted, "old-0");
        restore(root, journal, manifest.second, manifest.secondExisted, "old-1");
        writeState(journal, ROLLED_BACK);
        clean(journal);
    }

    private static void rejectSymbolicTarget(File root, File target) throws IOException {
        if (Files.isSymbolicLink(target.toPath())) {
            throw new IOException("Proxy transaction target must not be a symbolic link");
        }
        if (target.exists() && !Files.isRegularFile(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Proxy transaction target is not a regular file");
        }
        File canonicalRoot = root.getCanonicalFile();
        File canonicalTarget = target.getCanonicalFile();
        if (!canonicalRoot.equals(canonicalTarget.getParentFile())) {
            throw new IOException("Proxy transaction target escapes files directory");
        }
    }

    private static void restore(File root, File journal, String name, boolean existed, String backup)
            throws IOException {
        File target = new File(root, name);
        if (!existed) {
            Files.deleteIfExists(target.toPath());
            return;
        }
        File old = new File(journal, backup);
        if (!old.isFile()) throw new IOException("Missing proxy transaction backup");
        AtomicConfigFile.write(target, Files.readAllBytes(old.toPath()));
    }

    private static void replaceFromStage(File journal, String stageName, File target, boolean replace)
            throws IOException {
        if (!replace) {
            Files.deleteIfExists(target.toPath());
            return;
        }
        File stage = new File(journal, stageName);
        if (!stage.isFile()) throw new IOException("Missing proxy transaction stage");
        AtomicConfigFile.write(target, Files.readAllBytes(stage.toPath()));
    }

    private static void writeStage(File journal, String name, byte[] bytes) throws IOException {
        AtomicConfigFile.write(new File(journal, name), bytes);
    }

    private static void copyDurably(File source, File destination) throws IOException {
        try (FileInputStream in = new FileInputStream(source);
             FileOutputStream out = new FileOutputStream(destination)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            out.flush();
            out.getFD().sync();
        }
    }

    private static void writeManifest(File journal, String first, boolean firstExisted,
            String second, boolean secondExisted) throws IOException {
        File file = new File(journal, MANIFEST);
        File staging = new File(journal, MANIFEST + ".pending");
        try (DataOutputStream out = new DataOutputStream(new FileOutputStream(staging))) {
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeUTF(first);
            out.writeBoolean(firstExisted);
            out.writeUTF(second);
            out.writeBoolean(secondExisted);
            out.flush();
        }
        try (FileOutputStream sync = new FileOutputStream(staging, true)) { sync.getFD().sync(); }
        Files.move(staging.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }

    private static Manifest readManifest(File journal) throws IOException {
        File file = new File(journal, MANIFEST);
        if (!file.isFile()) throw new IOException("Missing proxy transaction manifest");
        Manifest manifest = new Manifest();
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION) {
                throw new IOException("Invalid proxy transaction manifest");
            }
            manifest.first = in.readUTF();
            manifest.firstExisted = in.readBoolean();
            manifest.second = in.readUTF();
            manifest.secondExisted = in.readBoolean();
            if (in.read() != -1) throw new IOException("Trailing proxy transaction manifest data");
        } catch (java.io.EOFException malformed) {
            throw new IOException("Truncated proxy transaction manifest", malformed);
        }
        validateTargetPair(manifest.first, manifest.second);
        return manifest;
    }

    private static void writeState(File journal, String state) throws IOException {
        AtomicConfigFile.write(new File(journal, STATE), state.getBytes(StandardCharsets.US_ASCII));
    }

    private static void validateTargetPair(String jsonName, String yamlName) throws IOException {
        validateName(jsonName);
        validateName(yamlName);
        if (jsonName.equals(yamlName) || TRANSACTION_DIR.equals(jsonName)
                || TRANSACTION_DIR.equals(yamlName)) {
            throw new IOException("Invalid proxy transaction targets");
        }
    }

    private static void validateName(String name) throws IOException {
        if (name == null || name.isEmpty() || ".".equals(name) || "..".equals(name)
                || !name.matches("[A-Za-z0-9._-]{1,128}")) {
            throw new IOException("Invalid proxy transaction file name");
        }
    }

    private static void clean(File journal) throws IOException {
        File[] children = journal.listFiles();
        if (children != null) {
            for (File child : children) {
                if (STATE.equals(child.getName())) continue;
                if (Files.isDirectory(child.toPath(), LinkOption.NOFOLLOW_LINKS)) clean(child);
                else Files.deleteIfExists(child.toPath());
            }
            File state = new File(journal, STATE);
            Files.deleteIfExists(state.toPath());
        }
        Files.deleteIfExists(journal.toPath());
    }
}
