package cn.czzu.mica;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Encrypted password vault (Android Keystore AES-256-GCM). Never stores plaintext. */
final class CredentialVault {
    static final int MAX_CREDENTIALS = 10000;
    static final int MAX_ENCRYPTED_BYTES = 8 * 1024 * 1024;
    private static final String ALIAS = "mica-password-vault-v1";
    private static final long MAX_TIME = 8640000000000000L;
    private static final Pattern INVALID_TEXT = Pattern.compile("(?s).*[\\p{Cc}\u202a-\u202e\u2066-\u2069].*");
    private static final Pattern INVALID_PASSWORD = Pattern.compile("(?s).*[\\p{Cc}].*");
    private CredentialVault() {}

    private static SecretKey androidKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(ALIAS)) return ((KeyStore.Entry) store.getEntry(ALIAS, null) != null)
            ? ((KeyStore.SecretKeyEntry) store.getEntry(ALIAS, null)).getSecretKey() : createKey();
        return createKey();
    }
    private static SecretKey createKey() throws Exception {
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build());
        return generator.generateKey();
    }
    static SecretKey openKey() {
        try { return androidKey(); } catch (Exception e) { return null; }
    }
    static String encrypt(byte[] plain, SecretKey key) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        byte[] body = cipher.doFinal(plain);
        String encoded = Base64.getEncoder().encodeToString(iv) + ":" + Base64.getEncoder().encodeToString(body);
        if (encoded.length() > MAX_ENCRYPTED_BYTES) throw new IllegalArgumentException("密码本加密文件不能超过 8 MiB，未保存");
        return encoded;
    }
    static byte[] decrypt(String stored, SecretKey key) throws Exception {
        if (stored == null) throw new IllegalArgumentException("密码库为空");
        int pos = stored.indexOf(':');
        if (pos < 1 || stored.length() > MAX_ENCRYPTED_BYTES) throw new IllegalArgumentException("密码库格式无效");
        byte[] iv = Base64.getMimeDecoder().decode(stored.substring(0, pos));
        byte[] body = Base64.getMimeDecoder().decode(stored.substring(pos + 1));
        if (iv.length != 12 || body.length < 16) throw new IllegalArgumentException("密码库密文无效");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        return cipher.doFinal(body);
    }
    private static String cleanText(JsonObject row, String key, int max) {
        JsonElement el = row.get(key);
        if (el == null || el.isJsonNull()) return "";
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("密码记录文字字段无效");
        String value = el.getAsString();
        if (value.length() > max || INVALID_TEXT.matcher(value).matches()) throw new IllegalArgumentException("密码记录文字字段无效");
        return value.trim();
    }
    static String cleanPassword(String value, boolean required) {
        if (value == null || value.length() > 512 || INVALID_PASSWORD.matcher(value).matches() || (required && value.isEmpty()))
            throw new IllegalArgumentException("请填写有效密码（不能包含控制字符）");
        return value;
    }
    private static String cleanUsername(JsonObject row) {
        cleanText(row,"username",200);
        return textOf(row,"username");
    }
    private static String cleanNote(JsonObject row) {
        JsonElement value = row.get("note");
        if (value == null || value.isJsonNull()) return "";
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("密码备注无效");
        String note = value.getAsString().replace("\r\n","\n").replace('\r','\n');
        if (note.length() > 500) throw new IllegalArgumentException("密码备注无效");
        for (int i = 0; i < note.length(); i++) {
            char c = note.charAt(i);
            if ((Character.isISOControl(c) && c != '\n') || (c >= 0x202a && c <= 0x202e) || (c >= 0x2066 && c <= 0x2069))
                throw new IllegalArgumentException("密码备注无效");
        }
        return note.trim();
    }
    static String cleanUrl(String value) {
        try {
            String normalized = SafeHttp.url(value, false).toString();
            int hash = normalized.indexOf('#');
            if (hash >= 0) normalized = normalized.substring(0, hash);
            if (normalized.length() > 2048) throw new IllegalArgumentException();
            return normalized;
        } catch (Exception e) { throw new IllegalArgumentException("密码对应网址必须是有效的 HTTP／HTTPS 地址"); }
    }
    private static String hostOf(String url) {
        try { okhttp3.HttpUrl parsed = okhttp3.HttpUrl.parse(url); return parsed == null ? "" : parsed.host(); }
        catch (Exception e) { return ""; }
    }
    static Map<String,Object> publicRow(Map<String,Object> row) {
        Map<String,Object> out = new LinkedHashMap<>();
        out.put("id",row.get("id")); out.put("label",row.get("label")); out.put("url",row.get("url"));
        out.put("host",hostOf(String.valueOf(row.get("url")))); out.put("username",row.get("username"));
        out.put("note",row.getOrDefault("note","")); out.put("updated",row.get("updated"));
        return out;
    }
    static List<Map<String,Object>> publicList(List<Map<String,Object>> rows) {
        List<Map<String,Object>> out = new ArrayList<>();
        for (Map<String,Object> row : rows) out.add(publicRow(row));
        return out;
    }
    // Main-thread revision cache; immutable metadata can also be serialized by the sender thread.
    static final class PublicCache {
        private long revision = -1;
        private boolean locked;
        private List<Map<String,Object>> cached = List.of();
        List<Map<String,Object>> snapshot(List<Map<String,Object>> rows, long currentRevision, boolean currentLocked) {
            if (currentLocked) {
                cached = List.of(); revision = currentRevision; locked = true;
            } else if (locked || revision != currentRevision) {
                List<Map<String,Object>> next = new ArrayList<>(rows.size());
                for (Map<String,Object> row : rows) next.add(Collections.unmodifiableMap(publicRow(row)));
                cached = Collections.unmodifiableList(next); revision = currentRevision; locked = false;
            }
            return cached;
        }
    }
    private static Map<String,Object> makeRow(String id, String url, String label, String username, String password, String note, long updated) {
        Map<String,Object> row = new LinkedHashMap<>();
        row.put("id",id); row.put("url",url); row.put("label",label.isEmpty() ? hostOf(url) : label);
        row.put("username",username); row.put("password",password); row.put("note",note); row.put("updated",updated);
        return row;
    }
    static List<Map<String,Object>> parse(JsonArray array) {
        List<Map<String,Object>> out = new ArrayList<>();
        if (array == null) return out;
        for (JsonElement element : array) {
            if (out.size() >= MAX_CREDENTIALS || !element.isJsonObject()) continue;
            JsonObject row = element.getAsJsonObject();
            try {
                String id = cleanText(row,"id",64);
                String password = cleanPassword(row.get("password") != null && row.get("password").isJsonPrimitive() ? row.get("password").getAsString() : null, true);
                String url = cleanUrl(row.get("url") != null && row.get("url").isJsonPrimitive() ? row.get("url").getAsString() : "");
                long updated = updatedOf(row);
                if (id.length() < 8 || updated <= 0 || updated > MAX_TIME) continue;
                out.add(makeRow(id,url,cleanText(row,"label",80),cleanUsername(row),password,cleanNote(row),updated));
            } catch (RuntimeException ignored) {}
        }
        return out;
    }
    private static long updatedOf(JsonObject row) {
        JsonElement el = row.get("updated");
        if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) return el.getAsLong();
        return 0;
    }
    static List<Map<String,Object>> upsert(List<Map<String,Object>> current, JsonObject cred, long now) {
        if (cred == null) throw new IllegalArgumentException("密码记录格式无效");
        String url = cleanUrl(textOf(cred,"url"));
        String label = cleanText(cred,"label",80);
        String username = cleanUsername(cred);
        String note = cleanNote(cred);
        String id = textOf(cred,"id");
        List<Map<String,Object>> next = new ArrayList<>(current);
        if (!id.isEmpty()) {
            int pos = -1;
            for (int i = 0; i < current.size(); i++) if (id.equals(current.get(i).get("id"))) { pos = i; break; }
            if (pos < 0) throw new IllegalArgumentException("密码记录不存在或已删除");
            String password = cred.has("password") && cred.get("password").isJsonPrimitive() ? cred.get("password").getAsString() : "";
            String secret = password.isEmpty() ? String.valueOf(current.get(pos).get("password")) : cleanPassword(password,true);
            next.set(pos, makeRow(id,url,label,username,secret,note,now));
            return next;
        }
        if (next.size() >= MAX_CREDENTIALS) throw new IllegalArgumentException("密码本最多保存 " + MAX_CREDENTIALS + " 条记录");
        String secret = cleanPassword(cred.has("password") && cred.get("password").isJsonPrimitive() ? cred.get("password").getAsString() : "", true);
        next.add(0, makeRow(java.util.UUID.randomUUID().toString(),url,label,username,secret,note,now));
        return next;
    }
    private static String textOf(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString() ? el.getAsString() : "";
    }
    static List<Map<String,Object>> removeById(List<Map<String,Object>> current, String id) {
        if (id == null || !id.matches("[a-zA-Z0-9-]{8,64}"))
            throw ActionErrors.invalid(ActionErrors.Code.INVALID_INPUT,"密码记录编号无效");
        List<Map<String,Object>> next = new ArrayList<>();
        for (Map<String,Object> row : current) if (!id.equals(row.get("id"))) next.add(row);
        if (next.size() == current.size()) throw ActionErrors.invalid(ActionErrors.Code.STALE_DOCUMENT,"密码记录不存在或已删除");
        return next;
    }
}
