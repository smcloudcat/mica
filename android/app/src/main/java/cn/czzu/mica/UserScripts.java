package cn.czzu.mica;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.HttpUrl;

/** A deliberately small, unprivileged userscript subset. No bridge or network capability is added. */
final class UserScripts {
    static final int SOURCE_LIMIT = 256 * 1024;
    static final int METADATA_LIMIT = 16 * 1024;
    static final int STORAGE_LIMIT = 16 * 1024 * 1024;
    static final int SCRIPT_LIMIT = 50;
    static final int PATTERN_LIMIT = 64;
    static final int PATTERN_LENGTH = 512;
    private static final String START = "// ==UserScript==", END = "// ==/UserScript==";
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    private static final Pattern DIRECTIVE = Pattern.compile("^@([A-Za-z][A-Za-z0-9-]*)(?:[ \\t]+(.*))?$");
    private static final Pattern MATCH = Pattern.compile("^(http|https|\\*)://([^/]+)(/.*)$");
    private static final Pattern LABEL = Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");
    private static final Gson JSON = new GsonBuilder().disableHtmlEscaping().setStrictness(Strictness.STRICT).create();
    private static final String STORE_ERROR = "用户脚本私有存储未通过安全校验；已停止加载且未覆盖原文件";
    private final File directory, file;
    private List<Script> scripts = new ArrayList<>();
    private boolean loadFailed;

    static final class Parsed {
        final String name, version, description, source, runAt;
        final List<String> matches, excludeMatches;
        private final List<MatchPattern> includeRules, excludeRules;
        private Parsed(String name, String version, String description, String source, String runAt,
                       List<String> matches, List<String> excludes) {
            this.name = name; this.version = version; this.description = description; this.source = source; this.runAt = runAt;
            this.matches = List.copyOf(matches); this.excludeMatches = List.copyOf(excludes);
            includeRules = new ArrayList<>(); excludeRules = new ArrayList<>();
            for (String pattern : matches) includeRules.add(parsePattern(pattern));
            for (String pattern : excludes) excludeRules.add(parsePattern(pattern));
        }
        Map<String,Object> metadata() {
            Map<String,Object> value = new LinkedHashMap<>();
            value.put("name",name); value.put("version",version); value.put("description",description);
            value.put("matches",new ArrayList<>(matches)); value.put("excludeMatches",new ArrayList<>(excludeMatches));
            return value;
        }
        boolean matches(String raw) {
            HttpUrl url = safeTarget(raw); if (url == null) return false;
            for (MatchPattern rule : excludeRules) if (rule.matches(url)) return false;
            for (MatchPattern rule : includeRules) if (rule.matches(url)) return true;
            return false;
        }
    }
    static final class Script {
        final String id;
        final boolean enabled;
        final Parsed parsed;
        private Script(String id, boolean enabled, Parsed parsed) { this.id = id; this.enabled = enabled; this.parsed = parsed; }
        Map<String,Object> summary() {
            Map<String,Object> value = parsed.metadata(); value.put("id",id); value.put("enabled",enabled); return value;
        }
        private Map<String,Object> stored() { return Map.of("id",id,"enabled",enabled,"source",parsed.source); }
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

    UserScripts(File privateFiles) {
        directory = privateFiles; file = new File(privateFiles,"userscripts.json");
        try { scripts = load(); }
        catch (Exception ignored) { loadFailed = true; scripts.clear(); }
    }
    boolean loadFailed() { return loadFailed; }
    synchronized List<Map<String,Object>> snapshot() {
        List<Map<String,Object>> result = new ArrayList<>(); for (Script script : scripts) result.add(script.summary()); return result;
    }
    synchronized void checkInstall() {
        requireWritable(); if (scripts.size() >= SCRIPT_LIMIT) throw new IllegalStateException("最多安装 50 个用户脚本，请先移除旧项目");
    }
    synchronized Map<String,Object> install(Parsed parsed) throws IOException {
        checkInstall();
        Script script = new Script(UUID.randomUUID().toString(),false,parse(parsed.source));
        List<Script> next = new ArrayList<>(scripts); next.add(script); persist(next); scripts = next; return script.summary();
    }
    synchronized void setEnabled(String id, boolean enabled) throws IOException {
        requireWritable(); int index = index(id); List<Script> next = new ArrayList<>(scripts); Script old = next.get(index);
        next.set(index,new Script(old.id,enabled,old.parsed)); persist(next); scripts = next;
    }
    synchronized void remove(String id) throws IOException {
        requireWritable(); int index = index(id); List<Script> next = new ArrayList<>(scripts); next.remove(index); persist(next); scripts = next;
    }
    private void requireWritable() { if (loadFailed) throw new IllegalStateException(STORE_ERROR); }
    private int index(String id) {
        if (validId(id)) for (int i = 0; i < scripts.size(); i++) if (id.equals(scripts.get(i).id)) return i;
        throw new IllegalArgumentException("用户脚本不存在");
    }
    static boolean validId(String value) { return value != null && ID.matcher(value).matches(); }

