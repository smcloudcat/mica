package com.mica.browser.proxy;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import com.mica.browser.app.Logs;
import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/** 代理节点。 */
public class ProxyEntry {

    public String name = "";
    public String type = "";      // http / socks5 / ss / vmess / trojan / hysteria2 ...
    public String server = "";
    public int port;
    public String cipher = "";
    public String password = "";
    public String uuid = "";
    public String network = "";
    public boolean tls;
    public String sni = "";
    public String subName = "";

    public int latencyMs = -1;
    public boolean testing;
    public String testError = "";

    public final Map<String, String> raw = new LinkedHashMap<>();

    public String id() {
        return (type + "|" + server + "|" + port + "|" + name).toLowerCase();
    }

    public String displayType() {
        String t = type == null ? "" : type.toLowerCase();
        switch (t) {
            case "auto": return I18n.s(R.string.p34_network_auto_select);
            case "ss": return "Shadowsocks";
            case "ssr": return "ShadowsocksR";
            case "vmess": return "VMess";
            case "vless": return "VLESS";
            case "trojan": return "Trojan";
            case "hysteria": return "Hysteria";
            case "hysteria2": return "Hysteria2";
            case "tuic": return "TUIC";
            case "socks5": return "SOCKS5";
            case "http": return "HTTP";
            case "https": return "HTTPS";
            case "wireguard": return "WireGuard";
            default: return type == null || type.isEmpty() ? I18n.s(R.string.p34_network_unknown) : type;
        }
    }

    /** 能否被 WebView 直接使用（原生 SOCKS5 / HTTP 代理）。 */
    public boolean directlyUsable() {
        String t = type == null ? "" : type.toLowerCase();
        return t.equals("http") || t.equals("https") || t.equals("socks5") || t.equals("socks");
    }

    public String proxyUrl() {
        String t = type == null ? "" : type.toLowerCase();
        String scheme = (t.equals("socks5") || t.equals("socks")) ? "socks5" : "http";
        return scheme + "://" + server + ":" + port;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("type", type);
            o.put("server", server);
            o.put("port", port);
            o.put("cipher", cipher);
            o.put("password", password);
            o.put("uuid", uuid);
            o.put("network", network);
            o.put("tls", tls);
            o.put("sni", sni);
            o.put("subName", subName);
        } catch (Exception e) {
            // 忽略：字段都是基本类型，put 不会真的失败；失败也还有空对象兜底
            Logs.d("proxy", "序列化节点失败", e);
        }
        return o;
    }

    public static ProxyEntry fromJson(JSONObject o) {
        ProxyEntry e = new ProxyEntry();
        e.name = o.optString("name", "");
        e.type = o.optString("type", "");
        e.server = o.optString("server", "");
        e.port = o.optInt("port", 0);
        e.cipher = o.optString("cipher", "");
        e.password = o.optString("password", "");
        e.uuid = o.optString("uuid", "");
        e.network = o.optString("network", "");
        e.tls = o.optBoolean("tls", false);
        e.sni = o.optString("sni", "");
        e.subName = o.optString("subName", "");
        return e;
    }
}
