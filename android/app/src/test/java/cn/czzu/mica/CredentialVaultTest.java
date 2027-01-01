package cn.czzu.mica;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.junit.Test;
import static org.junit.Assert.*;

public class CredentialVaultTest {
    private static SecretKey aesKey() throws Exception {
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        return generator.generateKey();
    }
    private static com.google.gson.JsonObject cred(String id, String password) {
        com.google.gson.JsonObject obj = new com.google.gson.JsonObject();
        if (id != null) obj.addProperty("id", id);
        obj.addProperty("label", "GitHub");
        obj.addProperty("url", "https://github.com/login#hash");
        obj.addProperty("username", "octo");
        obj.addProperty("password", password);
        obj.addProperty("note", "");
        return obj;
    }

    @Test public void aesGcmEncryptsAndRejectsTamperingOrWrongKey() throws Exception {
        byte[] plain = "[{\"password\":\"我的密码-Secret123\"}]".getBytes(StandardCharsets.UTF_8);
        SecretKey key = aesKey();
        String stored = CredentialVault.encrypt(plain, key);
        assertFalse(stored.contains("Secret123") || stored.contains("密码"));
        assertArrayEquals(plain, CredentialVault.decrypt(stored, key));
        try { CredentialVault.decrypt(stored, aesKey()); fail("decrypted with wrong key"); }
        catch (Exception expected) {}
        String tampered = stored.substring(0, stored.length() - 3) + "AAA";
        try { CredentialVault.decrypt(tampered, key); fail("accepted tampered ciphertext"); }
        catch (Exception expected) {}
    }

    @Test public void vaultRowsValidateAndNeverExposePasswordInMetadata() throws Exception {
        List<Map<String,Object>> empty = new ArrayList<>();
        List<Map<String,Object>> first = CredentialVault.upsert(empty, cred(null, "Secret-Pass-1"), 1798113600000L);
        assertEquals(1, first.size());
        assertEquals("https://github.com/login", first.get(0).get("url"));
        List<Map<String,Object>> projected = CredentialVault.publicList(first);
        assertFalse(projected.get(0).containsKey("password"));
        assertFalse(SafeHttp.JSON.toJson(projected).contains("Secret-Pass-1"));
        assertEquals("github.com", projected.get(0).get("host"));

        String id = String.valueOf(first.get(0).get("id"));
        List<Map<String,Object>> kept = CredentialVault.upsert(first, cred(id, ""), 1798113600100L);
        assertEquals("Secret-Pass-1", kept.get(0).get("password"));
        assertEquals(0, CredentialVault.removeById(kept, id).size());

        try { CredentialVault.upsert(first, cred(null, "bad\u0000pw"), 1L); fail("accepted control char"); }
        catch (IllegalArgumentException expected) {}
        com.google.gson.JsonObject unsafe = cred(null, "ok"); unsafe.addProperty("url", "javascript:alert(1)");
        try { CredentialVault.upsert(empty, unsafe, 1L); fail("accepted script URL"); }
        catch (IllegalArgumentException expected) {}
        try { CredentialVault.removeById(first, "missing"); fail("removed missing"); }
        catch (IllegalArgumentException expected) {}
    }

    @Test public void deleteValidationDistinguishesInvalidIdFromMissingRecordWithoutMutation() {
        List<Map<String,Object>> rows = CredentialVault.upsert(List.of(),cred(null,"fixture-secret"),1798113600000L);
        String before = SafeHttp.JSON.toJson(rows);
        for (String id : List.of("bad","missing-record")) {
            try { CredentialVault.removeById(rows,id); fail("deleted missing record"); }
            catch (IllegalArgumentException expected) {
                assertEquals(id.equals("bad") ? ActionErrors.Code.INVALID_INPUT : ActionErrors.Code.STALE_DOCUMENT,ActionErrors.classify(expected));
                assertEquals(before,SafeHttp.JSON.toJson(rows));
            }
        }
    }

    @Test public void expandedVaultKeepsTenThousandRecordsAndAllowsEditsAtCapacity() {
        List<Map<String,Object>> rows = new ArrayList<>();
        Map<String,Object> template = CredentialVault.upsert(List.of(),cred(null,"fixture-secret"),1798113600000L).get(0);
        for (int i = 0; i < CredentialVault.MAX_CREDENTIALS; i++) {
            Map<String,Object> row = new java.util.LinkedHashMap<>(template);
            row.put("id","credential-" + i); row.put("username","user-" + i); rows.add(row);
        }
        assertEquals(10000,CredentialVault.MAX_CREDENTIALS);
        assertEquals(rows,CredentialVault.parse(SafeHttp.JSON.toJsonTree(rows).getAsJsonArray()));
        assertThrows(IllegalArgumentException.class, () -> CredentialVault.upsert(rows,cred(null,"fixture-new"),1798113600100L));
        List<Map<String,Object>> edited = CredentialVault.upsert(rows,cred("credential-9999",""),1798113600100L);
        assertEquals(10000,edited.size());
        assertEquals("fixture-secret",edited.get(9999).get("password"));
    }

