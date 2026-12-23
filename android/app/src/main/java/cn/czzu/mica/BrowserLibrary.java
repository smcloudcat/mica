package cn.czzu.mica;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Pure, copy-on-success operations shared by restored and newly created records. */
final class BrowserLibrary {
    static final int FILE_LIMIT = 2 * 1024 * 1024;
    static final int MAX_BOOKMARKS = 2000;
    private BrowserLibrary() {}

    private static long integer(JsonElement value) {
        if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            try { return Long.parseLong(value.getAsString()); } catch (NumberFormatException ignored) { }
        }
        throw new IllegalArgumentException("记录编号或时间无效");
    }
    static void checkRevision(JsonObject payload, long current) {
        if (integer(payload.get("revision")) != current) throw new IllegalStateException("列表已更新，请重新选择");
    }
    private static String text(JsonObject row, String name, int max, boolean required) {
        JsonElement value = row.get(name);
        if (value == null && !required) return "";
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("收藏字段无效");
        String raw = value.getAsString();
        if (raw.length() > max || (required && raw.isBlank()) || raw.matches("(?s).*[\\p{Cc}\u202a-\u202e\u2066-\u2069].*"))
            throw new IllegalArgumentException("请检查收藏标题和文件夹名称");
        return raw.trim();
    }
    static Map<String,Object> record(String url, String title, long time, String folder) {
        Map<String,Object> row = new LinkedHashMap<>();
        row.put("url",url); row.put("title",title); row.put("time",time);
        if (!folder.isEmpty()) row.put("folder",folder);
        return row;
    }
    static String restoredFolder(JsonObject row) {
        try { return text(row,"folder",40,false); } catch (IllegalArgumentException ignored) { return ""; }
    }
    static List<Map<String,Object>> edit(List<Map<String,Object>> current, JsonObject payload) {
        String url = text(payload,"url",8192,true);
        List<Map<String,Object>> next = new ArrayList<>(current);
        for (int i = 0; i < current.size(); i++) {
            Map<String,Object> existing = current.get(i);
            if (url.equals(existing.get("url"))) {
                next.set(i, record(url, text(payload,"title",160,true), ((Number) existing.get("time")).longValue(), text(payload,"folder",40,false)));
                return next;
            }
        }
        throw new IllegalArgumentException("收藏不存在");
    }
    static List<Map<String,Object>> merge(List<Map<String,Object>> current, JsonElement rows) {
        if (rows == null || !rows.isJsonArray() || rows.getAsJsonArray().size() == 0 || current.size() + rows.getAsJsonArray().size() > MAX_BOOKMARKS)
            throw new IllegalArgumentException("请选择有效收藏，合计最多 2,000 条");
        Set<String> seen = new HashSet<>();
        for (Map<String,Object> old : current) seen.add(SafeHttp.url((String)old.get("url"),false).toString());
        List<Map<String,Object>> next = new ArrayList<>(current);
        for (JsonElement element : rows.getAsJsonArray()) {
            if (!element.isJsonObject()) throw new IllegalArgumentException("收藏记录无效");
            JsonObject row = element.getAsJsonObject();
            String raw = text(row,"url",8192,true);
            if (!raw.matches("(?i)https?://[^/\\\\\\s][^\\\\\\s]*") || raw.matches("(?i)https?://[^/?#]*@.*")) throw new IllegalArgumentException("收藏网址无效");
            okhttp3.HttpUrl parsed = SafeHttp.url(raw,false);
            String host = parsed.host().replaceFirst("\\.+$", "");
            if (host.equals("appassets.androidplatform.net") || host.endsWith(".appassets.androidplatform.net") || parsed.toString().length() > 8192)
                throw new IllegalArgumentException("不能导入内部页面或过长网址");
            if (!seen.add(parsed.toString())) throw new IllegalArgumentException("导入列表中有重复网址，请重新预览");
            long time = integer(row.get("time"));
            if (time <= 0 || time > 8640000000000000L) throw new IllegalArgumentException("收藏时间无效");
            next.add(record(parsed.toString(),text(row,"title",160,true),time,text(row,"folder",40,false)));
        }
        return next;
    }
    static List<Map<String,Object>> removeRows(List<Map<String,Object>> current, JsonElement indices) {
        if (indices == null || !indices.isJsonArray()) throw new IllegalArgumentException("请重新选择历史记录");
        JsonArray selection = indices.getAsJsonArray();
        if (selection.size() == 0 || selection.size() > current.size()) throw new IllegalArgumentException("请重新选择历史记录");
        Set<Integer> remove = new HashSet<>();
        for (JsonElement index : selection) {
            long n = integer(index);
            if (n < 0 || n >= current.size() || !remove.add((int)n)) throw new IllegalArgumentException("历史记录编号无效");
        }
        List<Map<String,Object>> next = new ArrayList<>();
        for (int i = 0; i < current.size(); i++) if (!remove.contains(i)) next.add(current.get(i));
        return next;
    }
    static byte[] backup(List<Map<String,Object>> items) {
        byte[] bytes = SafeHttp.JSON.toJson(Map.of("format","mica-bookmarks-v1","bookmarks",items)).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > FILE_LIMIT) throw new IllegalArgumentException("收藏备份超过 2 MiB，未写入文件");
        return bytes;
    }
}
