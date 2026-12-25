package cn.czzu.mica;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.HttpUrl;

/** A deliberately small userscript subset: page privileges, limited GM helpers and local storage. */
final class UserScripts {
    static final int SOURCE_LIMIT = 256 * 1024;
    static final int METADATA_LIMIT = 16 * 1024;
    static final int STORAGE_LIMIT = 16 * 1024 * 1024;
    static final int SCRIPT_LIMIT = 50;
    static final int PATTERN_LIMIT = 64;
    static final int PATTERN_LENGTH = 512;
    static final int VALUE_LIMIT = 256 * 1024;
    static final int VALUES_LIMIT = 8 * 1024 * 1024;
    static final int VALUE_KEYS = 256;
    static final int VALUE_KEY_LENGTH = 128;
    static final int COMMAND_LIMIT = 20;
    static final int REQUIRE_LIMIT = 6;
    static final int REQUIRE_BYTES = 128 * 1024;
    static final int REQUIRES_TOTAL = 256 * 1024;
    static final int REQUIRE_URL_LENGTH = 1024;
    static final List<String> GRANTS = List.of("GM_getValue", "GM_setValue", "GM_deleteValue", "GM_addStyle", "GM_addElement", "GM_registerMenuCommand");
    private static final List<String> RUN_AT = List.of("document-start", "document-end", "document-idle");
    private static final String START = "// ==UserScript==", END = "// ==/UserScript==";
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    private static final Pattern RUNTIME_ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern DIRECTIVE = Pattern.compile("^@([A-Za-z][A-Za-z0-9-]*)(?:[ \\t]+(.*))?$");
    private static final Pattern MATCH = Pattern.compile("^(http|https|\\*)://([^/]+)(/.*)$");
    private static final Pattern LABEL = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().setStrictness(Strictness.STRICT).create();
    private static final String STORE_ERROR = "用户脚本私有存储未通过安全校验；已停止加载且未覆盖原文件";
    private static final String VALUES_ERROR = "用户脚本数据未通过安全校验；已停止加载且未覆盖原文件";
    private final File directory, file, valuesFile;
    private final String runtime;
    private List<Script> scripts = new ArrayList<>();
    private Map<String, LinkedHashMap<String, JsonElement>> values = new LinkedHashMap<>();
    private boolean loadFailed, valuesFailed;

    static final class Parsed {
        final String name, version, description, source, runAt;
        final List<String> matches, excludeMatches, grants, requires;
        private final List<MatchPattern> includeRules, excludeRules;
        private Parsed(String name, String version, String description, String source, String runAt,
                       List<String> matches, List<String> excludes, List<String> grants, List<String> requires) {
            this.name = name; this.version = version; this.description = description; this.source = source; this.runAt = runAt;
            this.matches = List.copyOf(matches); this.excludeMatches = List.copyOf(excludes); this.grants = List.copyOf(grants);
            this.requires = List.copyOf(requires);
            includeRules = new ArrayList<>(); excludeRules = new ArrayList<>();
            for (String pattern : matches) includeRules.add(parsePattern(pattern));
            for (String pattern : excludes) excludeRules.add(parsePattern(pattern));
        }
        Map<String,Object> metadata() {
            Map<String,Object> value = new LinkedHashMap<>();
            value.put("name",name); value.put("version",version); value.put("description",description);
            value.put("matches",new ArrayList<>(matches)); value.put("excludeMatches",new ArrayList<>(excludeMatches));
            value.put("grants",new ArrayList<>(grants)); value.put("requires",new ArrayList<>(requires)); value.put("runAt",runAt);
            return value;
        }
        boolean matches(String raw) {
            HttpUrl url = safeTarget(raw); if (url == null) return false;
            for (MatchPattern rule : excludeRules) if (rule.matches(url)) return false;
            for (MatchPattern rule : includeRules) if (rule.matches(url)) return true;
            return false;
        }
    }
    static final class Require {
        final String url, sha256, source;
        Require(String url, String sha256, String source) { this.url = url; this.sha256 = sha256; this.source = source; }
    }
    static final class Script {
        final String id;
        final boolean enabled;
        final Parsed parsed;
        final List<Require> requires;
        private Script(String id, boolean enabled, Parsed parsed, List<Require> requires) {
            this.id = id; this.enabled = enabled; this.parsed = parsed; this.requires = List.copyOf(requires);
        }
        Map<String,Object> summary() {
            Map<String,Object> value = parsed.metadata(); value.put("id",id); value.put("enabled",enabled); return value;
        }
        private Map<String,Object> stored() {
            Map<String,Object> value = new LinkedHashMap<>();
            value.put("id",id); value.put("enabled",enabled); value.put("source",parsed.source);
            if (!requires.isEmpty()) {
                List<Map<String,Object>> list = new ArrayList<>();
                for (Require require : requires) {
                    Map<String,Object> entry = new LinkedHashMap<>();
                    entry.put("url",require.url); entry.put("sha256",require.sha256); entry.put("source",require.source); list.add(entry);
                }
                value.put("requires", list);
            }
            return value;
        }
        private String effectiveSource() {
            if (requires.isEmpty()) return parsed.source;
            StringBuilder combined = new StringBuilder();
            for (Require require : requires) combined.append(require.source).append("\n;\n");
            return combined.append(parsed.source).toString();
        }
    }
    static final class StartScript {
        final String scriptId;
        final Set<String> origins;
        final String program;
        StartScript(String scriptId, Set<String> origins, String program) { this.scriptId = scriptId; this.origins = Set.copyOf(origins); this.program = program; }
    }
    static final class PollResult {
        final boolean changed, commandsPresent;
        final List<Map<String,String>> commands;
        PollResult(boolean changed, boolean commandsPresent, List<Map<String,String>> commands) {
            this.changed = changed; this.commandsPresent = commandsPresent; this.commands = List.copyOf(commands);
        }
    }
    private static final class MatchPattern {
        final String scheme, host, path;
        MatchPattern(String scheme, String host, String path) { this.scheme = scheme; this.host = host; this.path = path; }
        boolean matches(HttpUrl url) {
            if (!(scheme.equals("*") || scheme.equals(url.scheme()))) return false;
            String actualHost = url.host();
            if (!host.equals("*")) {
                if (host.startsWith("*.")) {
                    String suffix = host.substring(2);
                    if (!(actualHost.equals(suffix) || actualHost.endsWith("." + suffix))) return false;
                } else if (!host.equals(actualHost)) return false;
            }
            String query = url.encodedQuery();
            return glob(path,url.encodedPath() + (query == null ? "" : "?" + query));
        }
    }

