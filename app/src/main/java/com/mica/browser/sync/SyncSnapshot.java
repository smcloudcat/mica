package com.mica.browser.sync;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Versioned, bounded, pure-Java snapshot. No Android/JSON runtime is required. */
public final class SyncSnapshot {
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    public static final int MAX_BOOKMARKS = 10000;
    public static final int MAX_PLUGINS = 512;
    public static final Set<String> SETTING_KEYS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "theme", "search", "font_scale", "no_image", "hide_bars", "night_mode",
            "night_start", "night_end", "night_invert", "read_font", "read_theme", "update_auto")));

    public static final class Bookmark {
        public final String url, title;
        public final long ts;
        public Bookmark(String url, String title, long ts) {
            validateBookmark(url, title, ts);
            this.url = url; this.title = title; this.ts = ts;
        }
    }
    public final List<Bookmark> bookmarks;
    public final Map<String, Object> settings;
    public final Map<String, Boolean> plugins;

    public SyncSnapshot(List<Bookmark> bookmarks, Map<String, ?> settings, Map<String, Boolean> plugins) {
        require(bookmarks != null && bookmarks.size() <= MAX_BOOKMARKS, "Too many bookmarks");
        require(settings != null && plugins != null && plugins.size() <= MAX_PLUGINS, "Invalid objects");
        Set<String> urls = new HashSet<>();
        for (Bookmark b : bookmarks) {
            require(b != null, "Null bookmark");
            validateBookmark(b.url, b.title, b.ts);
            require(urls.add(b.url), "Duplicate bookmark URL");
        }
        Map<String, Object> safe = new LinkedHashMap<>();
        for (Map.Entry<String, ?> e : settings.entrySet()) safe.put(e.getKey(), validateSetting(e.getKey(), e.getValue()));
        for (Map.Entry<String, Boolean> e : plugins.entrySet()) {
            require(validPluginId(e.getKey()) && e.getValue() != null, "Invalid plugin switch");
        }
        this.bookmarks = Collections.unmodifiableList(new ArrayList<>(bookmarks));
        this.settings = Collections.unmodifiableMap(safe);
        this.plugins = Collections.unmodifiableMap(new LinkedHashMap<>(plugins));
    }

    public static boolean validPluginId(String id) { return id != null && id.matches("[A-Za-z0-9_-]{1,64}"); }
    private static void validateBookmark(String url, String title, long ts) {
        require(url != null && url.length() <= 8192 && title != null && title.length() <= 4096 && ts >= 0, "Invalid bookmark");
        checkText(url); checkText(title);
        try {
            URI u = new URI(url);
            require(("https".equalsIgnoreCase(u.getScheme()) || "http".equalsIgnoreCase(u.getScheme()))
                    && u.getHost() != null && !u.getHost().isEmpty() && u.getRawUserInfo() == null
                    && (u.getPort() == -1 || u.getPort() >= 1 && u.getPort() <= 65535), "Unsafe bookmark URL");
            for (int i = 0; i < url.length(); i++) require(!Character.isWhitespace(url.charAt(i)) && !Character.isISOControl(url.charAt(i)), "Invalid URL character");
        } catch (java.net.URISyntaxException e) { throw new IllegalArgumentException("Invalid bookmark URL", e); }
    }
    private static void checkText(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) require(++i < text.length() && Character.isLowSurrogate(text.charAt(i)), "Invalid Unicode");
            else require(!Character.isLowSurrogate(c), "Invalid Unicode");
        }
    }
    public static Object validateSetting(String key, Object value) {
        require(SETTING_KEYS.contains(key), "Setting is not allowlisted");
        switch (key) {
            case "search":
                require(value instanceof String && Arrays.asList("bing", "baidu", "google", "sogou", "ddg", "yandex", "quark").contains(value), "Invalid search engine");
                return value;
            case "no_image": case "hide_bars": case "night_invert": case "update_auto":
                require(value instanceof Boolean, "Expected boolean"); return value;
            default:
                require(value instanceof Integer || value instanceof Long, "Expected integer");
                long n = ((Number) value).longValue();
                int min = 0, max = 2;
                switch (key) {
                    case "font_scale": min = 80; max = 150; break;
                    case "read_font": min = 80; max = 200; break;
                    case "read_theme": min = -1; break;
                    case "night_mode": max = 3; break;
                    case "night_start": case "night_end": max = 23; break;
                }
                require(n >= min && n <= max, "Setting out of range"); return (int) n;
        }
    }
    public byte[] toBytes() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", 1); root.put("version", 1);
        List<Object> rows = new ArrayList<>();
        for (Bookmark b : bookmarks) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("url", b.url); row.put("title", b.title); row.put("ts", b.ts); rows.add(row);
        }
        root.put("bookmarks", rows); root.put("settings", settings); root.put("plugins", plugins);
        StringBuilder out = new StringBuilder(); writeJson(out, root);
        byte[] bytes = out.toString().getBytes(StandardCharsets.UTF_8);
        require(bytes.length <= MAX_BYTES, "Snapshot exceeds 2 MiB"); return bytes;
    }
    public static SyncSnapshot parse(byte[] bytes) {
        require(bytes != null && bytes.length > 0 && bytes.length <= MAX_BYTES, "Snapshot exceeds 2 MiB or is empty");
        String text;
        try { text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (CharacterCodingException e) { throw new IllegalArgumentException("Invalid UTF-8", e); }
        Parser p = new Parser(text); Object value = p.value(0); p.space(); require(p.pos == text.length(), "Trailing JSON data");
        Map<String, Object> root = object(value);
        require(root.keySet().equals(new HashSet<>(Arrays.asList("schema", "version", "bookmarks", "settings", "plugins"))), "Invalid snapshot fields");
        require(Long.valueOf(1).equals(root.get("schema")) && Long.valueOf(1).equals(root.get("version")), "Unsupported snapshot version");
        Object rows = root.get("bookmarks"); require(rows instanceof List && ((List<?>) rows).size() <= MAX_BOOKMARKS, "Invalid bookmarks");
        List<Bookmark> bookmarks = new ArrayList<>();
        for (Object raw : (List<?>) rows) {
            Map<String, Object> row = object(raw);
            require(row.keySet().equals(new HashSet<>(Arrays.asList("url", "title", "ts"))), "Invalid bookmark fields");
            require(row.get("url") instanceof String && row.get("title") instanceof String && row.get("ts") instanceof Long, "Invalid bookmark types");
            bookmarks.add(new Bookmark((String) row.get("url"), (String) row.get("title"), (Long) row.get("ts")));
        }
        Map<String, Object> rawPlugins = object(root.get("plugins"));
        require(rawPlugins.size() <= MAX_PLUGINS, "Too many plugins");
        Map<String, Boolean> plugins = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : rawPlugins.entrySet()) {
            require(e.getValue() instanceof Boolean, "Invalid plugin switch"); plugins.put(e.getKey(), (Boolean) e.getValue());
        }
        return new SyncSnapshot(bookmarks, object(root.get("settings")), plugins);
    }
    @SuppressWarnings("unchecked") private static Map<String, Object> object(Object o) {
        require(o instanceof Map, "Expected object"); return (Map<String, Object>) o;
    }
    private static void require(boolean ok, String message) { if (!ok) throw new IllegalArgumentException(message); }
    private static void writeJson(StringBuilder out, Object o) {
        require(out.length() <= MAX_BYTES, "Snapshot exceeds 2 MiB");
        if (o instanceof Map) {
            out.append('{'); boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o).entrySet()) {
                if (!first) out.append(','); first = false; writeJson(out, e.getKey()); out.append(':'); writeJson(out, e.getValue());
            } out.append('}');
        } else if (o instanceof List) {
            out.append('['); boolean first = true;
            for (Object v : (List<?>) o) { if (!first) out.append(','); first = false; writeJson(out, v); } out.append(']');
        } else if (o instanceof String) {
            out.append('"'); String s = (String) o;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '"' || c == '\\') out.append('\\').append(c);
                else if (c < 32) out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                else out.append(c);
            } out.append('"');
        } else out.append(o);
    }
    /** Intentionally strict JSON subset: integers only, no null, duplicates or coercion. */
    private static final class Parser {
        final String s; int pos, nodes;
        Parser(String s) { this.s = s; }
        void space() { while (pos < s.length() && " \r\n\t".indexOf(s.charAt(pos)) >= 0) pos++; }
        char take() { require(pos < s.length(), "Truncated JSON"); return s.charAt(pos++); }
        Object value(int depth) {
            require(depth <= 8 && ++nodes <= 100000, "JSON complexity limit"); space();
            require(pos < s.length(), "Missing JSON value"); char c = s.charAt(pos);
            if (c == '{') {
                pos++; Map<String, Object> out = new LinkedHashMap<>(); space();
                if (pos < s.length() && s.charAt(pos) == '}') { pos++; return out; }
                do {
                    space(); require(pos < s.length() && s.charAt(pos) == '"', "Expected key"); String key = string();
                    require(!out.containsKey(key), "Duplicate JSON key"); space(); require(take() == ':', "Expected colon");
                    out.put(key, value(depth + 1)); space(); c = take();
                    if (c == '}') return out; require(c == ',', "Expected comma");
                } while (true);
            }
            if (c == '[') {
                pos++; List<Object> out = new ArrayList<>(); space();
                if (pos < s.length() && s.charAt(pos) == ']') { pos++; return out; }
                do { out.add(value(depth + 1)); space(); c = take(); if (c == ']') return out; require(c == ',', "Expected comma"); } while (true);
            }
            if (c == '"') return string();
            if (s.startsWith("true", pos)) { pos += 4; return true; }
            if (s.startsWith("false", pos)) { pos += 5; return false; }
            int start = pos;
            if (c == '-') pos++;
            require(pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9', "Expected integer");
            if (s.charAt(pos) == '0') pos++;
            else while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            try { return Long.parseLong(s.substring(start, pos)); }
            catch (NumberFormatException e) { throw new IllegalArgumentException("Integer overflow", e); }
        }
        String string() {
            require(take() == '"', "Expected string"); StringBuilder out = new StringBuilder();
            while (true) {
                char c = take(); if (c == '"') break; require(c >= 32, "Unescaped control character");
                if (c == '\\') {
                    c = take();
                    switch (c) {
                        case '"': case '\\': case '/': break;
                        case 'b': c = '\b'; break; case 'f': c = '\f'; break;
                        case 'n': c = '\n'; break; case 'r': c = '\r'; break; case 't': c = '\t'; break;
                        case 'u':
                            int n = 0; for (int i = 0; i < 4; i++) { int d = Character.digit(take(), 16); require(d >= 0, "Invalid escape"); n = n * 16 + d; }
                            c = (char) n; break;
                        default: throw new IllegalArgumentException("Invalid escape");
                    }
                }
                out.append(c); require(out.length() <= 8192, "String too long");
            }
            String text = out.toString(); checkText(text); return text;
        }
    }
}
