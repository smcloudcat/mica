package cn.czzu.mica;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.Reader;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Immutable, Android-independent rule snapshots, also safe on WebView's IO thread. */
final class AdBlock {
    private final Set<String> builtIn;
    private final List<String> custom, allow;
    private final Set<String> denied, allowed;
    private final boolean enabled;

    static AdBlock defaults(Reader input) {
        return new AdBlock(builtIn(JsonParser.parseReader(input)), true, List.of(), List.of());
    }
    private AdBlock(Set<String> builtIn, boolean enabled, List<String> custom, List<String> allow) {
        this.builtIn = builtIn; this.enabled = enabled; this.custom = custom; this.allow = allow;
        // The large, privately created immutable index is shared across policy snapshots.
        denied = new HashSet<>(custom); allowed = new HashSet<>(allow);
    }
    AdBlock updated(JsonObject data) {
        JsonElement on = data == null ? null : data.get("enabled");
        if (on == null || !on.isJsonPrimitive() || !on.getAsJsonPrimitive().isBoolean())
            throw new IllegalArgumentException("广告拦截开关必须为布尔值");
        return new AdBlock(builtIn, on.getAsBoolean(), list(data.get("custom"),"自定义拦截"), list(data.get("allow"),"网站白名单"));
    }
    Map<String,Object> snapshot() {
        return Map.of("enabled",enabled,"custom",custom,"allow",allow,"builtIn",builtIn.size());
    }
    // Keep in sync with domain() in shared/adblock.cjs. The loop avoids regex costs while
    // validating the ~100k built-in rules once at startup.
    static String domain(String value) {
        if (value == null) return "";
        int length = value.length();
        if (length == 0 || length > 254) return "";
        if (value.charAt(length - 1) == '.') length--;
        if (length == 0 || length > 253) return "";
        int labels = 0, start = 0;
        boolean alpha = false, uppercase = false;
        for (int i = 0; i <= length; i++) {
            if (i == length || value.charAt(i) == '.') {
                int labelLength = i - start;
                if (labelLength < 1 || labelLength > 63) return "";
                if (value.charAt(start) == '-' || value.charAt(i - 1) == '-') return "";
                if (i == length && !alpha) return "";
                labels++;
                alpha = false;
                start = i + 1;
            } else {
                char c = value.charAt(i);
                if (c >= 'A' && c <= 'Z') { alpha = true; uppercase = true; }
                else if (c >= 'a' && c <= 'z') alpha = true;
                else if (!((c >= '0' && c <= '9') || c == '-')) return "";
            }
        }
        if (labels < 2) return "";
        String host = length == value.length() ? value : value.substring(0, length);
        return uppercase ? host.toLowerCase(Locale.ROOT) : host;
    }
    private static Set<String> builtIn(JsonElement input) {
        if (input == null || !input.isJsonArray())
            throw new IllegalArgumentException("内置规则必须为域名列表");
        Set<String> result = new HashSet<>();
        JsonArray array = input.getAsJsonArray();
        for (int i = 0; i < array.size(); i++) {
            JsonElement item = array.get(i);
            String host = item.isJsonPrimitive() && item.getAsJsonPrimitive().isString() ? domain(item.getAsString()) : "";
            if (host.isEmpty()) throw new IllegalArgumentException("内置规则第 " + (i+1) + " 条无效");
            result.add(host);
        }
        return Collections.unmodifiableSet(result);
    }
    private static List<String> list(JsonElement input, String name) {
        if (input == null || !input.isJsonArray() || input.getAsJsonArray().size() > 256)
            throw new IllegalArgumentException(name + "最多 256 条");
        Set<String> result = new LinkedHashSet<>();
        JsonArray array = input.getAsJsonArray();
        for (int i = 0; i < array.size(); i++) {
            JsonElement item = array.get(i);
            String host = item.isJsonPrimitive() && item.getAsJsonPrimitive().isString() ? domain(item.getAsString()) : "";
            if (host.isEmpty()) throw new IllegalArgumentException(name + "第 " + (i+1) + " 条无效，请填写纯域名，不含协议、路径、端口或通配符");
            result.add(host);
        }
        return List.copyOf(result);
    }
    boolean blocks(String top, String resource, boolean mainFrame, String pausedHost) {
        if (!enabled || mainFrame) return false;
        String site = domain(top);
        if (!site.isEmpty() && (site.equals(pausedHost) || allowed.contains(site))) return false;
        String candidate = domain(resource);
        for (int dot; (dot = candidate.indexOf('.')) >= 0; candidate = candidate.substring(dot + 1)) {
            if (builtIn.contains(candidate) || denied.contains(candidate)) return true;
        }
        return false;
    }
}
