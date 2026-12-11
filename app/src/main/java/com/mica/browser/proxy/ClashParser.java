package com.mica.browser.proxy;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.util.Base64;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Clash / Clash.Meta 订阅解析（YAML 子集）。
 * 支持 block 与 flow 两种写法，自动识别 Base64 编码订阅。
 */
public final class ClashParser {

    public static class Result {
        public final List<ProxyEntry> entries = new ArrayList<>();
        public final List<String> groups = new ArrayList<>();
        public final Map<String, String> general = new LinkedHashMap<>();
        public String error = "";
        /** 解析所用 YAML 原文（base64 已解码），交给内核复用可保留完整节点参数。 */
        public String source = "";
    }

    private ClashParser() {}

    public static Result parse(String text, String subName) {
        return parse(text, subName, I18n::s);
    }

    static Result parse(String text, String subName,
                        java.util.function.IntFunction<String> strings) {
        Result r = new Result();
        if (text == null) {
            r.error = strings.apply(R.string.p34_network_empty_content);
            return r;
        }
        String body = text.trim();
        if (!body.contains("proxies:") && !body.contains("proxy-groups:") && !body.contains("{")) {
            String decoded = tryBase64(body);
            if (decoded != null && decoded.contains(":")) body = decoded;
        }
        if (body.startsWith("{")) {
            parseJsonStyle(body, r, subName, strings);
            return r;
        }
        r.source = body;

        String section = "";
        ProxyEntry cur = null;
        String[] lines = body.split("\r?\n");
        for (String rawLine : lines) {
            String line = rawLine;
            if (line.trim().isEmpty()) continue;
            if (line.trim().startsWith("#")) continue;
            int indent = indentOf(line);
            String trimmed = line.trim();

            if (indent == 0 && trimmed.endsWith(":")) {
                // 离开 proxies 段前，别忘了把最后一个节点收进去
                if (cur != null) {
                    r.entries.add(cur);
                    cur = null;
                }
                section = trimmed.substring(0, trimmed.length() - 1).trim();
                continue;
            }
            if (indent == 0 && trimmed.contains(":") && !trimmed.startsWith("-")) {
                int ci = trimmed.indexOf(':');
                String k = trimmed.substring(0, ci).trim();
                String v = clean(trimmed.substring(ci + 1).trim());
                r.general.put(k, v);
                if (!v.isEmpty()) section = "";
                continue;
            }

            if ("proxies".equals(section)) {
                if (trimmed.startsWith("-")) {
                    if (cur != null) r.entries.add(cur);
                    cur = new ProxyEntry();
                    cur.subName = subName == null ? "" : subName;
                    String rest = trimmed.substring(1).trim();
                    if (rest.startsWith("{")) {
                        parseFlow(rest, cur, r);
                        r.entries.add(cur);
                        cur = null;
                    } else if (!rest.isEmpty()) {
                        applyPair(rest, cur, r);
                    }
                } else if (cur != null && trimmed.contains(":")) {
                    applyPair(trimmed, cur, r);
                }
            } else if ("proxy-groups".equals(section)) {
                if (trimmed.startsWith("- name:") || trimmed.startsWith("- {name:")) {
                    String n = trimmed.substring(trimmed.indexOf(':') + 1).trim();
                    n = clean(n);
                    if (!n.isEmpty()) r.groups.add(n);
                } else if (trimmed.startsWith("name:")) {
                    String n = clean(trimmed.substring(5).trim());
                    if (!n.isEmpty()) r.groups.add(n);
                }
            }
        }
        if (cur != null) r.entries.add(cur);

        List<ProxyEntry> valid = new ArrayList<>();
        for (ProxyEntry e : r.entries) {
            if (e.server != null && !e.server.isEmpty() && e.port > 0) valid.add(e);
        }
        r.entries.clear();
        r.entries.addAll(valid);
        if (r.entries.isEmpty() && r.error.isEmpty()) r.error = strings.apply(R.string.p34_network_no_proxy_nodes);
        return r;
    }

    private static void applyPair(String pair, ProxyEntry e, Result r) {
        int ci = pair.indexOf(':');
        if (ci <= 0) return;
        String k = clean(pair.substring(0, ci).trim()).toLowerCase();
        String v = clean(pair.substring(ci + 1).trim());
        switch (k) {
            case "name": e.name = v; break;
            case "type": e.type = v; break;
            case "server": e.server = v; break;
            case "port": e.port = parseInt(v); break;
            case "cipher": e.cipher = v; break;
            case "password": e.password = v; break;
            case "uuid": e.uuid = v; break;
            case "network": e.network = v; break;
            case "sni": e.sni = v; break;
            case "servername": e.sni = v; break;
            default:
                if (k.equals("tls")) e.tls = "true".equalsIgnoreCase(v);
                e.raw.put(k, v);
                break;
        }
    }

    private static int parseInt(String v) {
        try {
            return Integer.parseInt(v.replaceAll("[^0-9]", ""));
        } catch (Exception e) {
            return 0;
        }
    }

    private static void parseFlow(String flow, ProxyEntry e, Result r) {
        String inner = flow.trim();
        if (inner.startsWith("{")) inner = inner.substring(1);
        if (inner.endsWith("}")) inner = inner.substring(0, inner.length() - 1);
        List<String> parts = splitTopLevel(inner);
        for (String p : parts) {
            if (p.trim().isEmpty()) continue;
            applyPair(p, e, r);
        }
    }

    private static List<String> splitTopLevel(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inS = false, inD = false, inBracket = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' && !inD) inS = !inS;
            else if (c == '"' && !inS) inD = !inD;
            else if ((c == '[' || c == '{') && !inS && !inD) inBracket = true;
            else if ((c == ']' || c == '}') && !inS && !inD) inBracket = false;
            if (c == ',' && !inS && !inD && !inBracket) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private static void parseJsonStyle(String body, Result r, String subName,
                                       java.util.function.IntFunction<String> strings) {
        // 极简 JSON 兜底：只抓 "name"/"server"/"port"/"type"
        r.error = strings.apply(R.string.p34_network_json_unsupported);
    }

    private static int indentOf(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        return i;
    }

    private static String clean(String v) {
        if (v == null) return "";
        String s = v.trim();
        if (s.isEmpty()) return s;
        // 去掉行尾注释
        boolean inS = false, inD = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\'' && !inD) inS = !inS;
            else if (c == '"' && !inS) inD = !inD;
            else if (c == '#' && !inS && !inD && i > 0 && s.charAt(i - 1) == ' ') {
                s = s.substring(0, i).trim();
                break;
            }
        }
        if (s.length() >= 2) {
            char f = s.charAt(0), l = s.charAt(s.length() - 1);
            if ((f == '"' && l == '"') || (f == '\'' && l == '\'')) {
                s = s.substring(1, s.length() - 1);
            }
        }
        return s.trim();
    }

    public static String tryBase64(String s) {
        try {
            String compact = s.replaceAll("\\s", "");
            if (!compact.matches("[A-Za-z0-9+/=_-]+")) return null;
            byte[] data = Base64.decode(compact, Base64.DEFAULT | Base64.NO_WRAP);
            String out = new String(data, "UTF-8");
            return out.contains(":") ? out : null;
        } catch (Exception e) {
            return null;
        }
    }
}
