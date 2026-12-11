package com.mica.browser.plugin;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 插件清单（manifest.json）。
 *
 * <pre>
 * {
 *   "id": "copy-unlock",
 *   "name": "解除复制限制",
 *   "version": "1.0",
 *   "description": "去掉网页的 user-select / 右键限制，长按即可选中复制",
 *   "author": "Mica",
 *   "matches": ["*://*&#47;*"],
 *   "run_at": "end",              // start | end
 *   "js": "main.js",
 *   "css": "style.css",           // 可省略
 *   "default_enabled": true
 * }
 * </pre>
 */
public final class PluginManifest {

    public String id = "";
    public String name = "";
    public String version = "1.0";
    public String description = "";
    public String author = "";
    public final List<String> matches = new ArrayList<>();
    public String runAt = "end";
    public String js = "";
    public String css = "";
    public boolean defaultEnabled = true;
    /** 由 .user.js 转换而来（油猴脚本）。 */
    public boolean userscript = false;
    /**
     * 清单里声明的权限（未规范化）。
     *
     * <p>为 {@code null} 表示清单里根本没写 {@code permissions} 这个字段 —— 与
     * 「写了一个空数组」不同：前者走兼容默认值，后者是「明确不需要任何权限」。</p>
     */
    public List<String> permissions;
    /** 实际生效的权限集合（已规范化；没声明时是默认值）。 */
    private transient java.util.Set<String> effectivePermissions;

