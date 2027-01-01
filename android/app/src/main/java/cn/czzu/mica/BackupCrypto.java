package cn.czzu.mica;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** PBKDF2-HMAC-SHA256 + AES-256-GCM backup container, wire-compatible with shared/backup.cjs. */
final class BackupCrypto {
    static final String FORMAT = "mica-encrypted-backup-v1";
    static final String KDF = "PBKDF2-HMAC-SHA256";
    static final int ITERATIONS = 120000;
    private static final int MAX_PLAIN = BackupStore.MAX_PLAIN_BYTES;
    private BackupCrypto() {}

    private static SecretKey key(String passphrase, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(passphrase.toCharArray(), salt, ITERATIONS, 256);
        try { return new SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(), "AES"); }
        finally { spec.clearPassword(); }
    }
    static String encrypt(String plain, String passphrase) throws Exception {
        byte[] bytes = plain.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_PLAIN) throw new IllegalArgumentException("备份内容过大");
        SecureRandom random = new SecureRandom();
        byte[] salt = new byte[16], iv = new byte[12];
        random.nextBytes(salt); random.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(passphrase, salt), new GCMParameterSpec(128, iv));
        byte[] body = cipher.doFinal(bytes); // GCM appends the 16-byte auth tag.
        Map<String,Object> out = new LinkedHashMap<>();
        out.put("format",FORMAT); out.put("kdf",KDF); out.put("iterations",ITERATIONS);
        out.put("salt",Base64.getEncoder().encodeToString(salt));
        out.put("iv",Base64.getEncoder().encodeToString(iv));
        out.put("data",Base64.getEncoder().encodeToString(body));
        String container = SafeHttp.JSON.toJson(out);
        BackupStore.checkSize(container.getBytes(StandardCharsets.UTF_8).length,true);
        return container;
    }
    static String decrypt(String container, String passphrase) throws Exception {
        com.google.gson.JsonObject obj = SafeHttp.JSON.fromJson(container, com.google.gson.JsonObject.class);
        if (obj == null || !FORMAT.equals(str(obj,"format")) || !KDF.equals(str(obj,"kdf"))
            || !obj.has("iterations") || obj.get("iterations").getAsInt() != ITERATIONS)
            throw new IllegalArgumentException("备份文件格式不受支持");
        if (obj.has("tag") && !str(obj,"tag").isEmpty()) throw new IllegalArgumentException("备份文件格式不受支持");
        byte[] salt = Base64.getMimeDecoder().decode(str(obj,"salt"));
        byte[] iv = Base64.getMimeDecoder().decode(str(obj,"iv"));
        byte[] combined = Base64.getMimeDecoder().decode(str(obj,"data"));
        if (salt.length != 16 || iv.length != 12 || combined.length < 16 || combined.length > MAX_PLAIN + 16)
            throw new IllegalArgumentException("备份文件已损坏或被篡改");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(passphrase, salt), new GCMParameterSpec(128, iv));
        byte[] plain;
        try { plain = cipher.doFinal(combined); }
        catch (Exception e) { throw ActionErrors.invalid(ActionErrors.Code.DECRYPT_FAILED,"备份口令错误或文件已损坏"); }
        return new String(plain, StandardCharsets.UTF_8);
    }
    private static String str(com.google.gson.JsonObject obj, String key) {
        return obj.has(key) && obj.get(key).isJsonPrimitive() && obj.get(key).getAsJsonPrimitive().isString() ? obj.get(key).getAsString() : "";
    }
}
