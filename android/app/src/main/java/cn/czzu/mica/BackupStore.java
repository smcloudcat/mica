package cn.czzu.mica;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Portable backup format, validation, merge and short-lived in-memory import staging. */
final class BackupStore {
    static final String FORMAT = "mica-backup-v2";
    static final int MAX_BACKUP_BYTES = 8 * 1024 * 1024;
    static final int MAX_PLAIN_BYTES = 6 * 1024 * 1024;
    static final int MIN_PASSPHRASE = 8, MAX_PASSPHRASE = 128;
    static final long PENDING_MS = 5 * 60 * 1000L;
    static final List<String> CATEGORIES = List.of("bookmarks","history","searchQueries","credentials","scripts","settings","startSettings");
    private static final List<String> SETTINGS_KEYS = List.of("theme","connections","searchEngine","searchTemplate","downloadLimit",
        "restoreSession","developerMode","dns","autoSleep","autoSleepMinutes","sleepAllow","edgeSwipe","autoHide","bookmarkBar");
    private static final long MAX_TIME = 8640000000000000L;
    private BackupStore() {}

    // Main-thread only, scoped to one Activity. Never send raw contents to the WebView.
    static final class Selection {
        private String raw, token;
        private long expires;
        private Runnable result;
        void clear() { raw = token = null; expires = 0; }
        void discardResult() { result = null; }
        void defer(Runnable callback) { if (result == null) result = callback; }
        void resume(boolean foreground) {
            if (!foreground || result == null) return;
            Runnable once = result;
            result = null;
            once.run();
        }
        String stash(String text, long now) {
            raw = text; token = UUID.randomUUID().toString(); expires = now + PENDING_MS;
            return token;
        }
        void expire(String expected) { if (expected.equals(token)) clear(); }
        String take(String expected, boolean consume, long now) {
            if (now >= expires) clear();
            if (token == null || !token.equals(expected)) throw new ActionErrors.Failure(ActionErrors.Code.STALE_DOCUMENT,"备份选择已过期，请重新选择文件");
            String text = raw;
            if (consume) clear();
            return text;
        }
    }

