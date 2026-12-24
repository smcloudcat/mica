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
}