    UserScripts(File privateFiles, String runtimeProgram) {
        directory = privateFiles; file = new File(privateFiles,"userscripts.json"); valuesFile = new File(privateFiles,"userscript-values.json");
        runtime = runtimeProgram == null ? "" : runtimeProgram;
        try { scripts = load(); }
        catch (Exception ignored) { loadFailed = true; scripts.clear(); }
        try { values = loadValues(); }
        catch (Exception ignored) { valuesFailed = true; values.clear(); }
    }
    boolean loadFailed() { return loadFailed; }
    boolean valuesFailed() { return valuesFailed; }
    synchronized boolean enabled(String id) {
        if (!validId(id)) return false;
        for (Script script : scripts) if (script.id.equals(id)) return script.enabled;
        return false;
    }
    synchronized List<Map<String,Object>> snapshot() {
        List<Map<String,Object>> result = new ArrayList<>(); for (Script script : scripts) result.add(script.summary()); return result;
    }
    synchronized void checkInstall() {
        requireWritable(); if (scripts.size() >= SCRIPT_LIMIT) throw new IllegalStateException("最多安装 50 个用户脚本，请先移除旧项目");
    }
    synchronized Map<String,Object> install(Parsed parsed) throws IOException {
        if (parsed == null || !parsed.requires.isEmpty()) throw new IllegalArgumentException("用户脚本缺少依赖数据");
        return install(parsed, List.of());
    }
    synchronized Map<String,Object> install(Parsed parsed, List<Require> requires) throws IOException {
        checkInstall();
        if (parsed == null) throw new IllegalArgumentException("用户脚本无效");
        Parsed fresh = parse(parsed.source);
        List<Require> checked = validateRequires(fresh, requires);
        Script script = new Script(UUID.randomUUID().toString(),false,fresh,checked);
        List<Script> next = new ArrayList<>(scripts); next.add(script); persist(next); scripts = next; return script.summary();
    }
    synchronized void setEnabled(String id, boolean enabled) throws IOException {
        requireWritable(); int index = index(id); List<Script> next = new ArrayList<>(scripts); Script old = next.get(index);
        next.set(index,new Script(old.id,enabled,old.parsed,old.requires)); persist(next); scripts = next;
    }
    synchronized void remove(String id) throws IOException {
        requireWritable(); int index = index(id); List<Script> next = new ArrayList<>(scripts); next.remove(index); persist(next); scripts = next;
        if (values.remove(id) != null && !valuesFailed) {
            try { persistValues(values); }
            catch (IOException error) { valuesFailed = true; }
        }
    }
    // 0.8.1：备份恢复先在后台线程规划（解析、校验依赖、编码），再由跨存储事务提交文件；
    // 主线程只在提交成功后替换内存列表，避免主线程做重活或出现“内存已改、磁盘失败”。
    static final class ImportPlan {
        final List<Script> next;
        final int added;
        final byte[] bytes;
        ImportPlan(List<Script> next, int added, byte[] bytes) { this.next = next; this.added = added; this.bytes = bytes; }
    }
    synchronized ImportPlan planImportBackup(com.google.gson.JsonArray rows) throws java.io.IOException {
        requireWritable();
        if (rows == null) return new ImportPlan(scripts, 0, null);
        List<Script> next = new ArrayList<>(scripts);
        java.util.Set<String> existing = new java.util.HashSet<>();
        for (Script script : scripts) existing.add(script.id);
        int added = 0;
        for (JsonElement element : rows) {
            if (!element.isJsonObject() || next.size() >= SCRIPT_LIMIT) continue;
            JsonObject row = element.getAsJsonObject();
            String id = str(row,"id"), source = str(row,"source");
            if (!validId(id) || existing.contains(id) || source.isEmpty() || utf8Size(source) > SOURCE_LIMIT) continue;
            try {
                Parsed parsed = parse(source);
                List<Require> requires = new ArrayList<>();
                if (row.has("requires") && row.get("requires").isJsonArray()) for (JsonElement r : row.getAsJsonArray("requires")) {
                    if (!r.isJsonObject()) continue;
                    JsonObject o = r.getAsJsonObject();
                    String u = str(o,"url"), h = str(o,"sha256"), s = str(o,"source");
                    if (u.startsWith("https://") && h.matches("(?i)[0-9a-f]{64}")) requires.add(new Require(u,h,s));
                }
                List<Require> checked = validateRequires(parsed,requires);
                boolean enabled = row.has("enabled") && row.get("enabled").isJsonPrimitive() && row.get("enabled").getAsBoolean();
                next.add(new Script(id,enabled,parsed,checked));
                existing.add(id); added++;
            } catch (RuntimeException ignored) {}
        }
        if (added == 0) return new ImportPlan(scripts, 0, null);
        return new ImportPlan(next, added, encode(next));
    }
    synchronized void applyImport(ImportPlan plan) {
        if (plan != null && plan.added > 0) scripts = plan.next;
    }
    synchronized int importBackup(com.google.gson.JsonArray rows) throws java.io.IOException {
        ImportPlan plan = planImportBackup(rows);
        if (plan.added > 0) { persist(plan.next); scripts = plan.next; }
        return plan.added;
    }
    private static String str(JsonObject obj, String key) {
        return obj.has(key) && obj.get(key).isJsonPrimitive() && obj.get(key).getAsJsonPrimitive().isString() ? obj.get(key).getAsString() : "";
    }
    private void requireWritable() { if (loadFailed) throw new IllegalStateException(STORE_ERROR); }
    private int index(String id) {
        if (validId(id)) for (int i = 0; i < scripts.size(); i++) if (id.equals(scripts.get(i).id)) return i;
        throw new IllegalArgumentException("用户脚本不存在");
    }
    static boolean validId(String value) { return value != null && ID.matcher(value).matches(); }
    static boolean validNonce(String value) { return value != null && RUNTIME_ID.matcher(value).matches(); }
    static boolean validValueKey(String key) { return key != null && !key.isEmpty() && key.length() <= VALUE_KEY_LENGTH; }
    private static long valueBytes(JsonElement value) { return JSON.toJson(value).getBytes(StandardCharsets.UTF_8).length; }
    static String sha256(String source) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte value : digest) hex.append(String.format(Locale.ROOT,"%02x", value & 255));
            return hex.toString();
        } catch (Exception unavailable) { throw new IllegalStateException("无法校验脚本依赖"); }
    }
    static String decodeRequire(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > REQUIRE_BYTES) throw new IllegalArgumentException("依赖脚本为空或超过 128 KiB 上限");
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) { throw new IllegalArgumentException("依赖脚本不是有效的 UTF-8 文本"); }
        if (text.startsWith("\ufeff")) text = text.substring(1);
        if (text.isBlank()) throw new IllegalArgumentException("依赖脚本为空");
        if (utf8Size(text) > REQUIRE_BYTES) throw new IllegalArgumentException("依赖脚本超过 128 KiB 上限");
        return text;
    }
    private static List<Require> validateRequires(Parsed parsed, List<Require> stored) {
        List<String> urls = parsed.requires;
        if (urls.isEmpty()) {
            if (stored != null && !stored.isEmpty()) throw new IllegalArgumentException("用户脚本依赖数据无效");
            return List.of();
        }
        if (stored == null || stored.size() != urls.size()) throw new IllegalArgumentException("用户脚本缺少依赖数据");
        List<Require> result = new ArrayList<>();
        int total = 0;
        for (int i = 0; i < urls.size(); i++) {
            Require entry = stored.get(i);
            if (entry == null || !urls.get(i).equals(entry.url) || entry.sha256 == null || !entry.sha256.matches("[0-9a-f]{64}")
                    || entry.source == null || entry.source.isEmpty()) throw new IllegalArgumentException("用户脚本依赖数据无效");
            int bytes;
            try { bytes = utf8Size(entry.source); } catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("用户脚本依赖数据无效"); }
            if (bytes > REQUIRE_BYTES) throw new IllegalArgumentException("用户脚本依赖超过 128 KiB 上限");
            if (!sha256(entry.source).equals(entry.sha256)) throw new IllegalArgumentException("用户脚本依赖校验失败");
            total += bytes;
            if (total > REQUIRES_TOTAL) throw new IllegalArgumentException("用户脚本依赖总大小超过 256 KiB 上限");
            result.add(entry);
        }
        return result;
    }

    private List<List<Object>> valuePairs(String scriptId) {
        List<List<Object>> pairs = new ArrayList<>();
        Map<String,JsonElement> stored = values.get(scriptId);
        if (stored != null) for (Map.Entry<String,JsonElement> entry : stored.entrySet()) {
            List<Object> pair = new ArrayList<>(); pair.add(entry.getKey()); pair.add(entry.getValue()); pairs.add(pair);
        }
        return pairs;
    }
    private Map<String,Object> entry(Script script, String nonce, boolean start) {
        Map<String,Object> entry = new LinkedHashMap<>();
        entry.put("id",script.id); entry.put("nonce",nonce); entry.put("source",script.effectiveSource());
        entry.put("grants",new ArrayList<>(script.parsed.grants)); entry.put("values",valuePairs(script.id));
        if (start) {
            entry.put("patterns",new ArrayList<>(script.parsed.matches)); entry.put("excludeMatches",new ArrayList<>(script.parsed.excludeMatches));
            entry.put("runAt","start");
        } else entry.put("runAt",script.parsed.runAt);
        return entry;
    }
    private static String nonceFor(Map<String,String> nonces, String scriptId) {
        String nonce = nonces.get(scriptId);
        if (!validNonce(nonce)) { nonce = UUID.randomUUID().toString(); nonces.put(scriptId, nonce); }
        return nonce;
    }

    /** The returned program is sent only to a native website WebView, never to the trusted UI. */
    synchronized String injection(String expectedUrl, Map<String,String> nonces) {
        if (runtime.isEmpty() || nonces == null || safeTarget(expectedUrl) == null) return "";
        List<Map<String,Object>> entries = new ArrayList<>();
        for (Script script : scripts) if (script.enabled && script.parsed.matches(expectedUrl)) {
            entries.add(entry(script, nonceFor(nonces, script.id), false));
            if (entries.size() >= SCRIPT_LIMIT) break;
        }
        if (entries.isEmpty()) return "";
        Map<String,Object> config = new LinkedHashMap<>();
        config.put("stage","end"); config.put("url",expectedUrl); config.put("scripts",entries);
        return "(" + runtime + ")(" + rawJson(JSON.toJson(config)) + ")";
    }
    synchronized List<StartScript> startScripts(Map<String,String> nonces) {
        List<StartScript> result = new ArrayList<>();
        if (runtime.isEmpty() || nonces == null) return result;
        for (Script script : scripts) {
            if (!script.enabled || !"document-start".equals(script.parsed.runAt)) continue;
            Set<String> origins = originRules(script.parsed.matches);
            if (origins.isEmpty()) continue;
            Map<String,Object> config = new LinkedHashMap<>();
            config.put("stage","start"); config.put("scripts", List.of(entry(script, nonceFor(nonces, script.id), true)));
            result.add(new StartScript(script.id, origins, "(" + runtime + ")(" + rawJson(JSON.toJson(config)) + ")"));
            if (result.size() >= SCRIPT_LIMIT) break;
        }
        return result;
    }
    static Set<String> originRules(List<String> matches) {
        Set<String> rules = new LinkedHashSet<>();
        for (String pattern : matches) {
            MatchPattern parsed = parsePattern(pattern);
            if (parsed.host.equals("*")) { Set<String> all = new LinkedHashSet<>(); all.add("*"); return all; }
            List<String> schemes = parsed.scheme.equals("*") ? List.of("http","https") : List.of(parsed.scheme);
            for (String scheme : schemes) {
                if (parsed.host.startsWith("*.")) {
                    String suffix = parsed.host.substring(2);
                    rules.add(scheme + "://" + suffix);
                    rules.add(scheme + "://*." + suffix);
                } else rules.add(scheme + "://" + parsed.host);
            }
        }
        return rules;
    }
    static String pollProgram(Collection<String> nonces) {
        if (nonces == null || nonces.isEmpty()) return "";
        List<List<String>> pairs = new ArrayList<>();
        for (String nonce : nonces) if (validNonce(nonce)) pairs.add(List.of(nonce, "__mica_userscript_rt_" + nonce));
        if (pairs.isEmpty()) return "";
        return "(()=>{try{const out=[];const pairs=" + rawJson(JSON.toJson(pairs)) + ";for(let i=0;i<pairs.length;i++){const f=document[pairs[i][1]];if(typeof f==='function'){try{const r=f('poll');if(typeof r==='string'&&r)out.push([pairs[i][0],r]);}catch(e){}}}return JSON.stringify(out);}catch(e){return '[]';}})()";
    }
    static String invokeProgram(String nonce, String commandId) {
        if (!validNonce(nonce) || commandId == null || !commandId.matches("c[0-9]{1,3}")) throw new IllegalArgumentException("脚本命令无效");
        return "(()=>{try{const f=document[" + js("__mica_userscript_rt_" + nonce) + "];if(typeof f!=='function')return false;return f('invoke'," + js(commandId) + ")==='1';}catch(e){return false;}})()";
    }
    private static JsonElement strictElement(String text) throws IOException {
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement value = JSON.getAdapter(JsonElement.class).read(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException(VALUES_ERROR);
            return value;
        } catch (IOException error) { throw error; }
        catch (RuntimeException error) { throw new IOException(VALUES_ERROR); }
    }
    private static final PollResult EMPTY_POLL = new PollResult(false,false,List.of());
    synchronized PollResult applyPoll(String scriptId, String raw) throws IOException {
        if (!validId(scriptId) || raw == null || raw.isEmpty() || raw.length() > 2 * 1024 * 1024) return EMPTY_POLL;
        JsonElement root;
        try { root = strictElement(raw); } catch (Exception invalid) { return EMPTY_POLL; }
        if (root == null || !root.isJsonObject()) return EMPTY_POLL;
        JsonObject data = root.getAsJsonObject();
        for (String key : data.keySet()) if (!List.of("v","d","c").contains(key)) return EMPTY_POLL;
        LinkedHashMap<String,JsonElement> current = values.get(scriptId);
        LinkedHashMap<String,JsonElement> next = current == null ? new LinkedHashMap<>() : new LinkedHashMap<>(current);
        boolean changed = false;
        if (data.has("v")) {
            JsonElement element = data.get("v");
            if (!element.isJsonArray() || element.getAsJsonArray().size() > VALUE_KEYS) return EMPTY_POLL;
            for (JsonElement pairElement : element.getAsJsonArray()) {
                if (!pairElement.isJsonArray() || pairElement.getAsJsonArray().size() != 2) continue;
                JsonArray pair = pairElement.getAsJsonArray();
                JsonElement keyElement = pair.get(0);
                if (keyElement == null || !keyElement.isJsonPrimitive() || !keyElement.getAsJsonPrimitive().isString()) continue;
                String key = keyElement.getAsString();
                if (!validValueKey(key)) continue;
                JsonElement value = pair.get(1);
                long bytes;
                try { bytes = valueBytes(value); } catch (RuntimeException invalid) { continue; }
                if (bytes > VALUE_LIMIT) continue;
                long used = 0;
                try {
                    for (Map.Entry<String,JsonElement> item : next.entrySet()) used += utf8Size(item.getKey()) + valueBytes(item.getValue());
                    if (next.containsKey(key)) used -= utf8Size(key) + valueBytes(next.get(key));
                } catch (RuntimeException invalid) { continue; }
                if (!next.containsKey(key) && next.size() >= VALUE_KEYS) continue;
                if (used + utf8Size(key) + bytes > VALUE_LIMIT) continue;
                if (!Objects.equals(next.get(key), value)) { next.put(key, value); changed = true; }
            }
        }
        if (data.has("d")) {
            JsonElement element = data.get("d");
            if (!element.isJsonArray() || element.getAsJsonArray().size() > VALUE_KEYS) return EMPTY_POLL;
            for (JsonElement keyElement : element.getAsJsonArray()) {
                if (keyElement == null || !keyElement.isJsonPrimitive() || !keyElement.getAsJsonPrimitive().isString()) continue;
                String key = keyElement.getAsString();
                if (!validValueKey(key)) continue;
                if (next.remove(key) != null) changed = true;
            }
        }
        boolean commandsPresent = false;
        List<Map<String,String>> commands = new ArrayList<>();
        if (data.has("c")) {
            JsonElement element = data.get("c");
            if (element.isJsonArray() && element.getAsJsonArray().size() <= COMMAND_LIMIT) {
                boolean valid = true;
                Set<String> seen = new HashSet<>();
                List<Map<String,String>> parsed = new ArrayList<>();
                for (JsonElement pairElement : element.getAsJsonArray()) {
                    if (!pairElement.isJsonArray() || pairElement.getAsJsonArray().size() != 2) { valid = false; break; }
                    JsonArray pair = pairElement.getAsJsonArray();
                    JsonElement idElement = pair.get(0), captionElement = pair.get(1);
                    if (idElement == null || captionElement == null || !idElement.isJsonPrimitive() || !idElement.getAsJsonPrimitive().isString()
                            || !captionElement.isJsonPrimitive() || !captionElement.getAsJsonPrimitive().isString()) { valid = false; break; }
                    String localId = idElement.getAsString(), caption = trim(captionElement.getAsString());
                    if (!localId.matches("c[0-9]{1,3}") || !seen.add(localId) || caption.isEmpty() || caption.length() > 60) { valid = false; break; }
                    Map<String,String> command = new LinkedHashMap<>(); command.put("id",localId); command.put("caption",caption); parsed.add(command);
                }
                if (valid) { commandsPresent = true; commands = parsed; }
            }
        }
        if (changed) {
            values.put(scriptId, next);
            if (!valuesFailed) {
                try { persistValues(values); }
                catch (IOException error) { valuesFailed = true; throw error; }
            }
        }
        return new PollResult(changed, commandsPresent, commands);
    }
    private static String js(String value) { return JSON.toJson(value).replace("<","\\u003c").replace("\u2028","\\u2028").replace("\u2029","\\u2029"); }
    private static String rawJson(String json) { return json.replace("<","\\u003c").replace("\u2028","\\u2028").replace("\u2029","\\u2029"); }

    static Parsed parse(String source) {
        if (source == null || utf8Size(source) > SOURCE_LIMIT) throw new IllegalArgumentException("用户脚本限 256 KiB UTF-8 文本");
        Map<String,String> singles = new LinkedHashMap<>(); List<String> matches = new ArrayList<>(), excludes = new ArrayList<>(), requires = new ArrayList<>();
        List<String> grants = new ArrayList<>(); Set<String> seenGrants = new HashSet<>(); boolean grantNone = false;
        int offset = source.startsWith("\ufeff") ? 1 : 0, metadataBytes = offset == 1 ? 3 : 0; boolean started = false, ended = false;
        while (offset <= source.length()) {
            int end = offset;
            while (end < source.length() && source.charAt(end) != '\n' && source.charAt(end) != '\r') end++;
            String rawLine = source.substring(offset,end); metadataBytes += utf8Size(rawLine);
            if (metadataBytes > METADATA_LIMIT) throw new IllegalArgumentException("用户脚本元数据限 16 KiB UTF-8");
            if (rawLine.indexOf('\ufeff') >= 0) throw new IllegalArgumentException("BOM 仅可出现在用户脚本文件开头");
            String line = trim(rawLine);
            if (!started) {
                if (!line.isEmpty()) {
                    if (!START.equals(line)) throw new IllegalArgumentException("首个非空白行必须是用户脚本元数据起始标记");
                    started = true;
                }
            } else if (END.equals(line)) { ended = true; break; }
            else if (!line.isEmpty()) {
                if (!line.startsWith("//")) throw new IllegalArgumentException("用户脚本元数据每行必须为注释");
                String content = trim(line.substring(2));
                if (!content.isEmpty()) {
                    Matcher directive = DIRECTIVE.matcher(content);
                    if (!directive.matches()) throw new IllegalArgumentException("用户脚本元数据格式无效");
                    String key = directive.group(1), value = directive.group(2) == null ? "" : trim(directive.group(2));
                    if (controls(value)) throw new IllegalArgumentException("用户脚本元数据不能包含控制字符");
                    if (key.equals("match") || key.equals("exclude-match")) {
                        List<String> target = key.equals("match") ? matches : excludes;
                        if (target.size() >= PATTERN_LIMIT) throw new IllegalArgumentException("每类匹配规则最多 64 条");
                        parsePattern(value); target.add(value);
                    } else if (key.equals("require")) {
                        if (requires.size() >= REQUIRE_LIMIT) throw new IllegalArgumentException("@require 最多 6 条");
                        String normalized = requireUrl(value);
                        if (requires.contains(normalized)) throw new IllegalArgumentException("@require 不能重复");
                        requires.add(normalized);
                    } else if (key.equals("grant")) {
                        if (value.length() > 64) throw new IllegalArgumentException("用户脚本元数据字段过长");
                        if (!value.equals("none") && !GRANTS.contains(value)) throw new IllegalArgumentException("不支持该 @grant；仅支持有限的 GM_* 子集");
                        if (!seenGrants.add(value)) throw new IllegalArgumentException("用户脚本元数据 @grant 不能重复");
                        if (value.equals("none")) grantNone = true; else grants.add(value);
                    } else {
                        int maximum;
                        switch (key) {
                            case "name": maximum = 120; break;
                            case "version": maximum = 64; break;
                            case "description": maximum = 500; break;
                            case "namespace": maximum = 200; break;
                            case "run-at": maximum = 64; break;
                            case "noframes": maximum = 0; break;
                            default: throw new IllegalArgumentException("用户脚本包含不支持的元数据或权限");
                        }
                        if (singles.containsKey(key)) throw new IllegalArgumentException("用户脚本元数据单值字段重复");
                        if (value.length() > maximum) throw new IllegalArgumentException("用户脚本元数据字段过长");
                        if ((key.equals("name") || key.equals("version")) && value.isEmpty()) throw new IllegalArgumentException("用户脚本名称与版本不能为空");
                        if (key.equals("run-at") && !RUN_AT.contains(value)) throw new IllegalArgumentException("用户脚本仅支持 document-start、document-end 或 document-idle");
                        singles.put(key,value);
                    }
                }
            }
            if (end == source.length()) break;
            int newlineBytes = source.charAt(end) == '\r' && end + 1 < source.length() && source.charAt(end + 1) == '\n' ? 2 : 1;
            metadataBytes += newlineBytes; offset = end + newlineBytes;
        }
        if (!started || !ended) throw new IllegalArgumentException("用户脚本缺少完整元数据标记");
        if (!singles.containsKey("name") || matches.isEmpty()) throw new IllegalArgumentException("用户脚本必须有一个 @name 及至少一个 @match");
        if (grantNone && !grants.isEmpty()) throw new IllegalArgumentException("@grant none 不能与 GM_* 权限同时声明");
        return new Parsed(singles.get("name"),singles.getOrDefault("version","1.0"),singles.getOrDefault("description",""),source,
            singles.getOrDefault("run-at","document-end"),matches,excludes,grants,requires);
    }

    private static String requireUrl(String value) {
        if (value == null || value.isEmpty() || value.length() > REQUIRE_URL_LENGTH) throw new IllegalArgumentException("@require 地址为空或过长");
        HttpUrl target = safeTarget(value);
        if (target == null || !target.isHttps()) throw new IllegalArgumentException("@require 仅支持不含凭据的公网 HTTPS 地址");
        if (target.fragment() != null) throw new IllegalArgumentException("@require 地址不能包含片段");
        return target.toString();
    }

    private static MatchPattern parsePattern(String value) {
        if (value == null || value.length() > PATTERN_LENGTH || value.isEmpty() || controls(value) || value.indexOf('\\') >= 0 || value.indexOf('#') >= 0)
            throw new IllegalArgumentException("匹配规则格式无效或超过 512 字符");
        for (int i = 0; i < value.length(); i++) if (whitespace(value.charAt(i))) throw new IllegalArgumentException("匹配规则不能包含空白字符");
        Matcher match = MATCH.matcher(value);
        if (!match.matches()) throw new IllegalArgumentException("匹配规则仅支持 http、https 或 * 协议，且须包含路径");
        String host = match.group(2).toLowerCase(Locale.ROOT);
        if (!host.equals("*") && !dnsHost(host.startsWith("*.") ? host.substring(2) : host)) throw new IllegalArgumentException("匹配规则主机须为完整 ASCII 域名、*.域名或 *，不接受端口或凭据");
        return new MatchPattern(match.group(1),host,match.group(3));
    }
    private static boolean dnsHost(String value) {
        if (value == null || value.length() > 253 || !value.contains(".") || value.endsWith(".")) return false;
        for (String label : value.split("\\.",-1)) if (!LABEL.matcher(label).matches()) return false;
        return true;
    }
    /** No DNS lookup: ordinary website permissions are unchanged; numeric private/reserved targets are refused. */
    static HttpUrl safeTarget(String raw) {
        try {
            if (raw == null || raw.isEmpty() || raw.length() > 8192 || !raw.equals(trim(raw)) || controls(raw) || raw.indexOf('\\') >= 0) return null;
            for (int i = 0; i < raw.length(); i++) if (whitespace(raw.charAt(i))) return null;
            int separator = raw.indexOf("://"); if (separator <= 0) return null;
            String scheme = raw.substring(0,separator).toLowerCase(Locale.ROOT);
            if (!(scheme.equals("http") || scheme.equals("https"))) return null;
            int authorityEnd = separator + 3;
            while (authorityEnd < raw.length() && "/?#".indexOf(raw.charAt(authorityEnd)) < 0) authorityEnd++;
            String authority = raw.substring(separator + 3,authorityEnd);
            if (authority.isEmpty() || authority.contains("@")) return null;
            HttpUrl value = SafeHttp.url(raw,false); String host = value.host().toLowerCase(Locale.ROOT);
            if (host.equals("appassets.androidplatform.net") || host.endsWith(".appassets.androidplatform.net")) return null;
            for (String suffix : new String[]{"localhost","local","internal","home","lan","localdomain"}) if (host.equals(suffix) || host.endsWith("." + suffix)) return null;
            SafeHttp.requirePublicHostname(host);
            if (host.contains(":")) {
                if (!host.matches("[0-9a-f:.]+") || !SafeHttp.isPublic(InetAddress.getByName(host))) return null;
            } else {
                if (!dnsHost(host)) return null;
                if (host.matches("[0-9.]+")) {
                    String[] parts = host.split("\\.",-1); if (parts.length != 4) return null;
                    for (String part : parts) if (!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part) > 255) return null;
                    if (!SafeHttp.isPublic(InetAddress.getByName(host))) return null;
                }
            }
            return value;
        } catch (Exception ignored) { return null; }
    }
    /** Only * is special. Greedy wildcard matching avoids regex backtracking on hostile paths. */
    static boolean glob(String pattern, String value) {
        int p = 0, v = 0, star = -1, resume = -1;
        while (v < value.length()) {
            if (p < pattern.length() && pattern.charAt(p) != '*' && pattern.charAt(p) == value.charAt(v)) { p++; v++; }
            else if (p < pattern.length() && pattern.charAt(p) == '*') { star = p++; resume = v; }
            else if (star >= 0) { p = star + 1; v = ++resume; }
            else return false;
        }
        while (p < pattern.length() && pattern.charAt(p) == '*') p++;
        return p == pattern.length();
    }
    static int utf8Size(String value) {
        int bytes = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x7f) bytes++;
            else if (c <= 0x7ff) bytes += 2;
            else if (Character.isHighSurrogate(c)) {
                if (i + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(++i))) throw new IllegalArgumentException("用户脚本不是有效 Unicode 文本");
                bytes += 4;
            } else if (Character.isLowSurrogate(c)) throw new IllegalArgumentException("用户脚本不是有效 Unicode 文本");
            else bytes += 3;
        }
        return bytes;
    }
    private static boolean controls(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x1f || c >= 0x7f && c <= 0x9f || c >= 0x202a && c <= 0x202e || c >= 0x2066 && c <= 0x2069) return true;
        }
        return false;
    }
    private static boolean whitespace(char c) {
        return c >= '\t' && c <= '\r' || c == ' ' || c == '\u00a0' || c == '\u1680' || c >= '\u2000' && c <= '\u200a'
            || c == '\u2028' || c == '\u2029' || c == '\u202f' || c == '\u205f' || c == '\u3000' || c == '\ufeff';
    }
    private static String trim(String value) {
        int first = 0, end = value.length();
        while (first < end && whitespace(value.charAt(first))) first++;
        while (end > first && whitespace(value.charAt(end - 1))) end--;
        return value.substring(first,end);
    }

    private List<Script> load() throws IOException {
        List<Script> values = new ArrayList<>(); if (!file.exists()) return values;
        if (!file.isFile() || file.length() > STORAGE_LIMIT) throw new IOException(STORE_ERROR);
        String text = readText(file, STORAGE_LIMIT, STORE_ERROR);
        Set<String> ids = new HashSet<>();
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT); reader.beginArray();
            while (reader.hasNext()) {
                if (values.size() >= SCRIPT_LIMIT) throw new IOException(STORE_ERROR);
                reader.beginObject(); Set<String> keys = new HashSet<>(); String id = null, source = null; Boolean enabled = null; List<Require> requires = null;
                while (reader.hasNext()) {
                    String key = reader.nextName(); if (!keys.add(key)) throw new IOException(STORE_ERROR);
                    switch (key) {
                        case "id": if (reader.peek() != JsonToken.STRING) throw new IOException(STORE_ERROR); id = reader.nextString(); break;
                        case "source": if (reader.peek() != JsonToken.STRING) throw new IOException(STORE_ERROR); source = reader.nextString(); break;
                        case "enabled": if (reader.peek() != JsonToken.BOOLEAN) throw new IOException(STORE_ERROR); enabled = reader.nextBoolean(); break;
                        case "requires": {
                            if (reader.peek() != JsonToken.BEGIN_ARRAY) throw new IOException(STORE_ERROR);
                            List<Require> list = new ArrayList<>();
                            reader.beginArray();
                            while (reader.hasNext()) {
                                if (list.size() >= REQUIRE_LIMIT || reader.peek() != JsonToken.BEGIN_OBJECT) throw new IOException(STORE_ERROR);
                                reader.beginObject(); Set<String> fields = new HashSet<>(); String url = null, hash = null, body = null;
                                while (reader.hasNext()) {
                                    String name = reader.nextName(); if (!fields.add(name)) throw new IOException(STORE_ERROR);
                                    switch (name) {
                                        case "url": if (reader.peek() != JsonToken.STRING) throw new IOException(STORE_ERROR); url = reader.nextString(); break;
                                        case "sha256": if (reader.peek() != JsonToken.STRING) throw new IOException(STORE_ERROR); hash = reader.nextString(); break;
                                        case "source": if (reader.peek() != JsonToken.STRING) throw new IOException(STORE_ERROR); body = reader.nextString(); break;
                                        default: throw new IOException(STORE_ERROR);
                                    }
                                }
                                reader.endObject();
                                if (url == null || hash == null || body == null) throw new IOException(STORE_ERROR);
                                list.add(new Require(url,hash,body));
                            }
                            reader.endArray();
                            requires = list;
                            break;
                        }
                        default: throw new IOException(STORE_ERROR);
                    }
                }
                reader.endObject();
                if (!validId(id) || !ids.add(id) || source == null || enabled == null) throw new IOException(STORE_ERROR);
                Parsed parsed = parse(source);
                List<Require> checked = validateRequires(parsed, requires == null ? List.of() : requires);
                values.add(new Script(id,enabled,parsed,checked));
            }
            reader.endArray(); if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException(STORE_ERROR);
        } catch (IllegalArgumentException | IllegalStateException error) { throw new IOException(STORE_ERROR); }
        return values;
    }
    private Map<String, LinkedHashMap<String, JsonElement>> loadValues() throws IOException {
        Map<String, LinkedHashMap<String, JsonElement>> result = new LinkedHashMap<>();
        if (!valuesFile.exists()) return result;
        if (!valuesFile.isFile() || valuesFile.length() > VALUES_LIMIT) throw new IOException(VALUES_ERROR);
        String text = readText(valuesFile, VALUES_LIMIT, VALUES_ERROR);
        JsonElement root = strictElement(text);
        if (root == null || !root.isJsonArray() || root.getAsJsonArray().size() > SCRIPT_LIMIT) throw new IOException(VALUES_ERROR);
        for (JsonElement entryElement : root.getAsJsonArray()) {
            if (!entryElement.isJsonObject()) throw new IOException(VALUES_ERROR);
            JsonObject entry = entryElement.getAsJsonObject();
            if (entry.size() != 2 || !entry.has("id") || !entry.has("values")) throw new IOException(VALUES_ERROR);
            JsonElement idElement = entry.get("id"), pairsElement = entry.get("values");
            if (idElement == null || !idElement.isJsonPrimitive() || !idElement.getAsJsonPrimitive().isString()) throw new IOException(VALUES_ERROR);
            String id = idElement.getAsString();
            if (!validId(id) || result.containsKey(id)) throw new IOException(VALUES_ERROR);
            if (pairsElement == null || !pairsElement.isJsonArray() || pairsElement.getAsJsonArray().size() > VALUE_KEYS) throw new IOException(VALUES_ERROR);
            LinkedHashMap<String, JsonElement> map = new LinkedHashMap<>();
            long used = 0;
            for (JsonElement pairElement : pairsElement.getAsJsonArray()) {
                if (!pairElement.isJsonArray() || pairElement.getAsJsonArray().size() != 2) throw new IOException(VALUES_ERROR);
                JsonArray pair = pairElement.getAsJsonArray();
                JsonElement keyElement = pair.get(0);
                if (keyElement == null || !keyElement.isJsonPrimitive() || !keyElement.getAsJsonPrimitive().isString()) throw new IOException(VALUES_ERROR);
                String key = keyElement.getAsString();
                if (!validValueKey(key) || map.containsKey(key)) throw new IOException(VALUES_ERROR);
                JsonElement value = pair.get(1);
                long bytes;
                try { bytes = valueBytes(value) + utf8Size(key); } catch (RuntimeException invalid) { throw new IOException(VALUES_ERROR); }
                if (bytes > VALUE_LIMIT) throw new IOException(VALUES_ERROR);
                used += bytes;
                if (used > VALUE_LIMIT) throw new IOException(VALUES_ERROR);
                map.put(key, value);
            }
            result.put(id, map);
        }
        return result;
    }
    private static String readText(File source, int limit, String error) throws IOException {
        byte[] bytes;
        try (FileInputStream input = new FileInputStream(source); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384]; int read;
            while ((read = input.read(buffer)) != -1) { if (output.size() + read > limit) throw new IOException(error); output.write(buffer,0,read); }
            bytes = output.toByteArray();
        }
        try { return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (CharacterCodingException invalid) { throw new IOException(error); }
    }
    private byte[] encode(List<Script> values) throws IOException {
        List<Map<String,Object>> data = new ArrayList<>(); for (Script value : values) data.add(value.stored());
        byte[] bytes = JSON.toJson(data).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > STORAGE_LIMIT) throw new IllegalStateException("用户脚本私有存储最多 16 MiB，请先移除旧项目");
        if (!directory.isDirectory()) throw new IOException("用户脚本私有目录不可用");
        return bytes;
    }
    private void persist(List<Script> values) throws IOException {
        byte[] bytes = encode(values);
        File temp = new File(directory,"userscripts.json.tmp");
        try {
            try (FileOutputStream output = new FileOutputStream(temp)) { output.write(bytes); output.getFD().sync(); }
            Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException error) { throw new IOException("用户脚本无法安全保存"); }
        finally { if (temp.exists()) temp.delete(); }
    }
    private void persistValues(Map<String, LinkedHashMap<String, JsonElement>> data) throws IOException {
        JsonArray entries = new JsonArray();
        for (Map.Entry<String, LinkedHashMap<String, JsonElement>> item : data.entrySet()) {
            if (item.getValue().isEmpty()) continue;
            JsonObject entry = new JsonObject(); entry.addProperty("id", item.getKey());
            JsonArray pairs = new JsonArray();
            for (Map.Entry<String, JsonElement> value : item.getValue().entrySet()) {
                JsonArray pair = new JsonArray(); pair.add(value.getKey()); pair.add(value.getValue()); pairs.add(pair);
            }
            entry.add("values", pairs); entries.add(entry);
        }
        byte[] bytes = JSON.toJson(entries).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > VALUES_LIMIT) throw new IOException("用户脚本数据超过 8 MiB 上限");
        if (!directory.isDirectory()) throw new IOException("用户脚本私有目录不可用");
        File temp = new File(directory,"userscript-values.json.tmp");
        try {
            try (FileOutputStream output = new FileOutputStream(temp)) { output.write(bytes); output.getFD().sync(); }
            Files.move(temp.toPath(),valuesFile.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException error) { throw new IOException("用户脚本数据无法保存"); }
        finally { if (temp.exists()) temp.delete(); }
    }
}
