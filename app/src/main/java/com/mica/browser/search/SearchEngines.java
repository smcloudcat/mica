package com.mica.browser.search;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/** 搜索引擎与地址解析。 */
public final class SearchEngines {

    public static class Engine {
        public final String id, name, searchUrl, suggestUrl;

        public Engine(String id, String name, String searchUrl, String suggestUrl) {
            this.id = id;
            this.name = name;
            this.searchUrl = searchUrl;
            this.suggestUrl = suggestUrl;
        }
    }

    public static final List<Engine> ALL = new ArrayList<>();

    static {
        ALL.add(new Engine("bing", "必应", "https://www.bing.com/search?q=", "https://api.bing.com/osjson.aspx?query="));
        ALL.add(new Engine("baidu", "百度", "https://www.baidu.com/s?wd=", "https://suggestion.baidu.com/su?wd="));
        ALL.add(new Engine("google", "Google", "https://www.google.com/search?q=", ""));
        ALL.add(new Engine("sogou", "搜狗", "https://www.sogou.com/web?query=", ""));
        ALL.add(new Engine("ddg", "DuckDuckGo", "https://duckduckgo.com/?q=", ""));
        ALL.add(new Engine("yandex", "Yandex", "https://yandex.com/search/?text=", ""));
        ALL.add(new Engine("quark", "夸克", "https://quark.sm.cn/s?q=", ""));
    }

    private SearchEngines() {}

    public static Engine byId(String id) {
        for (Engine e : ALL) if (e.id.equals(id)) return e;
        return ALL.get(0);
    }

    public static String encode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return s;
        }
    }

    /** 判断输入像不像网址。 */
    public static boolean looksLikeUrl(String input) {
        if (input == null) return false;
        String s = input.trim();
        if (s.isEmpty()) return false;
        if (s.startsWith("mica://") || s.startsWith("file://")) return true;
        if (s.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")) return true;
        if (s.startsWith("localhost")) return true;
        if (s.contains(" ")) return false;
        // 形如 example.com / 1.2.3.4 / example.com/path
        String hostPart = s.split("/")[0];
        if (hostPart.matches("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?$")) return true;
        if (hostPart.contains(".") && hostPart.matches("^[^\\s/]+\\.[^\\s/]{2,}(:\\d+)?$")) return true;
        return false;
    }

    public static String toUrl(String input, String engineId) {
        if (input == null) return "";
        String s = input.trim();
        if (s.isEmpty()) return "";
        if (s.startsWith("mica://")) return s;
        if (s.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")) return s;
        if (looksLikeUrl(s)) return "https://" + s;
        return byId(engineId).searchUrl + encode(s);
    }

    public static String pretty(String url) {
        if (url == null) return "";
        String s = url;
        if (s.startsWith("https://")) s = s.substring(8);
        else if (s.startsWith("http://")) s = s.substring(7);
        if (s.startsWith("www.")) s = s.substring(4);
        if (s.endsWith("/") && s.length() > 1) s = s.substring(0, s.length() - 1);
        return s;
    }

    public static String host(String url) {
        try {
            java.net.URL u = new java.net.URL(url);
            String h = u.getHost();
            return h == null ? "" : h;
        } catch (Exception e) {
            return "";
        }
    }

    public static String origin(String url) {
        try {
            java.net.URL u = new java.net.URL(url);
            return u.getProtocol() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        } catch (Exception e) {
            return "";
        }
    }
}
