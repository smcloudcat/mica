package com.mica.browser.download;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Blocking, serialized vault. Never calls AndroidKeyStore or disk on the main thread. */
public final class ExternalTokenStore {
    private static final String ALIAS = "mica.external-downloader.token.v1";
    private static final String FILE = "external-downloader-token.v1.enc";
    private static final String LEGACY = "extdl_token";
    private static final int MAX_BYTES = 65536;
    private static final byte[] AAD = ALIAS.getBytes(StandardCharsets.UTF_8);

    private ExternalTokenStore() { }

    interface Verifier { void verify(byte[] bytes) throws Exception; }
    interface Backend {
        byte[] read() throws Exception; // null means absent, never a corrupt/failed read
        SecretKey key(boolean create) throws Exception;
        void write(byte[] bytes, Verifier verifier) throws Exception;
        String legacy() throws Exception; // null means absent
        boolean removeLegacy() throws Exception;
    }

    public static String load(Context context) throws Exception {
        requireWorker();
        synchronized (ExternalTokenStore.class) {
            return load(new AndroidBackend(context.getApplicationContext()));
        }
    }

    public static void save(Context context, String value) throws Exception {
        requireWorker();
        synchronized (ExternalTokenStore.class) {
            save(new AndroidBackend(context.getApplicationContext()), value);
        }
    }

    // Package-scoped entry points keep the real backend and production locking/thread guard,
    // while allowing device tests to own every persistent resource independently.
    static String load(File file, SharedPreferences prefs, String alias) throws Exception {
        requireWorker();
        synchronized (ExternalTokenStore.class) {
            return load(new AndroidBackend(file, prefs, alias));
        }
    }

    static void save(File file, SharedPreferences prefs, String alias, String value) throws Exception {
        requireWorker();
        synchronized (ExternalTokenStore.class) {
            save(new AndroidBackend(file, prefs, alias), value);
        }
    }

    private static void requireWorker() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Token storage requires a worker thread");
        }
    }

    static String load(Backend backend) throws Exception {
        byte[] encrypted = backend.read();
        String legacy = backend.legacy();
        String current = encrypted == null ? null : decode(backend.key(false), encrypted);
        if (legacy != null) {
            // A partial migration is retryable; conflicting copies must never silently win.
            if (current != null && !current.equals(legacy.trim())) {
                throw new IOException("Conflicting external downloader credentials");
            }
            if (current == null) {
                current = legacy.trim();
                persist(backend, current);
                if (!current.equals(decode(backend.key(false), backend.read()))) {
                    throw new IOException("Token migration verification failed");
                }
            }
            if (!backend.removeLegacy()) throw new IOException("Token migration cleanup failed");
        }
        return current == null ? "" : current;
    }

    static void save(Backend backend, String value) throws Exception {
        // Refuse to replace damaged/inaccessible/conflicting old credentials.
        load(backend);
        persist(backend, value == null ? "" : value.trim());
    }

    private static void persist(Backend backend, String token) throws Exception {
        byte[] plain = token.getBytes(StandardCharsets.UTF_8);
        try {
            SecretKey key = backend.key(true);
            byte[] bytes = encrypt(key, plain);
            backend.write(bytes, persisted -> {
                if (!token.equals(decode(key, persisted))) {
                    throw new IOException("Token persistence verification failed");
                }
            });
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    static byte[] encrypt(SecretKey key, byte[] plain) throws Exception {
        if (plain == null || plain.length > MAX_BYTES - 29) throw new IOException("Token too large");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        cipher.updateAAD(AAD);
        byte[] iv = cipher.getIV();
        if (iv.length != 12) throw new IOException("Invalid token encryption parameters");
        byte[] cipherText = cipher.doFinal(plain);
        byte[] result = new byte[13 + cipherText.length];
        result[0] = 1;
        System.arraycopy(iv, 0, result, 1, 12);
        System.arraycopy(cipherText, 0, result, 13, cipherText.length);
        return result;
    }

    static String decode(SecretKey key, byte[] encrypted) throws Exception {
        if (encrypted == null || encrypted.length < 29 || encrypted.length > MAX_BYTES
                || encrypted[0] != 1) throw new IOException("Invalid encrypted token");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, encrypted, 1, 12));
        cipher.updateAAD(AAD);
        byte[] plain = cipher.doFinal(encrypted, 13, encrypted.length - 13);
        try { return new String(plain, StandardCharsets.UTF_8); }
        finally { Arrays.fill(plain, (byte) 0); }
    }

    private static byte[] readBytes(FileInputStream input) throws Exception {
        try (FileInputStream in = input) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) != -1) {
                if (count > MAX_BYTES - bytes.size()) throw new IOException("Token file too large");
                bytes.write(buffer, 0, count);
            }
            return bytes.toByteArray();
        }
    }

    private static final class AndroidBackend implements Backend {
        private final AtomicFile file;
        private final SharedPreferences prefs;
        private final String alias;
        AndroidBackend(Context context) {
            this(new File(context.getNoBackupFilesDir(), FILE),
                    context.getSharedPreferences("mica_prefs", Context.MODE_PRIVATE), ALIAS);
        }
        AndroidBackend(File file, SharedPreferences prefs, String alias) {
            this.file = new AtomicFile(file);
            this.prefs = prefs;
            this.alias = alias;
        }
        @Override public byte[] read() throws Exception {
            File base = file.getBaseFile();
            if (!base.exists() && !new File(base.getPath() + ".bak").exists()
                    && !new File(base.getPath() + ".new").exists()) return null;
            return readBytes(file.openRead());
        }
        @Override public SecretKey key(boolean create) throws Exception {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            if (store.containsAlias(alias)) return (SecretKey) store.getKey(alias, null);
            if (!create) throw new IOException("Token key unavailable");
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(alias,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true).setKeySize(256).build());
            return generator.generateKey();
        }
        @Override public void write(byte[] bytes, Verifier verifier) throws Exception {
            FileOutputStream output = file.startWrite();
            boolean committed = false;
            try {
                output.write(bytes);
                output.flush();
                output.getFD().sync();
                // AtomicFile uses .new on modern Android and the base file on older Android.
                File pending = new File(file.getBaseFile().getPath() + ".new");
                verifier.verify(readBytes(new FileInputStream(pending.exists() ? pending : file.getBaseFile())));
                file.finishWrite(output);
                committed = true;
                verifier.verify(read());
            } catch (Exception failure) {
                if (!committed) file.failWrite(output);
                throw new IOException("Unable to securely persist external downloader token");
            }
        }
        @Override public String legacy() { return prefs.getString(LEGACY, null); }
        @Override public boolean removeLegacy() {
            String previous = prefs.getString(LEGACY, null);
            if (prefs.edit().remove(LEGACY).commit()) return true;
            // commit() changes the in-memory map even when disk persistence fails.
            // Restore it so this process cannot mistake failed cleanup for success.
            if (previous != null) prefs.edit().putString(LEGACY, previous).commit();
            return false;
        }
    }
}