    @Test public void expandedEncryptedByteLimitReadsPastTheOldLimitAndRejectsOversize() throws Exception {
        SecretKey key = aesKey();
        byte[] plain = new byte[3 * 1024 * 1024];
        String stored = CredentialVault.encrypt(plain,key);
        assertTrue(stored.length() > 3 * 1024 * 1024);
        assertTrue(stored.length() <= CredentialVault.MAX_ENCRYPTED_BYTES);
        assertArrayEquals(plain,CredentialVault.decrypt(stored,key));
        assertThrows(IllegalArgumentException.class, () -> CredentialVault.encrypt(new byte[CredentialVault.MAX_ENCRYPTED_BYTES * 3 / 4],key));
        assertThrows(IllegalArgumentException.class, () -> CredentialVault.decrypt("a:" + "a".repeat(CredentialVault.MAX_ENCRYPTED_BYTES),key));
    }

    @Test public void metadataCacheStartsAtRevisionZeroAndReusesOnlyTheCurrentRevision() {
        CredentialVault.PublicCache cache = new CredentialVault.PublicCache();
        List<Map<String,Object>> rows = new ArrayList<>(CredentialVault.upsert(List.of(),cred(null,"synthetic-secret"),1));
        List<Map<String,Object>> first = cache.snapshot(rows,0,false);
        assertEquals(CredentialVault.publicList(rows),first);
        assertSame(first,cache.snapshot(rows,0,false));
        Map<String,Object> changed = new java.util.LinkedHashMap<>(rows.get(0)); changed.put("label","Edited"); rows.set(0,changed);
        List<Map<String,Object>> second = cache.snapshot(rows,1,false);
        assertNotSame(first,second); assertEquals("Edited",second.get(0).get("label"));
        assertEquals("GitHub",first.get(0).get("label")); assertSame(second,cache.snapshot(rows,1,false));
        rows.clear(); assertTrue(cache.snapshot(rows,2,false).isEmpty());
        rows.add(changed); assertEquals(1,cache.snapshot(rows,3,false).size());
    }

    @Test public void metadataCacheClearsOnLockAndRebuildsAfterUnlockAtTheSameRevision() {
        CredentialVault.PublicCache cache = new CredentialVault.PublicCache();
        List<Map<String,Object>> rows = CredentialVault.upsert(List.of(),cred(null,"synthetic-secret"),1);
        List<Map<String,Object>> first = cache.snapshot(rows,0,false);
        assertFalse(first.isEmpty()); assertTrue(cache.snapshot(rows,0,true).isEmpty());
        assertTrue(cache.snapshot(rows,1,true).isEmpty());
        List<Map<String,Object>> unlocked = cache.snapshot(rows,1,false);
        assertEquals(first,unlocked); assertNotSame(first,unlocked);
        assertTrue(cache.snapshot(rows,1,true).isEmpty());
        assertTrue(cache.snapshot(List.of(),1,false).isEmpty());
    }

    @Test public void metadataCacheIsDetachedImmutableAndNeverKeepsSecretFields() {
        List<Map<String,Object>> rows = CredentialVault.upsert(List.of(),cred(null,"synthetic-secret"),1);
        rows.get(0).put("unknownSecret","must-not-be-projected");
        List<Map<String,Object>> summaries = new CredentialVault.PublicCache().snapshot(rows,0,false);
        assertEquals(java.util.Set.of("id","label","url","host","username","note","updated"),summaries.get(0).keySet());
        assertFalse(SafeHttp.JSON.toJson(summaries).contains("synthetic-secret"));
        assertFalse(SafeHttp.JSON.toJson(summaries).contains("must-not-be-projected"));
        assertThrows(UnsupportedOperationException.class, () -> summaries.clear());
        assertThrows(UnsupportedOperationException.class, () -> summaries.get(0).put("label","Mutated"));
        rows.get(0).put("username","Changed after snapshot");
        assertEquals("octo",summaries.get(0).get("username"));
    }

    @Test public void reusedValidationPatternsKeepControlBidiAndWhitespaceBehavior() {
        for (int code : new int[]{0,9,10,13,31,127,128,133,159,0x202a,0x202b,0x202c,0x202d,0x202e,0x2066,0x2067,0x2068,0x2069}) {
            com.google.gson.JsonObject candidate = cred(null,"safe"); candidate.addProperty("label","a" + (char)code + "z");
            assertThrows(IllegalArgumentException.class, () -> CredentialVault.upsert(List.of(),candidate,1));
            if (Character.getType((char)code) == Character.CONTROL)
                assertThrows(IllegalArgumentException.class, () -> CredentialVault.cleanPassword("a" + (char)code + "z",true));
            else assertEquals("a" + (char)code + "z",CredentialVault.cleanPassword("a" + (char)code + "z",true));
        }
        com.google.gson.JsonObject candidate = cred(null,"  keep spaces  "); candidate.addProperty("label","  Normal label  ");
        candidate.addProperty("username","  keep username spaces  ");
        Map<String,Object> row = CredentialVault.upsert(List.of(),candidate,1).get(0);
        assertEquals("Normal label",row.get("label")); assertEquals("  keep username spaces  ",row.get("username"));
        assertEquals("  keep spaces  ",row.get("password")); assertEquals("",CredentialVault.cleanPassword("",false));
        assertThrows(IllegalArgumentException.class, () -> CredentialVault.cleanPassword("",true));
    }
}
