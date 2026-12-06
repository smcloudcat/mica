package com.mica.browser.web;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Adblock Plus 语法的一个实用子集：解析 + 匹配。
 *
 * <p>纯 Java、无 Android 依赖，方便单测。支持的语法：
 * <ul>
 *   <li>{@code ||host^} —— 主机名锚定（含子域），{@code ^} 表示分隔符或结尾</li>
 *   <li>{@code |prefix} / {@code suffix|} —— 首/尾锚定</li>
 *   <li>{@code *} —— 任意字符</li>
 *   <li>{@code @@} —— 例外规则（命中则放行）</li>
 *   <li>{@code ##selector} —— 元素隐藏，可选 host 前缀</li>
 *   <li>{@code !} 开头为注释，{@code [Adblock...]} 为头部，{@code $} 后的修饰符忽略</li>
 * </ul>
 *
 * <p>刻意**不支持**正则规则（{@code /.../}），第三方规则里正则写法边界多，
 * 一旦解析跑偏就是大面积误杀，而误杀用户是看不见的。
 */
public final class AdRules {

    /** 一条匹配规则。 */
    private static final class Rule {
        final Pattern re;
        final String raw;
        final boolean allow;

        Rule(Pattern re, String raw, boolean allow) {
            this.re = re;
            this.raw = raw;
            this.allow = allow;
        }
    }

    private final List<Rule> blocks = new ArrayList<>();
    private final List<Rule> allows = new ArrayList<>();
    /** host（或 "*"）-> 选择器列表。 */
    private final Map<String, Set<String>> hides = new HashMap<>();
    private int skipped;

    public static AdRules empty() {
        return new AdRules();
    }

    /** 解析多行规则文本并累积到当前实例。 */
    public AdRules parse(String text) {
        if (text == null) return this;
        for (String line : text.split("\n")) {
            add(line);
        }
        return this;
    }

    /** 解析单行；不合法或不支持的规则静默跳过并计数。 */
    public void add(String rawLine) {
        if (rawLine == null) return;
        String line = rawLine.trim();
        if (line.isEmpty()) return;
        // BOM 与 Windows 换行残留
        if (line.charAt(0) == '\uFEFF') line = line.substring(1).trim();
        if (line.isEmpty()) return;
        if (line.startsWith("!") || line.startsWith("[") || line.startsWith("#@")) return;
        // 纯注释型（# 开头但非 ## / #?#）
        if (line.charAt(0) == '#' && !line.startsWith("##")) return;

        int hash = line.indexOf("##");
        if (hash >= 0) {
            addHide(line.substring(0, hash), line.substring(hash + 2));
            return;
        }

        boolean allow = line.startsWith("@@");
        if (allow) line = line.substring(2);

        // 修饰符（$third-party / $domain / $script / $csp 等）不能直接丢掉：
        // 丢掉了「仅第三方」就变成「所有请求」，会把站点自己的 CSS/JS 也干掉。
        // 这些语义依赖上下文，实现里没有，宁可整条跳过。
        if (line.indexOf('$') >= 0) {
            skipped++;
            return;
        }
        line = line.trim();
        if (line.isEmpty()) return;

        Pattern re = compile(line);
        if (re == null) {
            skipped++;
            return;
        }
        (allow ? allows : blocks).add(new Rule(re, rawLine.trim(), allow));
    }

    private void addHide(String hostPart, String selectors) {
        String host = hostPart.trim().toLowerCase();
        if (host.isEmpty()) host = "*";
        // 排除型（~example.com##.ad）不支持，直接跳过：忽略排除会误藏
        if (host.startsWith("~")) {
            skipped++;
            return;
        }
        // 只支持单 host，多 host 逗号串按逐个登记
        List<String> hosts = new ArrayList<>();
        for (String h : host.split(",")) {
            h = h.trim();
            if (h.isEmpty()) continue;
            if (h.startsWith("~")) return;
            hosts.add(h);
        }
        if (hosts.isEmpty()) return;
        for (String sel : selectors.split(",")) {
            sel = sel.trim();
            if (sel.isEmpty()) continue;
            // 只收 CSS 选择器：#、.、[、*、字母开头的元素名
            char c = sel.charAt(0);
            if (!(c == '#' || c == '.' || c == '[' || c == '*' || Character.isLetter(c))) continue;
            if (sel.contains("{") || sel.contains("}")) continue;
            for (String h : hosts) {
                Set<String> set = hides.get(h);
                if (set == null) {
                    set = new LinkedHashSet<>();
                    hides.put(h, set);
                }
                set.add(sel);
            }
        }
    }

    // ---------------------------------------------------------------- 匹配

    /** 命中例外规则直接放行；否则命中拦截规则即拦。 */
    public boolean blocked(String url) {
        if (url == null || url.isEmpty()) return false;
        String u = url.toLowerCase();
        for (int i = 0; i < allows.size(); i++) {
            if (allows.get(i).re.matcher(u).find()) return false;
        }
        for (int i = 0; i < blocks.size(); i++) {
            if (blocks.get(i).re.matcher(u).find()) return true;
        }
        return false;
    }

    /** 给某个页面拼元素隐藏 CSS（全局规则 + 该 host 及其父域规则）。 */
    public String hideCss(String pageUrl) {
        if (hides.isEmpty()) return "";
        String host = hostOf(pageUrl);
        if (host == null) return "";

        Set<String> picked = new LinkedHashSet<>();
        Set<String> global = hides.get("*");
        if (global != null) picked.addAll(global);
        // example.a.com 要命中 a.com 与 example.a.com 的规则
        String suffix = host;
        while (true) {
            Set<String> s = hides.get(suffix);
            if (s != null) picked.addAll(s);
            int dot = suffix.indexOf('.');
            if (dot < 0 || dot == suffix.length() - 1) break;
            suffix = suffix.substring(dot + 1);
        }
        if (picked.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int i = 0;
        for (String sel : picked) {
            if (i++ > 0) sb.append(',');
            sb.append(sel);
        }
        sb.append("{display:none !important}");
        return sb.toString();
    }

    public int blockCount() {
        return blocks.size();
    }

    public int allowCount() {
        return allows.size();
    }

    public int hideCount() {
        int n = 0;
        for (Set<String> s : hides.values()) n += s.size();
        return n;
    }

    /** 跳过的规则数（带修饰符、正则写法等本实现不支持的）。 */
    public int skippedCount() {
        return skipped;
    }

    public List<String> blockSources() {
        List<String> out = new ArrayList<>();
        for (Rule r : blocks) out.add(r.raw);
        return Collections.unmodifiableList(out);
    }

    // ---------------------------------------------------------------- 编译

    /** ABP 模式 → Java 正则。返回 null 表示不支持。 */
    static Pattern compile(String line) {
        String p = line;
        // 正则规则（/.../）不支持
        if (p.length() > 2 && p.charAt(0) == '/' && p.charAt(p.length() - 1) == '/') return null;

        boolean domainAnchor = false;
        boolean startAnchor = false;
        boolean endAnchor = false;

        if (p.startsWith("||")) {
            domainAnchor = true;
            p = p.substring(2);
        } else if (p.startsWith("|")) {
            startAnchor = true;
            p = p.substring(1);
        }
        // 单个尾竖线（"||host^|" 这种）先剥掉，避免与业务字符冲突
        if (p.endsWith("|") && !p.endsWith("\\|")) {
            endAnchor = true;
            p = p.substring(0, p.length() - 1);
        }
        if (p.isEmpty()) return null;

        StringBuilder sb = new StringBuilder();
        if (domainAnchor) {
            // 协议 + 可选子域前缀，保证 example.com 不会命中 notexample.com
            sb.append("^[a-z][a-z0-9+.\\-]*://(?:[^/?#]*\\.)?");
        } else if (startAnchor) {
            sb.append('^');
        }

        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c == '*') {
                sb.append(".*");
            } else if (c == '^') {
                // 分隔符：非「字母数字 / _ - . %」或字符串结尾
                sb.append("(?:[^a-z0-9_\\-.%]|$)");
            } else if ("\\.[]{}()+-?$^|".indexOf(c) >= 0) {
                sb.append('\\').append(c);
            } else {
                sb.append(c);
            }
        }
        if (endAnchor) sb.append('$');
        try {
            return Pattern.compile(sb.toString(), Pattern.CASE_INSENSITIVE);
        } catch (Throwable e) {
            return null;
        }
    }

    /** 取 URL 的主机名（小写、去端口），失败返回 null。 */
    public static String hostOf(String url) {
        if (url == null) return null;
        String u = url.trim().toLowerCase();
        int scheme = u.indexOf("://");
        if (scheme < 0) return null;
        int start = scheme + 3;
        int end = u.length();
        for (int i = start; i < u.length(); i++) {
            char c = u.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        String host = u.substring(start, end);
        int at = host.lastIndexOf('@');
        if (at >= 0) host = host.substring(at + 1);
        int colon = host.lastIndexOf(':');
        if (colon > 0 && host.indexOf(']') < colon) host = host.substring(0, colon);
        return host.isEmpty() ? null : host;
    }
}
