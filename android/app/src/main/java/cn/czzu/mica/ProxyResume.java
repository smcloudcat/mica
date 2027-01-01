package cn.czzu.mica;

import com.google.gson.JsonObject;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.List;
import java.util.Map;

/** Only connection intent, never subscription contents or credentials. */
final class ProxyResume {
    static final int MAX_BYTES = 16 * 1024;
    static final class Intent {
        final boolean requested, legacy;
        final String profileId, node;
        Intent(boolean requested, boolean legacy, String id, String node) {
            this.requested = requested; this.legacy = legacy; profileId = id; this.node = node;
        }
        Target target(List<MicaProxy.Profile> profiles) {
            if (!requested || profileId == null) return null;
            for (MicaProxy.Profile profile : profiles) if (profileId.equals(profile.id)) {
                String selected = legacy ? profile.selected : node;
                if (validNode(selected)) for (Map<String,Object> row : profile.nodes)
                    if (selected.equals(row.get("name"))) return new Target(profile, selected);
            }
            return null;
        }
    }
    static final class Target {
        final MicaProxy.Profile profile;
        final String node;
        Target(MicaProxy.Profile profile, String node) { this.profile = profile; this.node = node; }
    }
    private final File file;
    ProxyResume(File files) { file = new File(files, "proxy-resume.json"); }
    static boolean validId(String id) { return id != null && id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"); }
    static boolean validNode(String node) { return node != null && !node.isBlank() && node.length() <= 150 && !node.matches("(?s).*\\p{Cntrl}.*"); }
    Intent read(String legacyId) {
        if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS))
            return new Intent(legacyId != null, true, validId(legacyId) ? legacyId : null, null);
        try {
            if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) || file.length() > MAX_BYTES)
                throw new IOException();
            JsonObject value;
            try (InputStream input = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                value = SafeHttp.JSON.fromJson(StandardCharsets.UTF_8.newDecoder()
                    .decode(java.nio.ByteBuffer.wrap(SafeHttp.limited(input, MAX_BYTES))).toString(), JsonObject.class);
            }
            if (value == null || !value.has("version") || !value.get("version").isJsonPrimitive()
                    || !value.getAsJsonPrimitive("version").isNumber() || !"1".equals(value.get("version").getAsString())
                    || !value.has("enabled") || !value.get("enabled").isJsonPrimitive()
                    || !value.getAsJsonPrimitive("enabled").isBoolean()) throw new IOException();
            if (!value.get("enabled").getAsBoolean()) return new Intent(false, false, null, null);
            String id = string(value, "profileId"), node = string(value, "node");
            return new Intent(true, false, validId(id) && validNode(node) ? id : null, node);
        } catch (Exception invalid) { return new Intent(true, false, null, null); }
    }
    private static String string(JsonObject value, String key) {
        return value.has(key) && value.get(key).isJsonPrimitive() && value.getAsJsonPrimitive(key).isString()
            ? value.get(key).getAsString() : null;
    }
    void connected(String id, String node) throws IOException {
        if (!validId(id) || !validNode(node)) throw new IOException("无法保存代理恢复目标");
        write(Map.of("version", 1, "enabled", true, "profileId", id, "node", node));
    }
    void disconnected() throws IOException { write(Map.of("version", 1, "enabled", false)); }
    private void write(Map<String,Object> value) throws IOException {
        if (Files.isSymbolicLink(file.toPath())) throw new IOException("代理恢复记录不可写");
        try { BackupCommit.writeAtomic(file, SafeHttp.JSON.toJson(value).getBytes(StandardCharsets.UTF_8)); }
        catch (IOException failed) { throw new IOException("无法保存代理恢复意图，网络仍受保护"); }
    }
}
