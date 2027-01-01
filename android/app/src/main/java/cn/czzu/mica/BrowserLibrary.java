package cn.czzu.mica;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Pure, copy-on-success operations shared by restored and newly created records. */
final class BrowserLibrary {
    static final int FILE_LIMIT = 2 * 1024 * 1024;
    static final int MAX_BOOKMARKS = 2000;
    // The same limit is used by visits, cold-start reads and portable backups.
    static final int MAX_HISTORY = 5000;
    static final int MAX_SEARCH_QUERIES = 500;
    static final int MAX_VISITS = 100000;
    private static final long MAX_TIME = 8640000000000000L;
    private static final Pattern QUERY_CONTROLS = Pattern.compile("[\\p{Cc}\u202a-\u202e\u2066-\u2069]");
    private static final Pattern QUERY_WHITESPACE = Pattern.compile("\\s+");
    private BrowserLibrary() {}

    private static long integer(JsonElement value) {
        if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            try { return Long.parseLong(value.getAsString()); } catch (NumberFormatException ignored) { }
        }
        throw new IllegalArgumentException("记录编号或时间无效");
    }
    static void checkRevision(JsonObject payload, long current) {
        if (integer(payload.get("revision")) != current) throw new ActionErrors.Failure(ActionErrors.Code.STALE_DOCUMENT,"列表已更新，请重新选择");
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
        throw ActionErrors.invalid(ActionErrors.Code.STALE_DOCUMENT,"收藏不存在");
    }
    static List<Map<String,Object>> merge(List<Map<String,Object>> current, JsonElement rows) {
        if (rows == null || !rows.isJsonArray() || rows.getAsJsonArray().size() == 0)
            throw ActionErrors.invalid(ActionErrors.Code.INVALID_INPUT,"请选择有效收藏");
        if (current.size() + rows.getAsJsonArray().size() > MAX_BOOKMARKS)
            throw ActionErrors.invalid(ActionErrors.Code.CAPACITY_EXCEEDED,"合计最多 2,000 条");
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
            if (!seen.add(parsed.toString())) throw ActionErrors.invalid(ActionErrors.Code.STALE_DOCUMENT,"导入列表中有重复网址，请重新预览");
            long time = integer(row.get("time"));
            if (time <= 0 || time > 8640000000000000L) throw new IllegalArgumentException("收藏时间无效");
            next.add(record(parsed.toString(),text(row,"title",160,true),time,text(row,"folder",40,false)));
        }
        return next;
    }
    static List<Map<String,Object>> removeByUrls(List<Map<String,Object>> current, JsonElement urls) {
        if (urls == null || !urls.isJsonArray() || urls.getAsJsonArray().size() == 0
                || urls.getAsJsonArray().size() > MAX_BOOKMARKS)
            throw ActionErrors.invalid(ActionErrors.Code.INVALID_INPUT,"请重新选择收藏");
        Set<String> wanted = new HashSet<>();
        for (JsonElement value : urls.getAsJsonArray()) {
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                    || value.getAsString().isBlank() || value.getAsString().length() > 8192 || !wanted.add(value.getAsString()))
                throw ActionErrors.invalid(ActionErrors.Code.INVALID_INPUT,"请重新选择收藏");
        }
        List<Map<String,Object>> next = new ArrayList<>();
        for (Map<String,Object> item : current) if (!wanted.remove(item.get("url"))) next.add(item);
        if (!wanted.isEmpty()) throw ActionErrors.invalid(ActionErrors.Code.STALE_DOCUMENT,"部分收藏已不存在，请重新选择");
        return next;
    }
    static List<Map<String,Object>> moveByUrls(List<Map<String,Object>> current, JsonElement urls, String folder) {
        JsonObject fields = new JsonObject(); fields.addProperty("folder",folder);
        String name = text(fields,"folder",40,false);
        Set<Map<String,Object>> remaining = new HashSet<>(removeByUrls(current,urls));
        List<Map<String,Object>> next = new ArrayList<>();
        for (Map<String,Object> row : current) next.add(remaining.contains(row) ? row : record((String)row.get("url"),
            (String)row.get("title"),((Number)row.get("time")).longValue(),name));
        return next;
    }
    interface Writer { boolean write(String value) throws Exception; }
    static void persist(String previous, String next, Writer writer) {
        try { if (writer.write(next)) return; throw new java.io.IOException("bookmark write failed"); }
        catch (Exception failure) {
            try { if (!writer.write(previous)) throw new java.io.IOException("bookmark rollback failed"); }
            catch (Exception rollback) { throw new ActionErrors.Failure(ActionErrors.Code.ROLLBACK_FAILED,"收藏回滚失败",rollback); }
            throw new ActionErrors.Failure(BackupCommit.writeFailure(failure),"收藏保存失败",failure);
        }
    }
    static List<Map<String,Object>> removeRows(List<Map<String,Object>> current, JsonElement indices) {
        return removeRows(current, indices, "历史记录");
    }
    static List<Map<String,Object>> removeQueries(List<Map<String,Object>> current, JsonElement indices) {
        return removeRows(current, indices, "搜索记录");
    }
    private static List<Map<String,Object>> removeRows(List<Map<String,Object>> current, JsonElement indices, String label) {
        if (indices == null || !indices.isJsonArray()) throw new IllegalArgumentException("请重新选择" + label);
        JsonArray selection = indices.getAsJsonArray();
        if (selection.size() == 0 || selection.size() > current.size()) throw new IllegalArgumentException("请重新选择" + label);
        Set<Integer> remove = new HashSet<>();
        for (JsonElement index : selection) {
            long n = integer(index);
            if (n < 0 || n >= current.size() || !remove.add((int)n)) throw new IllegalArgumentException(label + "编号无效");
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

    static String cleanQuery(String input) {
        if (input == null || SafeHttp.isAddressInput(input)) return "";
        String[] prefixed = SafeHttp.enginePrefix(input);
        String raw = prefixed == null ? input : prefixed[1];
        String text = QUERY_WHITESPACE.matcher(QUERY_CONTROLS.matcher(raw).replaceAll(" ")).replaceAll(" ").trim();
        return text.isEmpty() || text.length() > 256 ? "" : text;
    }
    private static String queryKey(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }
    static List<Map<String,Object>> normalizeQueries(JsonArray rows) {
        Map<String,Map<String,Object>> seen = new HashMap<>();
        if (rows != null) for (JsonElement element : rows) {
            if (!element.isJsonObject()) continue;
            JsonObject row = element.getAsJsonObject();
            String text = cleanQuery(row.has("text") && row.get("text").isJsonPrimitive() ? row.get("text").getAsString() : "");
            long time;
            try { time = integer(row.get("time")); } catch (IllegalArgumentException invalid) { continue; }
            if (text.isEmpty() || time <= 0 || time > MAX_TIME) continue;
            String key = queryKey(text);
            Map<String,Object> previous = seen.get(key);
            if (previous == null || ((Number) previous.get("time")).longValue() < time)
                seen.put(key, Map.of("text",text,"time",time));
        }
        List<Map<String,Object>> sorted = new ArrayList<>(seen.values());
        sorted.sort((a,b) -> Long.compare(((Number)b.get("time")).longValue(), ((Number)a.get("time")).longValue()));
        return sorted.size() > MAX_SEARCH_QUERIES ? new ArrayList<>(sorted.subList(0,MAX_SEARCH_QUERIES)) : sorted;
    }
    /** Returns the new query list when input should be recorded, or null when unchanged / disallowed. */
    static List<Map<String,Object>> recordQuery(List<Map<String,Object>> current, String input, long time) {
        String text = cleanQuery(input);
        if (text.isEmpty() || time <= 0 || time > MAX_TIME) return null;
        List<Map<String,Object>> rows = new ArrayList<>(current.size() + 1);
        for (Map<String,Object> row : current) {
            String existing = (String) row.get("text");
            long existingTime = ((Number) row.get("time")).longValue();
            if (existing != null && !queryKey(existing).equals(queryKey(text)))
                rows.add(Map.of("text",existing,"time",existingTime));
        }
        rows.add(0, Map.of("text",text,"time",time));
        if (rows.size() == current.size()) {
            boolean unchanged = true;
            for (int i = 0; i < rows.size(); i++) {
                Map<String,Object> a = rows.get(i), b = current.get(i);
                if (!a.get("text").equals(b.get("text"))
                    || ((Number)a.get("time")).longValue() != ((Number)b.get("time")).longValue()) {
                    unchanged = false; break;
                }
            }
            if (unchanged) return null;
        }
        return rows.size() > MAX_SEARCH_QUERIES ? new ArrayList<>(rows.subList(0,MAX_SEARCH_QUERIES)) : rows;
    }
    static List<Map<String,Object>> removeQuery(List<Map<String,Object>> current, JsonElement index) {
        JsonArray indices = new JsonArray();
        indices.add(index);
        return removeQueries(current, indices);
    }
    static long restoredVisits(JsonObject row) {
        try {
            long visits = integer(row.get("visits"));
            return Math.min(MAX_VISITS, Math.max(1, visits));
        } catch (IllegalArgumentException ignored) { return 1; }
    }
    /** Updates the newest visit for a URL in place and returns the new row for live title updates. */
    static Map<String,Object> visit(List<Map<String,Object>> current, String url, String title, long time) {
        int pos = -1;
        for (int i = 0; i < current.size(); i++) if (url.equals(current.get(i).get("url"))) { pos = i; break; }
        long visits = 1;
        if (pos >= 0) {
            Object existing = current.get(pos).get("visits");
            long count = existing instanceof Number ? ((Number) existing).longValue() : 1;
            visits = Math.min(MAX_VISITS, Math.max(1, count) + 1);
            current.remove(pos);
        }
        Map<String,Object> row = new LinkedHashMap<>();
        row.put("url",url); row.put("title",title); row.put("time",time); row.put("visits",visits);
        current.add(0,row);
        while (current.size() > MAX_HISTORY) current.remove(current.size() - 1);
        return row;
    }
}