    public static PluginManifest parse(String json) throws Exception {
        JSONObject o = new JSONObject(json);
        PluginManifest m = new PluginManifest();
        m.id = o.optString("id", "").trim();
        m.name = o.optString("name", "").trim();
        m.version = o.optString("version", "1.0");
        m.description = o.optString("description", "");
        m.author = o.optString("author", "");
        m.runAt = o.optString("run_at", "end").toLowerCase(Locale.ROOT);
        m.js = o.optString("js", "");
        m.css = o.optString("css", "");
        m.defaultEnabled = o.optBoolean("default_enabled", true);
        m.userscript = o.optBoolean("userscript", false);
        org.json.JSONArray arr = o.optJSONArray("matches");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) m.matches.add(arr.optString(i, ""));
        }
        if (m.matches.isEmpty()) m.matches.add("*://*/*");
        org.json.JSONArray perms = o.optJSONArray("permissions");
        if (perms != null) {
            m.permissions = new ArrayList<>();
            for (int i = 0; i < perms.length(); i++) m.permissions.add(perms.optString(i, ""));
        }
        return m;
    }

    /** 清单是否显式声明了 permissions 字段。 */
    public boolean permissionsDeclared() {
        return permissions != null;
    }

    /** 生效的权限集合（含未声明时的默认值）。 */
    public java.util.Set<String> effectivePermissions() {
        if (effectivePermissions == null) {
            effectivePermissions = PluginPermissions.effective(PluginPermissions.normalize(permissions));
        }
        return effectivePermissions;
    }

    public boolean has(String perm) {
        return PluginPermissions.granted(effectivePermissions(), perm);
    }


    /**
     * 解析油猴脚本（.user.js）的元数据块。
     *
     * <pre>
     * // ==UserScript==
     * // @name         网页增强
     * // @match        https://*.example.com/*
     * // @run-at       document-end
     * // ==/UserScript==
     * </pre>
     *
     * @match 直接按 glob 用；@include 若是正则则粗粒度转成 glob。
     */
    public static PluginManifest parseUserscript(String text, String fallbackName) {
        return parseUserscript(text, fallbackName, I18n::s);
    }

    static PluginManifest parseUserscript(String text, String fallbackName,
                                          java.util.function.IntFunction<String> strings) {
        PluginManifest m = new PluginManifest();
        m.userscript = true;
        m.js = "main.js";
        m.runAt = "end";
        if (text == null) text = "";
        boolean inBlock = false;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if (line.startsWith("//")) line = line.substring(2).trim();
            else if (line.startsWith("/*") || line.startsWith("*")) line = line.replaceFirst("^[/\\*]+", "").trim();
            if (line.startsWith("==UserScript==")) {
                inBlock = true;
                continue;
            }
            if (line.startsWith("==/UserScript==")) {
                inBlock = false;
                continue;
            }
            if (!inBlock) continue;
            int sp = line.indexOf(' ');
            if (sp <= 0) continue;
            String key = line.substring(0, sp).toLowerCase(Locale.ROOT);
            String val = line.substring(sp + 1).trim();
            if (val.isEmpty()) continue;
            switch (key) {
                case "@name":
                    if (m.name.isEmpty()) m.name = val;
                    break;
                case "@version":
                    m.version = val;
                    break;
                case "@description":
                    if (m.description.isEmpty()) m.description = val;
                    break;
                case "@author":
                    if (m.author.isEmpty()) m.author = val;
                    break;
                case "@match":
                    pattern(m, val);
                    break;
                case "@include":
                    pattern(m, includeToGlob(val));
                    break;
                case "@run-at":
                    String v = val.toLowerCase(Locale.ROOT);
                    m.runAt = v.contains("start") ? "start" : "end";
                    break;
                default:
                    break;
            }
        }
        if (m.name.isEmpty()) {
            m.name = fallbackName == null || fallbackName.isEmpty() ? strings.apply(R.string.p34_module_userscript) : fallbackName;
        }
        if (m.matches.isEmpty()) m.matches.add("*://*/*");
        m.id = "us-" + Integer.toHexString(m.name.hashCode());
        if (m.description.isEmpty()) m.description = strings.apply(R.string.p34_module_userscript);
        if (m.author.isEmpty()) m.author = "user";
        return m;
    }

    private static void pattern(PluginManifest m, String p) {
        if (p == null || p.isEmpty()) return;
        // Chrome 的 @match 允许 <all_urls>
        if ("<all_urls>".equals(p)) {
            m.matches.add("*://*/*");
            return;
        }
        m.matches.add(p);
    }

    /** @include 可能是 /regex/，这里粗粒度转成 glob（够用且不会误伤）。 */
    private static String includeToGlob(String v) {
        if (v.length() > 2 && v.startsWith("/") && v.endsWith("/")) {
            String body = v.substring(1, v.length() - 1);
            body = body.replace("^", "").replace("$", "").replace("\\.", ".");
            // 正则里常见的 \/ 要还原成 /，否则转出来的 glob 永远匹配不上
            body = body.replace("\\/", "/");
            body = body.replace(".*", "*").replace(".+", "*").replace("\\?", "?");
            return body;
        }
        return v;
    }

    public String toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("name", name);
            o.put("version", version);
            o.put("description", description);
            o.put("author", author);
            o.put("run_at", runAt);
            o.put("js", js);
            o.put("css", css);
            o.put("default_enabled", defaultEnabled);
            if (userscript) o.put("userscript", true);
            if (permissions != null) {
                org.json.JSONArray perms = new org.json.JSONArray();
                for (String s : permissions) perms.put(s);
                o.put("permissions", perms);
            }
            org.json.JSONArray arr = new org.json.JSONArray();
            for (String s : matches) arr.put(s);
            o.put("matches", arr);
            return o.toString(2);
        } catch (Exception e) {
            return "{}";
        }
    }

    /** 这个插件是否应该在当前地址注入。 */
    public boolean matches(String url) {
        if (url == null || url.isEmpty()) return false;
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false;
        for (String p : matches) {
            if (glob(p, url)) return true;
        }
        return false;
    }

    /** 支持 * 通配的简单 glob（经典双指针回溯，不碰正则）。 */
    static boolean glob(String p, String s) {
        if (p == null || p.isEmpty()) return false;
        int pi = 0, si = 0, star = -1, mark = 0;
        while (si < s.length()) {
            if (pi < p.length() && p.charAt(pi) == s.charAt(si)) {
                pi++;
                si++;
            } else if (pi < p.length() && p.charAt(pi) == '*') {
                star = pi++;
                mark = si;
            } else if (star >= 0) {
                pi = star + 1;
                si = ++mark;
            } else {
                return false;
            }
        }
        while (pi < p.length() && p.charAt(pi) == '*') pi++;
        return pi == p.length();
    }

    public boolean runsAtStart() {
        return "start".equals(runAt);
    }
}
