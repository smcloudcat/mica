package cn.czzu.mica;

import cn.czzu.mica.MainActivity.Tab;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.LinkedHashMap;
import java.util.Map;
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
