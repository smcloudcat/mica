package com.mica.browser.download;

import org.junit.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import static org.junit.Assert.*;

/** Synthetic in-memory backend only: never touches Context, real preferences or AndroidKeyStore. */
public class ExternalTokenStoreTest {
    private static final class Fake implements ExternalTokenStore.Backend {
        SecretKey key;
        byte[] bytes;
        String legacy;
        boolean failWrite, failCleanup, corruptWrite;
        int writes, removals;
        Fake(String legacy) throws Exception {
            this.legacy = legacy;
            KeyGenerator generator = KeyGenerator.getInstance("AES");
            generator.init(256);
            key = generator.generateKey();
        }
        @Override public byte[] read() { return bytes; }
        @Override public SecretKey key(boolean create) throws Exception {
            if (key == null) throw new IOException("Synthetic unavailable key");
            return key;
        }
        @Override public void write(byte[] value, ExternalTokenStore.Verifier verifier) throws Exception {
            writes++;
            if (failWrite) throw new IOException("Synthetic write failure");
            byte[] candidate = value.clone();
            if (corruptWrite) candidate[candidate.length - 1] ^= 1;
            verifier.verify(candidate);
            bytes = candidate;
        }
        @Override public String legacy() { return legacy; }
        @Override public boolean removeLegacy() {
            removals++;
            if (failCleanup) return false;
            legacy = null;
            return true;
        }
    }
    interface Operation { void run() throws Exception; }
    private static void fails(Operation operation) throws Exception {
        try { operation.run(); fail("Expected failure"); } catch (Exception expected) { }
    }
    @Test public void absentReturnsEmptyWithoutCreatingKeyOrFile() throws Exception {
        Fake backend = new Fake(null);
        backend.key = null;
        assertEquals("", ExternalTokenStore.load(backend));
        assertEquals(0, backend.writes);
    }
    @Test public void migrationVerifiedBeforePlaintextRemoval() throws Exception {
        Fake backend = new Fake(" synthetic-token ");
        assertEquals("synthetic-token", ExternalTokenStore.load(backend));
        assertNull(backend.legacy);
        assertEquals("synthetic-token", ExternalTokenStore.decode(backend.key, backend.bytes));
        assertEquals(1, backend.removals);
    }
    @Test public void failedWritePreservesLegacy() throws Exception {
        Fake backend = new Fake("synthetic-token");
        backend.failWrite = true;
        fails(() -> ExternalTokenStore.load(backend));
        assertEquals("synthetic-token", backend.legacy);
        assertNull(backend.bytes);
        assertEquals(0, backend.removals);
    }
    @Test public void failedVerificationPreservesLegacy() throws Exception {
        Fake backend = new Fake("synthetic-token");
        backend.corruptWrite = true;
        fails(() -> ExternalTokenStore.load(backend));
        assertEquals("synthetic-token", backend.legacy);
        assertNull(backend.bytes);
        assertEquals(0, backend.removals);
    }
    @Test public void cleanupFailureIsRetryableAndCannotOverwrite() throws Exception {
        Fake backend = new Fake("synthetic-token");
        backend.failCleanup = true;
        fails(() -> ExternalTokenStore.save(backend, "replacement"));
        assertEquals("synthetic-token", backend.legacy);
        assertEquals("synthetic-token", ExternalTokenStore.decode(backend.key, backend.bytes));
        backend.failCleanup = false;
        assertEquals("synthetic-token", ExternalTokenStore.load(backend));
        assertEquals(1, backend.writes);
        assertNull(backend.legacy);
    }
    @Test public void conflictingCopiesFailClosed() throws Exception {
        Fake backend = new Fake("legacy");
        backend.bytes = ExternalTokenStore.encrypt(backend.key, "other".getBytes(StandardCharsets.UTF_8));
        fails(() -> ExternalTokenStore.save(backend, "replacement"));
        assertEquals("legacy", backend.legacy);
        assertEquals(0, backend.writes);
        assertEquals(0, backend.removals);
    }
    @Test public void damagedOrMissingKeyCannotBecomeAnEmptyOverwrite() throws Exception {
        Fake backend = new Fake(null);
        ExternalTokenStore.save(backend, "synthetic-token");
        byte[] original = backend.bytes.clone();
        backend.key = null;
        fails(() -> ExternalTokenStore.save(backend, ""));
        assertArrayEquals(original, backend.bytes);
        assertEquals(1, backend.writes);
    }
    @Test public void encryptionUsesRandomNonceAndRejectsTampering() throws Exception {
        Fake backend = new Fake(null);
        byte[] plain = "synthetic-token".getBytes(StandardCharsets.UTF_8);
        byte[] one = ExternalTokenStore.encrypt(backend.key, plain);
        byte[] two = ExternalTokenStore.encrypt(backend.key, plain);
        assertFalse(java.util.Arrays.equals(one, two));
        one[one.length - 1] ^= 1;
        fails(() -> ExternalTokenStore.decode(backend.key, one));
        fails(() -> ExternalTokenStore.decode(backend.key, new byte[29]));
    }
    @Test public void explicitEmptySaveIsEncryptedNotLegacyPlaintext() throws Exception {
        Fake backend = new Fake(null);
        ExternalTokenStore.save(backend, "synthetic-token");
        ExternalTokenStore.save(backend, "");
        assertEquals("", ExternalTokenStore.load(backend));
        assertNotNull(backend.bytes);
        assertNull(backend.legacy);
    }
}
