package com.mica.browser.sync;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import static org.junit.Assert.*;

/** Tests real JVM AES/GCM; AndroidKeyStore and AtomicFile integration require an Android device. */
public class SyncCredentialsTest {
    private SecretKey key() throws Exception {
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        return generator.generateKey();
    }

    @Test public void encryptedRoundTripUsesRandomNonceAndNoPlaintext() throws Exception {
        SecretKey key = key();
        byte[] plain = "{\"password\":\"secret-密码\"}".getBytes(StandardCharsets.UTF_8);
        byte[] first = SyncCredentials.encrypt(key, plain);
        byte[] second = SyncCredentials.encrypt(key, plain);
        assertArrayEquals(plain, SyncCredentials.decrypt(key, first));
        assertFalse(java.util.Arrays.equals(first, second));
        assertFalse(new String(first, StandardCharsets.ISO_8859_1).contains("secret"));
    }

    @Test public void tamperingAndWrongKeysFailAuthentication() throws Exception {
        SecretKey key = key();
        byte[] encrypted = SyncCredentials.encrypt(key, new byte[]{1, 2, 3});
        assertThrows(Exception.class, () -> SyncCredentials.decrypt(key(), encrypted));
        encrypted[encrypted.length - 1] ^= 1;
        assertThrows(Exception.class, () -> SyncCredentials.decrypt(key, encrypted));
    }

    @Test public void rejectsCorruptVersionTruncationAndOversizedStorage() throws Exception {
        SecretKey key = key();
        for (byte[] value : new byte[][]{new byte[0], new byte[28], new byte[65537], new byte[29]}) {
            assertThrows(Exception.class, () -> SyncCredentials.decrypt(key, value));
        }
        assertThrows(Exception.class, () -> SyncCredentials.encrypt(key, new byte[65536]));
    }

    @Test public void validatesCredentialInputBeforeStorage() {
        SyncCredentials.validate("https://example.test/sync.json", "用户", "密码");
        assertThrows(IllegalArgumentException.class,
                () -> SyncCredentials.validate("http://example.test/sync.json", "u", "p"));
        assertThrows(IllegalArgumentException.class,
                () -> SyncCredentials.validate("https://example.test/sync.json", "u", new String(new char[4097])));
    }
}