    static String checkPassphrase(String value) {
        if (value == null || value.length() < MIN_PASSPHRASE || value.length() > MAX_PASSPHRASE)
            throw ActionErrors.invalid(ActionErrors.Code.INVALID_INPUT,"备份口令须为 8–128 个字符");
        return value;
    }
    static void checkSize(int length, boolean encrypted) {
        if (length > (encrypted ? MAX_BACKUP_BYTES : MAX_PLAIN_BYTES))
            throw ActionErrors.invalid(ActionErrors.Code.CAPACITY_EXCEEDED,encrypted ? "加密备份文件超过 8 MiB" : "备份内容超过 6 MiB");
    }
    private static String clean(String value, int max) {
        if (value == null) return "";
        String cleaned = value.replaceAll("[\\p{Cc}\u202a-\u202e\u2066-\u2069]"," ").trim();
        return cleaned.substring(0,Math.min(max,cleaned.length()));
    }
    private static String canonicalUrl(String value) {
        try {
            String url = SafeHttp.url(value, false).toString();
            if (url.length() > 8192) throw new IllegalArgumentException("网址过长");
            return url;
        } catch (Exception e) { throw new IllegalArgumentException("网址无效"); }
    }
    private static boolean validTime(long t) { return t > 0 && t <= MAX_TIME; }
    static Map<String,Object> normalizeSettings(JsonObject value) {
        Map<String,Object> out = new LinkedHashMap<>();
        if (value == null) return out;
        for (String key : SETTINGS_KEYS) {
            JsonElement el = value.get(key);
            if (el == null || (!el.isJsonPrimitive() && !("sleepAllow".equals(key) && el.isJsonArray()))) continue;
            try {
                if (List.of("connections","downloadLimit","autoSleepMinutes").contains(key)) {
                    if (!el.getAsJsonPrimitive().isNumber()) continue;
                    el.getAsBigDecimal().intValueExact();
                } else if (List.of("restoreSession","developerMode","autoSleep","edgeSwipe","autoHide","bookmarkBar").contains(key)) {
                    if (el.getAsJsonPrimitive().isBoolean()) out.put(key,el.getAsBoolean());
                    continue;
                } else if (!"sleepAllow".equals(key) && !el.getAsJsonPrimitive().isString()) continue;
                if ("theme".equals(key) && List.of("light","dark","system").contains(el.getAsString())) out.put(key,el.getAsString());
                else if ("connections".equals(key) && List.of(2,4,8,16).contains(el.getAsInt())) out.put(key,el.getAsInt());
                else if ("searchEngine".equals(key) && List.of("bing","duckduckgo","custom").contains(el.getAsString())) out.put(key,el.getAsString());
                else if ("searchTemplate".equals(key) && el.getAsString().length() <= 2048) out.put(key,el.getAsString());
                else if ("downloadLimit".equals(key) && el.getAsLong() >= 0 && el.getAsLong() <= 16384) out.put(key,el.getAsLong());
                else if ("dns".equals(key) && el.getAsString().length() <= 200) out.put(key,el.getAsString());
                else if ("autoSleepMinutes".equals(key) && List.of(5,15,30,60).contains(el.getAsInt())) out.put(key,el.getAsInt());
                else if ("sleepAllow".equals(key) && el.isJsonArray() && el.getAsJsonArray().size() <= 256) {
                    List<String> list = new ArrayList<>(); boolean ok = true;
                    for (JsonElement host : el.getAsJsonArray()) if (!host.isJsonPrimitive() || !host.getAsJsonPrimitive().isString() || host.getAsString().length() > 253) { ok = false; break; }
                        else list.add(host.getAsString());
                    if (ok) out.put(key,list);
                }
            } catch (RuntimeException ignored) {}
        }
        return out;
    }
    static JsonObject normalizeStartSettings(JsonElement value) {
        if (value == null || !value.isJsonObject()) return null;
        JsonObject obj = value.getAsJsonObject(), out = new JsonObject();
        out.addProperty("layout","compact".equals(str(obj,"layout")) ? "compact" : "standard");
        JsonObject wall = obj.has("wallpaper") && obj.get("wallpaper").isJsonObject() ? obj.getAsJsonObject("wallpaper") : new JsonObject();
        JsonObject safeWall = new JsonObject();
        String kind = str(wall,"kind");
        if (List.of("mountain","tide","dusk").contains(kind)) safeWall.addProperty("kind",kind);
        else if ("custom".equals(kind) && str(wall,"image").startsWith("data:image/jpeg;base64,") && str(wall,"image").length() <= 700000) {
            safeWall.addProperty("kind","custom"); safeWall.addProperty("image",str(wall,"image"));
        } else safeWall.addProperty("kind","mountain");
        out.add("wallpaper",safeWall);
        JsonArray links = new JsonArray();
        if (obj.has("links") && obj.get("links").isJsonArray()) for (JsonElement row : obj.getAsJsonArray("links")) {
            if (!row.isJsonObject() || links.size() >= 12) continue;
            try {
                JsonObject link = new JsonObject();
                link.addProperty("name", clean(str(row.getAsJsonObject(),"name"),40));
                link.addProperty("url", canonicalUrl(str(row.getAsJsonObject(),"url")));
                links.add(link);
            } catch (RuntimeException ignored) {}
        }
        out.add("links",links);
        return out;
    }
    private static String fold(String value) {
        return java.text.Normalizer.normalize(value == null ? "" : value, java.text.Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }
    private static String str(JsonObject obj, String key) {
        return obj.has(key) && obj.get(key).isJsonPrimitive() && obj.get(key).getAsJsonPrimitive().isString() ? obj.get(key).getAsString() : "";
    }
    private static long rowTime(JsonObject row) {
        JsonElement el = row.get("time");
        if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
            try { long t = el.getAsBigDecimal().longValueExact(); if (validTime(t)) return t; } catch (RuntimeException ignored) {}
        }
        return 0;
    }
    static JsonArray normalizeRows(JsonElement rows, String kind, int limit) {
        JsonArray out = new JsonArray();
        if (rows == null || !rows.isJsonArray()) return out;
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<JsonObject> ordered = new ArrayList<>();
        for (JsonElement element : rows.getAsJsonArray()) if (element.isJsonObject()) ordered.add(element.getAsJsonObject());
        if ("history".equals(kind) || "searchQueries".equals(kind)) ordered.sort((a,b) -> Long.compare(rowTime(b),rowTime(a)));
        for (JsonObject row : ordered) {
            if (out.size() >= limit) break;
            try {
                if ("bookmarks".equals(kind) || "history".equals(kind)) {
                    String url = canonicalUrl(str(row,"url"));
                    if (!seen.add(url)) continue;
                    JsonObject item = new JsonObject();
                    item.addProperty("url",url); item.addProperty("title",clean(str(row,"title"),160));
                    long time = row.has("time") && row.get("time").isJsonPrimitive() && row.get("time").getAsJsonPrimitive().isNumber() ? row.get("time").getAsLong() : System.currentTimeMillis();
                    item.addProperty("time",validTime(time) ? time : System.currentTimeMillis());
                    if ("bookmarks".equals(kind)) { String folder = clean(str(row,"folder"),40); if (!folder.isEmpty()) item.addProperty("folder",folder); }
                    else {
                        long visits = row.has("visits") && row.get("visits").isJsonPrimitive() && row.get("visits").getAsJsonPrimitive().isNumber() ? row.get("visits").getAsLong() : 1;
                        item.addProperty("visits",Math.min(100000,Math.max(1,visits)));
                    }
                    out.add(item);
                } else if ("searchQueries".equals(kind)) {
                    String text = BrowserLibrary.cleanQuery(str(row,"text"));
                    long time = row.has("time") && row.get("time").isJsonPrimitive() && row.get("time").getAsJsonPrimitive().isNumber() ? row.get("time").getAsLong() : 0;
                    if (text.isEmpty() || !validTime(time) || !seen.add(fold(text))) continue;
                    JsonObject item = new JsonObject(); item.addProperty("text",text); item.addProperty("time",time); out.add(item);
                } else if ("scripts".equals(kind)) {
                    String id = str(row,"id"), source = str(row,"source");
                    if (!UserScripts.validId(id) || source.isEmpty() || source.getBytes(StandardCharsets.UTF_8).length > UserScripts.SOURCE_LIMIT || !seen.add(id.toLowerCase(Locale.ROOT))) continue;
                    JsonObject item = new JsonObject();
                    item.addProperty("id",id); item.addProperty("enabled",row.has("enabled") && row.get("enabled").isJsonPrimitive()
                        && row.getAsJsonPrimitive("enabled").isBoolean() && row.get("enabled").getAsBoolean());
                    item.addProperty("source",source);
                    JsonElement dependencies = row.has("requireData") ? row.get("requireData") : row.get("requires");
                    if (dependencies != null && dependencies.isJsonArray() && dependencies.getAsJsonArray().size() <= 6) {
                        JsonArray requires = new JsonArray();
                        for (JsonElement r : dependencies.getAsJsonArray()) {
                            if (!r.isJsonObject()) continue;
                            String url = str(r.getAsJsonObject(),"url"), hash = str(r.getAsJsonObject(),"sha256"), src = str(r.getAsJsonObject(),"source");
                            if (url.startsWith("https://") && hash.matches("(?i)[0-9a-f]{64}")) {
                                JsonObject entry = new JsonObject();
                                entry.addProperty("url",url); entry.addProperty("sha256",hash); entry.addProperty("source",src);
                                requires.add(entry);
                            }
                        }
                        if (requires.size() > 0) item.add("requires",requires);
                    }
                    out.add(item);
                }
            } catch (RuntimeException ignored) {}
        }
        return out;
    }
    static JsonObject buildBackup(JsonObject doc, boolean encrypted) {
        JsonObject out = new JsonObject();
        out.addProperty("format",FORMAT);
        out.addProperty("version",str(doc,"version").substring(0,Math.min(32,str(doc,"version").length())));
        long exported = doc.has("exported") && doc.get("exported").isJsonPrimitive() && doc.get("exported").getAsJsonPrimitive().isNumber() ? doc.get("exported").getAsLong() : System.currentTimeMillis();
        out.addProperty("exported",validTime(exported) ? exported : System.currentTimeMillis());
        out.add("bookmarks",normalizeRows(doc.get("bookmarks"),"bookmarks",BrowserLibrary.MAX_BOOKMARKS));
        out.add("history",normalizeRows(doc.get("history"),"history",BrowserLibrary.MAX_HISTORY));
        out.add("searchQueries",normalizeRows(doc.get("searchQueries"),"searchQueries",BrowserLibrary.MAX_SEARCH_QUERIES));
        JsonArray creds = new JsonArray();
        if (encrypted && doc.has("credentials") && doc.get("credentials").isJsonArray()) {
            List<Map<String,Object>> rows = CredentialVault.parse(doc.getAsJsonArray("credentials"));
            for (Map<String,Object> row : rows) creds.add(SafeHttp.JSON.toJsonTree(row));
        }
        out.add("credentials",creds);
        out.add("scripts",normalizeRows(doc.get("scripts"),"scripts",50));
        out.add("settings",SafeHttp.JSON.toJsonTree(normalizeSettings(doc.has("settings") && doc.get("settings").isJsonObject() ? doc.getAsJsonObject("settings") : null)));
        JsonObject start = normalizeStartSettings(doc.get("startSettings"));
        if (start != null) out.add("startSettings",start);
        if (SafeHttp.JSON.toJson(out).getBytes(StandardCharsets.UTF_8).length > MAX_PLAIN_BYTES)
            throw new IllegalArgumentException("备份内容过大，请先清理历史或脚本");
        return out;
    }
    static JsonObject validateDocument(String text, boolean allowCredentials) {
        checkSize(text.getBytes(StandardCharsets.UTF_8).length,false);
        JsonObject doc;
        try { doc = SafeHttp.JSON.fromJson(text,JsonObject.class); }
        catch (RuntimeException e) { throw new IllegalArgumentException("备份内容不是有效的 JSON"); }
        if (doc == null || !FORMAT.equals(str(doc,"format"))) throw new IllegalArgumentException("不是 Mica 备份文件");
        for (String key : CATEGORIES) {
            JsonElement field = doc.get(key);
            if (field == null || field.isJsonNull()) continue;
            boolean object = "settings".equals(key) || "startSettings".equals(key);
            if (object ? !field.isJsonObject() : !field.isJsonArray()) throw new IllegalArgumentException("备份分类格式无效");
        }
        if (!allowCredentials && doc.has("credentials") && doc.get("credentials").isJsonArray() && doc.getAsJsonArray("credentials").size() > 0)
            throw new IllegalArgumentException("明文备份包含密码记录，已拒绝导入");
        JsonObject data = buildBackup(doc,true);
        if (!allowCredentials) data.add("credentials",new JsonArray());
        return data;
    }
    static JsonObject parseBackup(String raw, String passphrase) {
        if (raw == null || raw.getBytes(StandardCharsets.UTF_8).length > MAX_BACKUP_BYTES)
            throw new IllegalArgumentException("备份文件超过 8 MiB 或格式无效");
        JsonObject head;
        try { head = SafeHttp.JSON.fromJson(raw,JsonObject.class); }
        catch (RuntimeException e) { throw new IllegalArgumentException("备份文件不是有效的 JSON"); }
        boolean encrypted = head != null && BackupCrypto.FORMAT.equals(str(head,"format"));
        JsonObject data;
        if (encrypted) {
            try { data = validateDocument(BackupCrypto.decrypt(raw,checkPassphrase(passphrase)),true); }
            catch (IllegalArgumentException e) { throw e; }
            catch (Exception e) { throw ActionErrors.invalid(ActionErrors.Code.DECRYPT_FAILED,"备份口令错误或文件已损坏"); }
        } else data = validateDocument(raw,false);
        JsonObject counts = new JsonObject();
        for (String key : CATEGORIES) {
            if ("settings".equals(key)) counts.addProperty(key,data.getAsJsonObject("settings").size());
            else if ("startSettings".equals(key)) counts.addProperty(key,data.has("startSettings") ? 1 : 0);
            else counts.addProperty(key,data.has(key) && data.get(key).isJsonArray() ? data.getAsJsonArray(key).size() : 0);
        }
        JsonObject result = new JsonObject();
        result.addProperty("encrypted",encrypted);
        result.addProperty("exported",data.get("exported").getAsLong());
        result.add("counts",counts); result.add("data",data);
        return result;
    }
    private static String idFor(JsonObject row, String kind) {
        try {
            if ("bookmarks".equals(kind) || "history".equals(kind)) return canonicalUrl(str(row,"url"));
            if ("searchQueries".equals(kind)) return fold(str(row,"text"));
            return str(row,"id").toLowerCase(Locale.ROOT);
        } catch (RuntimeException e) { return ""; }
    }
    static JsonObject mergeBackup(JsonObject current, JsonObject data, JsonArray categories) {
        List<String> pick = new ArrayList<>();
        if (categories == null) pick.addAll(CATEGORIES);
        else for (JsonElement el : categories) if (el.isJsonPrimitive() && CATEGORIES.contains(el.getAsString())) pick.add(el.getAsString());
        JsonObject next = new JsonObject(), added = new JsonObject(), skipped = new JsonObject();
        JsonObject duplicates = new JsonObject(), capacity = new JsonObject();
        for (String kind : List.of("bookmarks","history","searchQueries","credentials","scripts")) {
            if (!pick.contains(kind)) continue;
            JsonArray existing = current.has(kind) && current.get(kind).isJsonArray() ? current.getAsJsonArray(kind).deepCopy() : new JsonArray();
            int limit = switch (kind) {
                case "bookmarks" -> BrowserLibrary.MAX_BOOKMARKS;
                case "history" -> BrowserLibrary.MAX_HISTORY;
                case "searchQueries" -> BrowserLibrary.MAX_SEARCH_QUERIES;
                case "credentials" -> CredentialVault.MAX_CREDENTIALS;
                default -> UserScripts.SCRIPT_LIMIT;
            };
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (JsonElement el : existing) if (el.isJsonObject()) seen.add(idFor(el.getAsJsonObject(),kind));
            int add = 0, duplicate = 0, full = 0, invalid = 0;
            List<JsonObject> incoming = new ArrayList<>();
            if (data.has(kind) && data.get(kind).isJsonArray()) for (JsonElement el : data.getAsJsonArray(kind)) {
                if (el.isJsonObject()) incoming.add(el.getAsJsonObject()); else invalid++;
            }
            boolean chronological = "history".equals(kind) || "searchQueries".equals(kind);
            if (chronological) incoming.sort((a,b) -> Long.compare(b.get("time").getAsLong(),a.get("time").getAsLong()));
            for (JsonObject row : incoming) {
                String id = idFor(row,kind);
                if (id.isEmpty()) { invalid++; continue; }
                if (seen.contains(id)) { duplicate++; continue; }
                if (existing.size() >= limit) { full++; continue; }
                seen.add(id); existing.add(row.deepCopy()); add++;
            }
            if (chronological && add > 0) existing.asList().sort((a,b) -> Long.compare(
                b.getAsJsonObject().get("time").getAsLong(),a.getAsJsonObject().get("time").getAsLong()));
            next.add(kind,existing); added.addProperty(kind,add); skipped.addProperty(kind,duplicate + full + invalid);
            duplicates.addProperty(kind,duplicate); capacity.addProperty(kind,full);
        }
        next.add("duplicates",duplicates); next.add("capacity",capacity);
        boolean settingsRestored = pick.contains("settings") && data.has("settings") && data.getAsJsonObject("settings").size() > 0;
        boolean startRestored = pick.contains("startSettings") && data.has("startSettings");
        next.add("settings",settingsRestored ? data.getAsJsonObject("settings") : new JsonObject());
        next.add("added",added); next.add("skipped",skipped);
        next.addProperty("settingsRestored",settingsRestored);
        next.addProperty("startSettingsRestored",startRestored);
        if (startRestored) next.add("startSettings",data.getAsJsonObject("startSettings"));
        return next;
    }
    // Dry-run merge for the restore "预览差异" step; never mutates local data.
    static JsonObject previewDiff(JsonObject current, JsonObject data) {
        JsonObject plan = mergeBackup(current, data, null);
        JsonObject out = new JsonObject();
        out.add("added", plan.getAsJsonObject("added"));
        out.add("duplicates", plan.getAsJsonObject("duplicates"));
        out.add("capacity", plan.getAsJsonObject("capacity"));
        out.addProperty("settings", plan.has("settings") && plan.get("settings").isJsonObject() ? plan.getAsJsonObject("settings").size() : 0);
        out.addProperty("startSettings", plan.has("startSettingsRestored") && plan.get("startSettingsRestored").getAsBoolean() ? 1 : 0);
        return out;
    }
    static boolean pickedForExport(JsonArray categories, String key) {
        if (categories == null) return true;
        for (JsonElement el : categories) if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString() && key.equals(el.getAsString())) return true;
        return false;
    }
    interface RowWriter { int write(String kind, JsonArray rows, int expected) throws Exception; }

    // The merge is only a plan. Publish counts after each independent write, never the rows.
    static JsonObject applyRows(JsonObject merged, boolean locked, RowWriter writer) {
        JsonObject out = new JsonObject(), errors = new JsonObject();
        for (String key : List.of("added","skipped","duplicates","capacity")) out.add(key,merged.getAsJsonObject(key).deepCopy());
        JsonObject added = out.getAsJsonObject("added"), skipped = out.getAsJsonObject("skipped");
        for (String kind : added.keySet()) {
            int planned = added.get(kind).getAsInt();
            if (planned == 0) continue;
            int written = 0;
            if (locked && "credentials".equals(kind)) errors.add(kind,SafeHttp.JSON.toJsonTree(ActionErrors.encode(
                new ActionErrors.Failure(ActionErrors.Code.VAULT_LOCKED,"backup"))));
            else try {
                written = writer.write(kind,merged.getAsJsonArray(kind),planned);
                if (written < 0 || written > planned) throw new IllegalStateException("backup writer count invalid");
                if (written < planned) errors.add(kind,SafeHttp.JSON.toJsonTree(ActionErrors.encode(
                    new ActionErrors.Failure(ActionErrors.Code.INVALID_INPUT,"backup"))));
            } catch (Exception failure) {
                written = 0;
                errors.add(kind,SafeHttp.JSON.toJsonTree(ActionErrors.encode(
                    new ActionErrors.Failure(BackupCommit.writeFailure(failure),"backup"))));
            }
            added.addProperty(kind,written);
            skipped.addProperty(kind,skipped.get(kind).getAsInt() + planned - written);
        }
        if (errors.size() > 0) out.add("errors",errors);
        if (merged.has("startSettings")) out.add("startSettings",merged.getAsJsonObject("startSettings"));
        return out;
    }
    static String displayName(String name) {
        if (name == null || name.isBlank() || name.length() > 255 || name.contains("/") || name.contains("\\")) return "";
        return clean(name,255).equals(name) ? name : "";
    }
    static String filename(boolean encrypted) {
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yyyyMMdd",Locale.ROOT);
        return "Mica-backup-" + fmt.format(new java.util.Date()) + (encrypted ? "-encrypted" : "") + ".json";
    }
}
