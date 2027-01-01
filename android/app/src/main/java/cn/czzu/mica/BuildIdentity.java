package cn.czzu.mica;

import com.google.gson.JsonObject;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

final class BuildIdentity {
    private BuildIdentity() { }
    static Map<String,Object> parse(String text, String version) {
        try {
            JsonObject value = SafeHttp.JSON.fromJson(text, JsonObject.class);
            if (version == null || !version.matches("[0-9]+\\.[0-9]+\\.[0-9]+(-dev)?")) return null;
            String base = version.replaceFirst("-dev$", "");
            if (value == null || !value.has("schemaVersion") || !value.get("schemaVersion").isJsonPrimitive() ||
                !value.getAsJsonPrimitive("schemaVersion").isNumber() || value.get("schemaVersion").getAsDouble() != 1 ||
                !base.equals(string(value,"version"))) return null;
            String id = string(value,"id"), builtAt = string(value,"builtAt"), source = string(value,"sourceSha256"), channel = string(value,"channel");
            if (!id.matches("[0-9]{8}T[0-9]{6}Z-[a-f0-9]{12}-[a-f0-9]{12}") || !source.matches("[a-f0-9]{64}") ||
                !builtAt.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\\.[0-9]{3}Z") ||
                !Set.of("local","dev","stable").contains(channel)) return null;
            if (!new java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter().format(Instant.parse(builtAt)).equals(builtAt)) return null;
            String stamp = builtAt.replace("-", "").replace(":", "").replaceFirst("\\.[0-9]{3}Z$", "Z");
            if (!id.startsWith(stamp + "-" + source.substring(0,12) + "-")) return null;
            Map<String,Object> result = new LinkedHashMap<>();
            result.put("schemaVersion",1); result.put("version",base); result.put("id",id); result.put("builtAt",builtAt);
            result.put("sourceSha256",source); result.put("channel",version.endsWith("-dev") ? "dev" : channel);
            return result;
        } catch (RuntimeException invalid) { return null; }
    }
    private static String string(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() && object.get(key).getAsJsonPrimitive().isString()
            ? object.get(key).getAsString() : "";
    }
    private static String safe(Object value) {
        return value instanceof String && ((String) value).matches("[a-zA-Z0-9._+:-]{1,100}") ? (String) value : "unknown";
    }
    static String diagnostics(String version, Map<String,Object> build, Map<String,Object> runtime) {
        Map<String,Object> identity = build == null ? null : parse(SafeHttp.JSON.toJson(build),version);
        StringBuilder text = new StringBuilder("Mica diagnostics\nplatform: android\nversion: ").append(safe(version));
        text.append("\nchannel: ").append(identity == null ? version.endsWith("-dev") ? "dev" : "local" : identity.get("channel"));
        for (String key : new String[]{"id", "builtAt", "sourceSha256"})
            text.append("\n").append(key.equals("id") ? "buildId" : key).append(": ").append(identity == null ? "unknown" : identity.get(key));
        for (String key : new String[]{"applicationId", "engine", "engineVersion"})
            text.append("\n").append(key).append(": ").append(safe(runtime.get(key)));
        return text.toString();
    }
}
