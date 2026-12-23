package cn.czzu.mica;

import cn.czzu.mica.MainActivity.Tab;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Validations and preferences for page commands from trusted chrome. */
final class PageTools {
    private static final Pattern CHROME = Pattern.compile("\\bChrome/([0-9]{1,4})\\.");
    private PageTools() {}

    static boolean matchesPage(Tab tab, MainActivity.ViewportState viewport, String webUrl, JsonObject payload) {
        JsonElement revision = payload.get("documentRevision"), expected = payload.get("expectedUrl");
        return tab != null && viewport.matches(payload,tab.id) && tab.documentRevision > 0
            && revision != null && revision.isJsonPrimitive() && revision.getAsJsonPrimitive().isNumber()
            && Long.toString(tab.documentRevision).equals(revision.getAsString())
            && expected != null && expected.isJsonPrimitive() && expected.getAsJsonPrimitive().isString()
            && tab.url.equals(expected.getAsString()) && tab.url.equals(webUrl)
            && tab.loaded && !tab.loading && tab.error.isEmpty() && SessionState.webUrl(tab.url) && SafeHttp.webUrl(tab.url);
    }
    static String shareableLink(Tab tab) {
        if (tab.isPrivate) throw new IllegalStateException("请在普通网页复制或分享链接");
        return tab.url;
    }
    static boolean wallpaperHome(Tab tab, String id, long document) {
        return tab != null && !tab.isPrivate && SessionState.HOME.equals(tab.url)
            && tab.id.equals(id) && tab.documentRevision == document;
    }
    private static okhttp3.HttpUrl regularUrl(Tab tab) {
        if (tab == null || tab.isPrivate || !SessionState.webUrl(tab.url))
            throw new IllegalStateException("请在普通网页中操作");
        return SafeHttp.url(tab.url,false);
    }
    // WebStorage's unit of deletion is a registrable domain, NOT the origin in the address bar.
    static String clearDomain(Tab tab) {
        okhttp3.HttpUrl url = regularUrl(tab);
        String domain;
        try { domain = url.topPrivateDomain(); }
        catch (IllegalStateException unavailable) { throw new IllegalStateException("无法读取域名后缀表，未清除网站数据"); }
        return verifiedDomain(url.host(),domain);
    }
    static String verifiedDomain(String host, String domain) {
        if (domain == null || !domain.contains(".") || host.endsWith(".") || !(host.equals(domain) || host.endsWith("." + domain))
                || "appassets.androidplatform.net".equals(domain) || "appassets.androidplatform.net".endsWith("." + domain))
            throw new IllegalStateException("无法安全确定本站数据清理范围");
        return domain;
    }

    private static final Set<String> LOCAL_SUFFIXES = Set.of("localhost","local","internal","lan","home","test","example",
        "invalid","localdomain","onion","arpa","corp","private","intranet","alt");
    static String translation(Tab tab, String target, String source) {
        okhttp3.HttpUrl url = regularUrl(tab);
        String host = url.host(), suffix = host.substring(host.lastIndexOf('.') + 1);
        if (!url.isHttps() || !host.contains(".") || host.contains(":") || suffix.isEmpty() || LOCAL_SUFFIXES.contains(suffix)
                || suffix.matches("[0-9]+|0x[0-9a-f]*")) throw new IllegalArgumentException("只能翻译公开的 HTTPS 网页");
        if (!List.of("zh-CN","zh-TW","en","ja").contains(target)) throw new IllegalArgumentException("不支持该翻译语言");
        // Compare the exact address the user previewed, not a decoded or re-encoded equivalent.
        if (source.length() > 1600 || !tab.url.split("[?#]",2)[0].equals(source))
            throw new IllegalArgumentException("翻译地址已变化或过长，请重新确认");
        return SafeHttp.url("https://translate.google.com/translate",true).newBuilder()
            .addQueryParameter("sl","auto").addQueryParameter("tl",target).addQueryParameter("u",source).build().toString();
    }

