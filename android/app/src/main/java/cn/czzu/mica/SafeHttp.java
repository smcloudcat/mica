package cn.czzu.mica;

import android.net.Uri;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Network boundaries shared by imports, release metadata and file downloads. */
final class SafeHttp {
    static final Gson JSON = new GsonBuilder().disableHtmlEscaping().create();
    static final int PROFILE_LIMIT = 2 * 1024 * 1024;
    static final class HttpStatusException extends IOException {
        private static final long serialVersionUID = 1L;
        final int status;
        HttpStatusException(int status) { super("服务器请求失败（HTTP " + status + "）"); this.status = status; }
    }
    static final Dns PUBLIC_DNS = hostname -> {
        requirePublicHostname(hostname);
        List<InetAddress> addresses = Arrays.asList(InetAddress.getAllByName(hostname));
        if (addresses.isEmpty()) throw new UnknownHostException("服务器没有公开地址");
        for (InetAddress address : addresses) if (!isPublic(address)) throw new UnknownHostException("不允许访问本地、私有或保留网络");
        return addresses;
    };
    private static volatile Proxy outgoingProxy = Proxy.NO_PROXY;
    static void outgoingProxy(Proxy value) { outgoingProxy = value == null ? Proxy.NO_PROXY : value; }
    static Proxy outgoingProxy() { return outgoingProxy; }
    static final OkHttpClient MANAGEMENT = new OkHttpClient.Builder()
        .proxySelector(new ProxySelector() {
            @Override public List<Proxy> select(java.net.URI uri) { return List.of(outgoingProxy); }
            @Override public void connectFailed(java.net.URI uri, java.net.SocketAddress address, IOException failure) {}
        })
        .dns(PUBLIC_DNS).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS).callTimeout(45, TimeUnit.SECONDS).build();

    static HttpUrl url(String raw, boolean httpsOnly) {
        if (raw == null || raw.length() > 8192 || raw.matches("(?s).*\\p{Cntrl}.*")) throw new IllegalArgumentException("链接为空、过长或包含控制字符");
        HttpUrl value = HttpUrl.parse(raw.trim());
        if (value == null || !(httpsOnly ? value.isHttps() : value.scheme().equals("http") || value.isHttps())
            || !value.username().isEmpty() || !value.password().isEmpty() || value.host().isEmpty())
            throw new IllegalArgumentException(httpsOnly ? "请使用不带用户名或密码的 HTTPS 地址" : "只允许 HTTP／HTTPS，不支持脚本或本地文件地址");
        return value;
    }
    static boolean webUrl(String value) { try { url(value, false); return true; } catch (Exception e) { return false; } }
    private static final List<String> IP_DOH_BOOTSTRAP = List.of("https://223.5.5.5/dns-query", "https://1.12.12.12/dns-query");
    private static boolean ipLiteral(String ip) {
        return ip.matches("^[0-9]{1,3}(\\.[0-9]{1,3}){3}$") || (ip.contains(":") && ip.matches("^[0-9a-fA-F:.]+$"));
    }
    private static boolean publicDnsHost(String host) {
        if (host.isEmpty() || host.startsWith("::ffff:")) return false;
        try {
            if (ipLiteral(host)) return isPublic(InetAddress.getByName(host));
            requirePublicHostname(host);
            return host.matches("(?i)[a-z0-9.-]{1,253}");
        } catch (Exception invalid) { return false; }
    }
    static List<String> dnsServers(String value) {
        if (value == null || value.isEmpty()) return List.of();
        if (value.length() > 500) throw new IllegalArgumentException("自定义 DNS 地址无效");
        java.util.LinkedHashSet<String> result = new java.util.LinkedHashSet<>();
        for (String part : value.split("[,，\\s]+")) {
            if (part.isEmpty()) continue;
            if (result.size() >= 3 || part.length() > 260) throw new IllegalArgumentException("自定义 DNS 最多 3 个地址");
            String lower = part.toLowerCase(Locale.ROOT);
            String normalized;
            try {
                if (lower.startsWith("https://")) {
                    HttpUrl u = HttpUrl.parse(part);
                    if (u == null || !u.isHttps() || !u.username().isEmpty() || !u.password().isEmpty() || u.fragment() != null || u.query() != null || u.port() < 1)
                        throw new IllegalArgumentException("DoH 地址必须是不含账号、查询参数或锚点的 HTTPS 地址");
                    String host = u.host().toLowerCase(Locale.ROOT);
                    if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
                    if (!publicDnsHost(host)) throw new IllegalArgumentException("自定义 DNS 只能使用公网地址或公网域名");
                    String path = u.encodedPath();
                    if (path.isEmpty() || path.equals("/")) path = "/dns-query";
                    String hostPart = host.contains(":") ? "[" + host + "]" : host;
                    normalized = "https://" + hostPart + (u.port() == 443 ? "" : ":" + u.port()) + path;
                } else if (lower.startsWith("tcp://")) {
                    String rest = part.substring(6);
                    if (rest.isEmpty() || rest.contains("@") || rest.contains("?") || rest.contains("#") || rest.contains("/"))
                        throw new IllegalArgumentException("TCP DNS 只能填写公网 IP，如 tcp://223.5.5.5");
                    String host, portPart = "53";
                    if (rest.startsWith("[")) {
                        int close = rest.indexOf(']');
                        if (close < 0) throw new IllegalArgumentException("TCP DNS 格式无效");
                        host = rest.substring(1, close);
                        if (close + 1 < rest.length()) {
                            if (rest.charAt(close + 1) != ':') throw new IllegalArgumentException("TCP DNS 格式无效");
                            portPart = rest.substring(close + 2);
                        }
                    } else {
                        int colon = rest.indexOf(':');
                        if (colon >= 0) {
                            if (rest.indexOf(':', colon + 1) >= 0) throw new IllegalArgumentException("IPv6 地址请加方括号");
                            host = rest.substring(0, colon); portPart = rest.substring(colon + 1);
                        } else host = rest;
                    }
                    int port = Integer.parseInt(portPart);
                    if (port < 1 || port > 65535) throw new IllegalArgumentException("自定义 DNS 端口无效");
                    host = host.toLowerCase(Locale.ROOT);
                    if (!ipLiteral(host) || !publicDnsHost(host)) throw new IllegalArgumentException("TCP DNS 只能填写公网 IP，如 tcp://223.5.5.5");
                    normalized = "tcp://" + (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
                } else {
                    String ip = lower.replaceAll("^\\[|\\]$", "");
                    if (!ipLiteral(ip) || !publicDnsHost(ip))
                        throw new IllegalArgumentException("自定义 DNS 只能填写公网 IPv4／IPv6 地址或 https:// 加密 DNS 地址");
                    normalized = ip;
                }
            } catch (IllegalArgumentException bad) { throw bad; }
            catch (Exception bad) { throw new IllegalArgumentException("自定义 DNS 地址无效"); }
            if (!result.add(normalized)) throw new IllegalArgumentException("自定义 DNS 地址重复");
        }
        return new ArrayList<>(result);
    }
    static Map<String, Object> mihomoDns(List<String> servers) {
        Map<String, Object> config = new LinkedHashMap<>();
        if (servers == null || servers.isEmpty()) { config.put("enable", false); return config; }
        List<String> nameservers = new ArrayList<>();
        for (String entry : servers) nameservers.add(entry.contains(":") && !entry.contains("://") ? "[" + entry + "]" : entry);
        config.put("enable", true); config.put("enhanced-mode", "normal");
        config.put("respect-rules", true);
        config.put("nameserver", nameservers);
        // IP-literal DoH avoids bootstrapping DoH hostnames over UDP 53, which many networks block.
        config.put("default-nameserver", IP_DOH_BOOTSTRAP);
        config.put("proxy-server-nameserver", IP_DOH_BOOTSTRAP);
        config.put("direct-nameserver", nameservers); config.put("fallback", List.of());
        config.put("use-hosts", false); config.put("ipv6", false);
        return config;
    }
    static String searchTemplate(String value) {
        if (value == null) throw new IllegalArgumentException("搜索模板必须为文本");
        String template = value.trim();
        if (template.isEmpty() || template.length() > 2048) throw new IllegalArgumentException("搜索模板为空或过长");
        if (template.matches("(?s).*\\p{Cntrl}.*")) throw new IllegalArgumentException("搜索模板包含无效字符");
        int first = template.indexOf("%s");
        if (first < 0 || template.indexOf("%s", first + 2) >= 0)
            throw new IllegalArgumentException("搜索模板必须包含且仅包含一个 %s 占位符");
        HttpUrl a = null, b = null;
        try {
            a = HttpUrl.parse(template.replace("%s", "mica"));
            b = HttpUrl.parse(template.replace("%s", "mica-test"));
        } catch (RuntimeException invalid) { /* reported below */ }
        if (a == null || b == null || !(a.isHttps() || a.scheme().equals("http"))
                || !a.username().isEmpty() || !a.password().isEmpty()
                || !a.scheme().equals(b.scheme()) || !a.host().equals(b.host()) || a.port() != b.port())
            throw new IllegalArgumentException("搜索模板只允许不含用户名密码的 HTTP／HTTPS 地址，且 %s 不能位于域名中");
        return template;
    }
    /** Returns {engine, query} when the input starts with a supported search engine shortcut. */
    static String[] enginePrefix(String value) {
        String text = value == null ? "" : value.trim();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?is)^(@[a-z]+)\\s+(\\S[\\s\\S]*)$").matcher(text);
        if (!m.find()) return null;
        String tag = m.group(1).toLowerCase(java.util.Locale.ROOT);
        String engine = "@bing".equals(tag) ? "bing"
            : "@ddg".equals(tag) || "@duckduckgo".equals(tag) ? "duckduckgo"
            : "@google".equals(tag) ? "google" : null;
        String query = m.group(2).trim();
        if (engine == null || query.isEmpty() || query.length() > 8192) return null;
        return new String[] { engine, query };
    }
    private static final java.util.Set<String> EXTERNAL_SCHEME_DENY = java.util.Set.of(
        "javascript","vbscript","data","file","blob","filesystem","about","chrome","chrome-extension","edge",
        "view-source","devtools","ws","wss","http","https","mica","intent");
    static String externalSchemeUrl(String value) {
        if (value == null || value.isEmpty() || value.length() > 8192 || value.matches("(?s).*\\s.*")) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^([a-zA-Z][a-zA-Z0-9+.-]*):").matcher(value);
        if (!m.find()) return null;
        String scheme = m.group(1).toLowerCase(Locale.ROOT);
        if (EXTERNAL_SCHEME_DENY.contains(scheme) || value.length() <= m.end()) return null;
        return value;
    }
    static boolean isAddressInput(String value) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty() || v.length() > 8192) return false;
        if (v.equals("mica://newtab")) return true;
        if (v.matches("(?is)^[a-z][a-z0-9+.-]*:.*")) return true;
        return v.matches("(?is)^(localhost|\\[[0-9a-f:]+\\]|[^\\s/]+\\.[^\\s/]+)(:[0-9]+)?([/?#].*)?$");
    }
    /** Pure UTF-8 percent-encoding matching Uri.encode / encodeURIComponent for query strings. */
    static String encodeQuery(String value) {
        final char[] hex = "0123456789ABCDEF".toCharArray();
        StringBuilder out = new StringBuilder(value.length());
        for (byte raw : value.getBytes(StandardCharsets.UTF_8)) {
            int c = raw & 0xff;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') ||
                c == '-' || c == '_' || c == '.' || c == '!' || c == '~' || c == '*' || c == '\'' || c == '(' || c == ')')
                out.append((char) c);
            else out.append('%').append(hex[c >> 4]).append(hex[c & 15]);
        }
        return out.toString();
    }
    static String searchUrl(String value, String engine, String template) {
        String[] prefixed = enginePrefix(value);
        if (prefixed != null) { value = prefixed[1]; engine = prefixed[0]; template = ""; }
        if ("custom".equals(engine)) {
            if (template == null || template.trim().isEmpty()) throw new IllegalArgumentException("请先在设置中填写自定义搜索模板");
            return searchTemplate(template).replace("%s", encodeQuery(value));
        }
        String base = "duckduckgo".equals(engine) ? "https://duckduckgo.com/?q="
            : "google".equals(engine) ? "https://www.google.com/search?q="
            : "https://www.bing.com/search?q=";
        return base + encodeQuery(value);
    }
    static String selectionQuery(String raw) {
        if (raw == null) return "";
        String text = raw.replaceAll("[\\u0000-\\u001f\\u007f-\\u009f\\u202a-\\u202e\\u2066-\\u2069]", " ")
            .replaceAll("\\s+", " ").trim();
        if (text.length() > 200) {
            int end = 200;
            if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
            text = text.substring(0, end).trim();
        }
        return text;
    }
    static String normalize(String input, String engine) { return normalize(input, engine, ""); }
    static String normalize(String input, String engine, String template) {
        String value = input == null ? "" : input.trim();
        if (value.isEmpty() || value.length() > 8192) throw new IllegalArgumentException("请输入网址或搜索内容");
        if (value.equals("mica://newtab")) return value;
        if (!isAddressInput(value)) value = searchUrl(value, engine, template);
        else if (value.matches("(?is)^(localhost|\\[[0-9a-f:]+\\]|[^\\s/]+\\.[^\\s/]+)(:[0-9]+)?([/?#].*)?$")) value = "https://" + value;
        return url(value, false).toString();
    }
    static void requirePublicHostname(String hostname) throws UnknownHostException {
        String host = hostname.toLowerCase(Locale.ROOT);
        if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal")
            || host.endsWith(".home") || host.endsWith(".lan") || (!host.contains(".") && !host.contains(":")))
            throw new UnknownHostException("不接受本地订阅或节点地址");
    }
    static void publicHost(HttpUrl value) throws IOException { PUBLIC_DNS.lookup(value.host()); }
    static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] b = address.getAddress();
        if (address instanceof Inet4Address) {
            int a = b[0] & 255, c = b[1] & 255, d = b[2] & 255;
            return !(a == 0 || a == 10 || a == 127 || a >= 224 || a == 169 && c == 254 || a == 172 && c >= 16 && c <= 31
                || a == 192 && (c == 168 || c == 0 || c == 2) || a == 100 && c >= 64 && c <= 127
                || a == 198 && (c == 18 || c == 19 || c == 51 && d == 100) || a == 203 && c == 0 && d == 113);
        }
        // Only native globally routable IPv6, excluding documentation and transition ranges.
        return address instanceof Inet6Address && (b[0] & 0xe0) == 0x20
            && !(b[0] == 0x20 && b[1] == 0x01 && (b[2] == 0x0d && (b[3] & 255) == 0xb8 || b[2] == 0 && b[3] == 0))
            && !(b[0] == 0x20 && b[1] == 0x02);
    }
    static byte[] limited(InputStream stream, int limit) throws IOException {
        if (stream == null) throw new IOException("服务器没有返回内容");
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(limit, 65536));
        byte[] buffer = new byte[16384]; int count;
        while ((count = stream.read(buffer)) != -1) { if (out.size() + count > limit) throw new IOException("响应超过允许大小"); out.write(buffer, 0, count); }
        return out.toByteArray();
    }
    static byte[] fetchPublic(String raw, int limit, String accept) throws IOException { return fetchPublic(raw, limit, accept, "Mica/" + BuildConfig.VERSION_NAME + " Android"); }
    static byte[] fetchPublic(String raw, int limit, String accept, String userAgent) throws IOException {
        HttpUrl current = url(raw, true);
        for (int hop = 0; hop <= 5; hop++) {
            // The same policy is enforced again by the socket resolver, not just a pre-flight DNS check.
            publicHost(current);
            Request request = new Request.Builder().url(current).header("Accept", accept).header("User-Agent", userAgent).header("Accept-Encoding", "identity").build();
            try (Response response = MANAGEMENT.newCall(request).execute()) {
                if (redirect(response.code())) {
                    HttpUrl next = response.header("Location") == null ? null : current.resolve(response.header("Location"));
                    if (next == null) throw new IOException("重定向缺少有效目标");
                    current = url(next.toString(), true); continue;
                }
                if (!response.isSuccessful()) throw new HttpStatusException(response.code());
                if (response.body() == null || response.body().contentLength() > limit) throw new IOException("响应为空或超过大小限制");
                return limited(response.body().byteStream(), limit);
            }
        }
        throw new IOException("重定向次数过多");
    }
    static boolean redirect(int code) { return code == 301 || code == 302 || code == 303 || code == 307 || code == 308; }
    static String text(byte[] bytes) { return new String(bytes, StandardCharsets.UTF_8); }
    static String filename(String raw) {
        String name = raw == null ? "download" : raw.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[<>:\"/\\\\|?*\\p{Cntrl}]", "_").replaceAll("[. ]+$", "");
        if (name.isBlank() || name.equals(".") || name.equals("..")) name = "download";
        if (name.length() > 140) name = name.substring(0, 140);
        return name;
    }
    static String error(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
        if (cause instanceof org.yaml.snakeyaml.error.YAMLException) return "Clash YAML 解析失败：拒绝重复键、类型标签、过深结构及不安全语法";
        if (cause instanceof UnknownHostException) return "无法解析公开服务器地址，或目标属于本地／保留网络";
        if (cause instanceof javax.net.ssl.SSLException) return "TLS 证书校验失败，已停止连接";
        if (cause instanceof java.net.SocketTimeoutException || cause instanceof java.io.InterruptedIOException) return "网络连接超时或操作已取消，请重试";
        String message = error.getMessage();
        if (message == null || message.contains("http://") || message.contains("https://")) return "请求未完成，请检查网络后重试";
        return message.substring(0, Math.min(message.length(), 220));
    }
    private SafeHttp() {}
}
