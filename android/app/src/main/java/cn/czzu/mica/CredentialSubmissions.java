package cn.czzu.mica;

import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

final class CredentialSubmissions {
    private final Map<String,Pending> pending = new HashMap<>();
    private final LongSupplier clock;
    CredentialSubmissions() { this(android.os.SystemClock::elapsedRealtime); }
    CredentialSubmissions(LongSupplier clock) { this.clock = clock; }
    static String origin(String raw) {
        try {
            okhttp3.HttpUrl url = SafeHttp.url(raw,false);
            if (!url.isHttps() && !List.of("localhost","127.0.0.1","::1").contains(url.host())) return "";
            return url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString();
        }
        catch (RuntimeException invalid) { return ""; }
    }
    private static final class Pending {
        String id = UUID.randomUUID().toString(), origin, username, password, kind;
        long created;
    }
    void clear(String tab) { if (tab == null) pending.clear(); else pending.remove(tab); }
    boolean receive(MainActivity.Tab tab, JsonObject data) {
        try {
            String url = data.get("url").getAsString(), user = data.get("username").getAsString(), password = data.get("password").getAsString(), kind = data.get("kind").getAsString();
            if (tab.isPrivate || !url.equals(tab.url) || origin(url).isEmpty() || !List.of("login","register").contains(kind) || user.isBlank() || user.length() > 200 ||
                    password.isEmpty() || password.length() > 512 || (user + password).matches("(?s).*[\\x00-\\x1f\\x7f-\\x9f].*")) return false;
            Pending value = new Pending(); value.origin = origin(url); value.username = user.trim(); value.password = password; value.kind = kind; value.created = clock.getAsLong();
            pending.put(tab.id,value); return true;
        } catch (RuntimeException invalid) { return false; }
    }
    private Pending get(MainActivity.Tab tab) {
        Pending value = pending.get(tab.id);
        if (value == null || tab.isPrivate || !value.origin.equals(origin(tab.url)) || clock.getAsLong() - value.created >= 90000) { clear(tab.id); return null; }
        return value;
    }
    boolean has(MainActivity.Tab tab) { return get(tab) != null; }
    private static List<Map<String,Object>> matches(Pending value, List<Map<String,Object>> rows) {
        return rows.stream().filter(row -> value.origin.equals(origin(String.valueOf(row.get("url")))) && value.username.equals(row.get("username"))).collect(java.util.stream.Collectors.toList());
    }
    Map<String,Object> status(MainActivity.Tab tab, List<Map<String,Object>> rows, boolean form, boolean failed) {
        Pending value = get(tab); if (value == null) return null;
        List<Map<String,Object>> matches = matches(value,rows);
        if (failed || matches.stream().anyMatch(row -> value.password.equals(row.get("password")))) { clear(tab.id); return null; }
        if (form || clock.getAsLong() - value.created < 600 || matches.size() > 1) return null;
        Map<String,Object> result = new LinkedHashMap<>(); result.put("id",value.id); result.put("username",value.username); result.put("kind",value.kind);
        // UI's origin format deliberately omits the trailing slash.
        result.put("origin",value.origin.substring(0,value.origin.length() - 1));
        if (!matches.isEmpty()) result.put("previousId",matches.get(0).get("id"));
        return result;
    }
    JsonObject confirm(MainActivity.Tab tab, String id, List<Map<String,Object>> rows) {
        Pending value = get(tab);
        if (value == null || !value.id.equals(id)) throw new IllegalStateException("保存提示已失效，请重新登录或在密码本中手动添加");
        List<Map<String,Object>> matches = matches(value,rows);
        if (matches.size() > 1) throw new IllegalStateException("存在多条同名记录，请在密码本中选择更新");
        Map<String,Object> draft = matches.isEmpty() ? new LinkedHashMap<>() : new LinkedHashMap<>(matches.get(0));
        draft.putIfAbsent("url",value.origin); draft.putIfAbsent("label",SafeHttp.url(value.origin,false).host());
        draft.put("username",value.username); draft.put("password",value.password);
        return SafeHttp.JSON.toJsonTree(draft).getAsJsonObject();
    }
}