    /** The returned program is sent only to a native website WebView, never to the trusted UI. */
    synchronized String injection(String expectedUrl) {
        if (safeTarget(expectedUrl) == null) return "";
        List<Script> matching = new ArrayList<>();
        for (Script script : scripts) if (script.enabled && script.parsed.matches(expectedUrl)) matching.add(script);
        return runner(matching,expectedUrl);
    }
    static String runner(List<Script> scripts, String expectedUrl) {
        if (safeTarget(expectedUrl) == null || scripts.isEmpty()) return "";
        StringBuilder program = new StringBuilder("(()=>{try{if(window.top!==window.self||window.location.href!==");
        program.append(js(expectedUrl)).append("||document.readyState!=='complete')return;");
        // The marker is per Document and script. It is not a privileged interface or an isolation guarantee.
        for (Script script : scripts) {
            if (!script.enabled || !validId(script.id) || !script.parsed.matches(expectedUrl)) continue;
            program.append("if(window.top!==window.self||window.location.href!==").append(js(expectedUrl)).append(")return;");
            program.append("{const key=").append(js("__mica_userscript_" + script.id)).append(";if(!Object.prototype.hasOwnProperty.call(document,key)){Object.defineProperty(document,key,{value:true,enumerable:false,writable:false,configurable:false});try{");
            // Source stays a JSON string until guards pass. It cannot close this wrapper or inherit its lexical scope.
            program.append("const result=(new Function(").append(js(script.parsed.source)).append(")).call(window);if(result&&typeof result.then==='function')Promise.resolve(result).catch(()=>{});");
            program.append("}catch(_){}}}\n");
        }
        return program.append("}catch(_){}})();").toString();
    }
    private static String js(String value) { return JSON.toJson(value).replace("<","\\u003c").replace("\u2028","\\u2028").replace("\u2029","\\u2029"); }

    static Parsed parse(String source) {
        if (source == null || utf8Size(source) > SOURCE_LIMIT) throw new IllegalArgumentException("用户脚本限 256 KiB UTF-8 文本");
        Map<String,String> singles = new LinkedHashMap<>(); List<String> matches = new ArrayList<>(), excludes = new ArrayList<>();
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
                    } else {
                        int maximum;
                        switch (key) {
                            case "name": maximum = 120; break;
                            case "version": maximum = 64; break;
                            case "description": maximum = 500; break;
                            case "namespace": maximum = 200; break;
                            case "grant": case "run-at": maximum = 64; break;
                            case "noframes": maximum = 0; break;
                            default: throw new IllegalArgumentException("用户脚本包含不支持的元数据或权限");
                        }
                        if (singles.containsKey(key)) throw new IllegalArgumentException("用户脚本元数据单值字段重复");
                        if (value.length() > maximum) throw new IllegalArgumentException("用户脚本元数据字段过长");
                        if ((key.equals("name") || key.equals("version")) && value.isEmpty()) throw new IllegalArgumentException("用户脚本名称与版本不能为空");
                        if (key.equals("grant") && !value.equals("none")) throw new IllegalArgumentException("用户脚本仅支持 @grant none；不提供 GM_* 权限");
                        if (key.equals("run-at") && !(value.equals("document-end") || value.equals("document-idle"))) throw new IllegalArgumentException("用户脚本仅支持 document-end 或 document-idle");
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
        return new Parsed(singles.get("name"),singles.getOrDefault("version","1.0"),singles.getOrDefault("description",""),source,
            singles.getOrDefault("run-at","document-end"),matches,excludes);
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
        byte[] bytes;
        try (FileInputStream input = new FileInputStream(file); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384]; int read;
            while ((read = input.read(buffer)) != -1) { if (output.size() + read > STORAGE_LIMIT) throw new IOException(STORE_ERROR); output.write(buffer,0,read); }
            bytes = output.toByteArray();
        }
        String text;
        try { text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (CharacterCodingException error) { throw new IOException(STORE_ERROR); }
        Set<String> ids = new HashSet<>();
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT); reader.beginArray();
            while (reader.hasNext()) {
                if (values.size() >= SCRIPT_LIMIT) throw new IOException(STORE_ERROR);
                reader.beginObject(); Set<String> keys = new HashSet<>(); String id = null, source = null; Boolean enabled = null;
                while (reader.hasNext()) {
                    String key = reader.nextName(); if (!keys.add(key)) throw new IOException(STORE_ERROR);
                    switch (key) {
                        case "id": if (reader.peek() != JsonToken.STRING) throw new IOException(STORE_ERROR); id = reader.nextString(); break;
                        case "source": if (reader.peek() != JsonToken.STRING) throw new IOException(STORE_ERROR); source = reader.nextString(); break;
                        case "enabled": if (reader.peek() != JsonToken.BOOLEAN) throw new IOException(STORE_ERROR); enabled = reader.nextBoolean(); break;
                        default: throw new IOException(STORE_ERROR);
                    }
                }
                reader.endObject();
                if (!validId(id) || !ids.add(id) || source == null || enabled == null) throw new IOException(STORE_ERROR);
                values.add(new Script(id,enabled,parse(source)));
            }
            reader.endArray(); if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException(STORE_ERROR);
        } catch (IllegalArgumentException | IllegalStateException error) { throw new IOException(STORE_ERROR); }
        return values;
    }
    private void persist(List<Script> values) throws IOException {
        List<Map<String,Object>> data = new ArrayList<>(); for (Script value : values) data.add(value.stored());
        byte[] bytes = JSON.toJson(data).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > STORAGE_LIMIT) throw new IllegalStateException("用户脚本私有存储最多 16 MiB，请先移除旧项目");
        if (!directory.isDirectory()) throw new IOException("用户脚本私有目录不可用");
        File temp = new File(directory,"userscripts.json.tmp");
        try {
            try (FileOutputStream output = new FileOutputStream(temp)) { output.write(bytes); output.getFD().sync(); }
            Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException error) { throw new IOException("用户脚本无法安全保存"); }
        finally { if (temp.exists()) temp.delete(); }
    }
}