    // The expression executes in an untrusted page. Read only the allow-listed fields, enforcing
    // types and size during parsing instead of materialising arbitrary JSON trees or forwarding JS.
    static Map<String,Object> article(String raw) {
        if (raw == null || raw.length() > 620000 || raw.equals("null")) return null;
        try (JsonReader input = new JsonReader(new StringReader(raw))) {
            input.setStrictness(Strictness.STRICT);
            String title = null;
            Boolean truncated = null;
            List<String> paragraphs = null;
            input.beginObject();
            while (input.hasNext()) {
                switch (input.nextName()) {
                    case "title":
                        if (title != null || input.peek() != JsonToken.STRING) return null;
                        title = input.nextString();
                        if (title.length() > 240) return null;
                        break;
                    case "truncated":
                        if (truncated != null || input.peek() != JsonToken.BOOLEAN) return null;
                        truncated = input.nextBoolean();
                        break;
                    case "paragraphs":
                        if (paragraphs != null) return null;
                        paragraphs = new ArrayList<>();
                        int length = 0;
                        input.beginArray();
                        while (input.hasNext()) {
                            if (paragraphs.size() >= 800 || input.peek() != JsonToken.STRING) return null;
                            String value = input.nextString();
                            length += value.length();
                            if (value.isBlank() || length > 100000) return null;
                            paragraphs.add(value);
                        }
                        input.endArray();
                        break;
                    default: return null;
                }
            }
            input.endObject();
            if (input.peek() != JsonToken.END_DOCUMENT || title == null || truncated == null || paragraphs == null || paragraphs.isEmpty()) return null;
            return Map.of("title",title,"paragraphs",paragraphs,"truncated",truncated);
        } catch (IOException | RuntimeException malformed) { return null; }
    }
    static String desktopAgent(String mobile) {
        Matcher version = CHROME.matcher(mobile);
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"
            + (version.find() ? version.group(1) : "120") + ".0.0.0 Safari/537.36";
    }

    /** Key by exact canonical host, not domain suffix, path, port or scheme. Only the regular map is persisted. */
    static final class SiteZoom {
        static final int LIMIT = 200;
        private final Map<String,Integer> regular = new LinkedHashMap<>(), temporary = new LinkedHashMap<>();

        private static String host(String url) {
            if (!SessionState.webUrl(url)) return "";
            try {
                String host = SafeHttp.url(url,false).host();
                if (host.endsWith(".")) host = host.substring(0,host.length()-1);
                return host.length() <= 253 ? host : "";
            } catch (IllegalArgumentException invalid) { return ""; }
        }
        private static int percent(JsonElement zoom) {
            if (zoom != null && zoom.isJsonPrimitive() && zoom.getAsJsonPrimitive().isNumber()
                    && zoom.getAsString().matches("[5-9]0|1[0-9]0|200")) return zoom.getAsInt();
            throw new IllegalArgumentException("网页缩放应为 50 至 200 之间的整十数");
        }
        int get(String url, boolean isPrivate) { return (isPrivate ? temporary : regular).getOrDefault(host(url),100); }
        void set(String url, boolean isPrivate, JsonElement zoom) {
            String key = host(url);
            if (key.isEmpty()) throw new IllegalArgumentException("此网页无法设置缩放");
            put(isPrivate ? temporary : regular,key,percent(zoom));
        }
        private void put(Map<String,Integer> values, String key, int zoom) {
            values.remove(key); // Move a newly set preference to the most recent end.
            if (zoom != 100) values.put(key,zoom);
            if (values.size() > LIMIT) values.remove(values.keySet().iterator().next());
        }
        void clearPrivate() { temporary.clear(); }
        String encode() { return SafeHttp.JSON.toJson(regular); }
        void restore(String raw) {
            if (raw == null || raw.length() > 64 * 1024) return;
            JsonObject data;
            try { data = SafeHttp.JSON.fromJson(raw,JsonObject.class); }
            catch (RuntimeException invalid) { return; }
            if (data == null) return;
            for (Map.Entry<String,JsonElement> row : data.entrySet()) {
                String key = row.getKey();
                String authority = key.indexOf(':') < 0 ? key : "[" + key + "]";
                if (key.isEmpty() || key.length() > 253 || !key.equals(host("https://" + authority + "/"))) continue;
                try { put(regular,key,percent(row.getValue())); }
                catch (IllegalArgumentException ignored) { /* Ignore a damaged value, never coerce it. */ }
            }
        }
    }
}
