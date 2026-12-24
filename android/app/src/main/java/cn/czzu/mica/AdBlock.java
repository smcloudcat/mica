package cn.czzu.mica;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.Reader;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Immutable, Android-independent rule snapshots, also safe on WebView's IO thread. */
final class AdBlock {
    private final List<String> builtIn, custom, allow;
    private final Set<String> denied, allowed;
    private final boolean enabled;

    static AdBlock defaults(Reader input) {
        return new AdBlock(builtIn(JsonParser.parseReader(input)), true, List.of(), List.of());
    }
    private AdBlock(List<String> builtIn, boolean enabled, List<String> custom, List<String> allow) {
        this.builtIn = builtIn; this.enabled = enabled; this.custom = custom; this.allow = allow;
        denied = new HashSet<>(builtIn); denied.addAll(custom); allowed = new HashSet<>(allow);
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
        StringBuilder host = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            char c = value.charAt(i);
            if (c >= 'A' && c <= 'Z') c = (char) (c + 32);
            else if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '-')) return "";
            host.append(c);
        }
        if (host.charAt(length - 1) == '.') host.setLength(length - 1);
        int hostLength = host.length();
        if (hostLength == 0 || hostLength > 253) return "";
        int labels = 0, start = 0;
        boolean alpha = false, lastAlpha = false;
        for (int i = 0; i <= hostLength; i++) {
            if (i == hostLength || host.charAt(i) == '.') {
                int labelLength = i - start;
                if (labelLength < 1 || labelLength > 63) return "";
                if (host.charAt(start) == '-' || host.charAt(i - 1) == '-') return "";
                labels++;
                if (i == hostLength) lastAlpha = alpha;
                alpha = false;
                start = i + 1;
            } else {
                char c = host.charAt(i);
                if (c >= 'a' && c <= 'z') alpha = true;
            }
        }
        return labels >= 2 && lastAlpha ? host.toString() : "";
    }
    private static List<String> builtIn(JsonElement input) {
        if (input == null || !input.isJsonArray())
            throw new IllegalArgumentException("内置规则必须为域名列表");
        Set<String> result = new LinkedHashSet<>();
        JsonArray array = input.getAsJsonArray();
        for (int i = 0; i < array.size(); i++) {
            JsonElement item = array.get(i);
            String host = item.isJsonPrimitive() && item.getAsJsonPrimitive().isString() ? domain(item.getAsString()) : "";
            if (host.isEmpty()) throw new IllegalArgumentException("内置规则第 " + (i+1) + " 条无效");
            result.add(host);
        }
        return List.copyOf(result);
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
            if (denied.contains(candidate)) return true;
        }
        return false;
    }
}
