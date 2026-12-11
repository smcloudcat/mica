package com.mica.browser.sync;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import org.json.JSONObject;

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

/** App-private, no-backup credentials protected by a non-exportable AndroidKeyStore key. */
public final class SyncCredentials {
    private static final String ALIAS = "mica.webdav.credentials.v1";
    private static final String FILE = "webdav-credentials.v1.enc";
    private static final int MAX_ENCRYPTED_BYTES = 65536;
    private static final byte[] AAD = "mica.webdav.credentials.v1".getBytes(StandardCharsets.UTF_8);

    private SyncCredentials() {}

    private static AtomicFile storage(Context context) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), FILE));
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return (SecretKey) store.getKey(ALIAS, null);
        if (!create) throw new IOException("Sync credential key is unavailable.");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setKeySize(256)
                .build());
        return generator.generateKey();
    }

    static void validate(String endpoint, String user, String password) {
        WebDavClient.validateEndpoint(endpoint);
        WebDavClient.validateCredentials(user, password);
    }

    static byte[] encrypt(SecretKey key, byte[] plain) throws Exception {
        if (plain == null || plain.length > MAX_ENCRYPTED_BYTES - 29) {
            throw new IOException("Sync credentials exceed size limit.");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        cipher.updateAAD(AAD);
        byte[] iv = cipher.getIV();
        if (iv.length != 12) throw new IOException("Unsupported credential encryption parameters.");
        byte[] encrypted = cipher.doFinal(plain);
        byte[] result = new byte[1 + iv.length + encrypted.length];
        result[0] = 1;
        System.arraycopy(iv, 0, result, 1, iv.length);
        System.arraycopy(encrypted, 0, result, 13, encrypted.length);
        return result;
    }

    static byte[] decrypt(SecretKey key, byte[] encrypted) throws Exception {
        if (encrypted == null || encrypted.length < 29 || encrypted.length > MAX_ENCRYPTED_BYTES
                || encrypted[0] != 1) throw new IOException("Invalid encrypted sync credentials.");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, encrypted, 1, 12));
        cipher.updateAAD(AAD);
        return cipher.doFinal(encrypted, 13, encrypted.length - 13);
    }

    public static synchronized void save(Context context, String endpoint, String user, String password)
            throws Exception {
        validate(endpoint, user, password);
        byte[] plain = null;
        FileOutputStream output = null;
        AtomicFile file = storage(context);
        try {
            JSONObject json = new JSONObject();
            json.put("endpoint", endpoint);
            json.put("user", user);
            json.put("password", password);
            plain = json.toString().getBytes(StandardCharsets.UTF_8);
            byte[] encrypted = encrypt(key(true), plain);
            output = file.startWrite();
            output.write(encrypted);
            output.getFD().sync();
            file.finishWrite(output);
        } catch (Exception failure) {
            if (output != null) file.failWrite(output);
            throw new IOException("Unable to securely save sync credentials.");
        } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    /** Missing credentials return three empty strings; damaged or inaccessible storage fails closed. */
    public static synchronized String[] load(Context context) throws Exception {
        AtomicFile file = storage(context);
        if (!file.getBaseFile().exists()
                && !new File(file.getBaseFile().getPath() + ".bak").exists()) {
            return new String[]{"", "", ""};
        }
        byte[] plain = null;
        try (FileInputStream input = file.openRead()) {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count > MAX_ENCRYPTED_BYTES - bytes.size()) {
                    throw new IOException("Sync credentials exceed size limit.");
                }
                bytes.write(buffer, 0, count);
            }
            byte[] encrypted = bytes.toByteArray();
            plain = decrypt(key(false), encrypted);
            JSONObject json = new JSONObject(new String(plain, StandardCharsets.UTF_8));
            String endpoint = json.getString("endpoint");
            String user = json.getString("user");
            String password = json.getString("password");
            validate(endpoint, user, password);
            return new String[]{endpoint, user, password};
        } catch (Exception failure) {
            throw new IOException("Unable to securely load sync credentials.");
        } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    public static synchronized void clear(Context context) throws Exception {
        try {
            AtomicFile file = storage(context);
            file.delete();
            if (file.getBaseFile().exists()
                    || new File(file.getBaseFile().getPath() + ".bak").exists()) {
                throw new IOException("Credential deletion failed.");
            }
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS);
        } catch (Exception failure) {
            throw new IOException("Unable to clear sync credentials.");
        }
    }
}
