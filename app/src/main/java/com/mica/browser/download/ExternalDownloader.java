package com.mica.browser.download;

import android.content.Context;

import com.mica.browser.app.Logs;
import com.mica.browser.data.Prefs;
import com.mica.browser.update.UpdateTask;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.CookieHandler;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 外部下载器接管（目前针对 Felldl 的本地 HTTP 接口）。
 *
 * <p>动机：Felldl 官方只提供 Chrome MV3 扩展，依赖 {@code chrome.downloads} /
 * {@code chrome.cookies} / {@code chrome.notifications} 等扩展宿主 API，本浏览器没有这些
 * API，插件格式也不兼容，所以扩展装不进来。但它的核心其实就是一个本地 HTTP 服务：</p>
 *
 * <pre>
 * POST http://127.0.0.1:&lt;port&gt;/add?token=&lt;token&gt;
 *      {"url":..., "referer":..., "cookie":..., "file_name":..., "headers":{...}}
 *      → {"ok":true, "id":"..."}
 * GET  http://127.0.0.1:&lt;port&gt;/ping
 *      → {"ok":true, "app":"felldl", "version":"..."}
 * </pre>
 *
 * <p>所以直接在这里对接，比做 MV3 兼容层简单得多，也不受扩展 API 缺失的影响。</p>
 *
 * <h3>失败一律回落系统下载</h3>
 * <p>接管是「尽力而为」的增强，不能变成下载的单点故障：Felldl 没启动、端口填错、Token
 * 不对、返回非 200，都必须让 {@code DownloadManager} 照常接手，用户不会丢下载。</p>
 *
 * <h3>不接管 loopback</h3>
 * <p>Felldl 端会把 127.0.0.1 / localhost / [::1] 的地址直接放行（它自己的下载器也不该
 * 去抓本地回环）。这里保持同样语义，避免把本地服务的地址丢给它造成环路或死锁。</p>
 */
public final class ExternalDownloader {

    /** Felldl 的默认监听端口，和扩展的 DEFAULT_PORT 保持一致。 */
    public static final int DEFAULT_PORT = 8899;

    private static final String KEY_ENABLED = "extdl_enabled";
    private static final String KEY_PORT = "extdl_port";
    private static final String KEY_SKIP_EXTS = "extdl_skip_exts";
    private static final String KEY_SHARE_COOKIES = "extdl_share_cookies";
    static final boolean DEFAULT_SHARE_COOKIES = false;

    /** 连接超时：本地回环，2 秒足够判定「没在跑」，再长就是在让用户干等。 */
    private static final int CONNECT_TIMEOUT_MS = 2000;
    /** 读取超时：Felldl 拿到任务会落库后立即返回，不需要长等待。 */
    private static final int READ_TIMEOUT_MS = 6000;

    /** 同一 URL 的重复派发窗口（WebView 偶尔会把一次下载回调两次）。 */
    private static final long DEDUP_WINDOW_MS = 3000;

    private static final Map<String, Long> RECENT = new ConcurrentHashMap<>();

    private ExternalDownloader() {}

    // ---------------------------------------------------------------- 配置

    public static boolean enabled(Context c) {
        return Prefs.getBool(c, KEY_ENABLED, false);
    }

    public static void setEnabled(Context c, boolean v) {
        Prefs.setBool(c, KEY_ENABLED, v);
    }

    /** Global opt-in only; this is not per-site consent or local service authentication. */
    public static boolean shareCookies(Context c) {
        return Prefs.getBool(c, KEY_SHARE_COOKIES, DEFAULT_SHARE_COOKIES);
    }

    public static void setShareCookies(Context c, boolean v) {
        Prefs.setBool(c, KEY_SHARE_COOKIES, v);
    }

    public static int port(Context c) {
        int p = Prefs.getInt(c, KEY_PORT, DEFAULT_PORT);
        return p >= 1 && p <= 65535 ? p : DEFAULT_PORT;
    }

    public static void setPort(Context c, int v) {
        Prefs.setInt(c, KEY_PORT, v >= 1 && v <= 65535 ? v : DEFAULT_PORT);
    }

    /** Blocking credential access; callers must use the IO executor. */
    public static String token(Context c) throws Exception {
        return ExternalTokenStore.load(c);
    }

    public static void setToken(Context c, String v) throws Exception {
        ExternalTokenStore.save(c, v);
    }

    /** 不接管的扩展名，逗号分隔（可带前导点），例如 {@code "jpg,png,pdf"}。 */
    public static String skipExts(Context c) {
        return Prefs.getStr(c, KEY_SKIP_EXTS, "");
    }

    public static void setSkipExts(Context c, String v) {
        Prefs.setStr(c, KEY_SKIP_EXTS, v == null ? "" : v.trim());
    }

    /** 用当前设置判断这个下载地址是否该交给外部下载器。 */
    public static boolean shouldTakeOver(Context c, String url) {
        return shouldTakeOver(url, enabled(c), skipExts(c));
    }

    // ---------------------------------------------------------------- 纯逻辑（可单测）

    /**
     * 是否接管。刻意不依赖 {@code android.net.Uri}：它在这个工程的 JVM 单测里是空实现
     * （{@code returnDefaultValues = true} 让所有桩方法返回默认值），拿来判空会把逻辑测丢。
     */
    public static boolean shouldTakeOver(String url, boolean enabled, String skipExts) {
        if (!enabled) return false;
        Parsed p = parse(url);
        if (p == null) return false;
        if (isLoopbackHost(p.host)) return false;
        String lower = p.path.toLowerCase(Locale.ROOT);
        for (String ext : splitExts(skipExts)) {
            if (lower.endsWith("." + ext)) return false;
        }
        return true;
    }

    /** 拆分「跳过扩展名」配置；允许带点、允许中文逗号、忽略空段。 */
    static java.util.List<String> splitExts(String raw) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return out;
        for (String s : raw.replace('，', ',').split(",")) {
            String e = s.trim().toLowerCase(Locale.ROOT);
            while (e.startsWith(".")) e = e.substring(1);
            if (!e.isEmpty()) out.add(e);
        }
        return out;
    }

    /** 回环地址判定，覆盖 localhost / 127.x / ::1 / 0.0.0.0 的常见写法。 */
    static boolean isLoopbackHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String h = host.toLowerCase(Locale.ROOT);
        if (h.endsWith(".")) h = h.substring(0, h.length() - 1);
        if (h.equals("localhost") || h.endsWith(".localhost")) return true;
        if (h.equals("::1") || h.equals("0:0:0:0:0:0:0:1")) return true;
        if (h.equals("0.0.0.0")) return true;
        return h.startsWith("127.");
    }

    /** 解析结果的极简载体。 */
    static final class Parsed {
        final String host;
        final String path;

        Parsed(String host, String path) {
            this.host = host;
            this.path = path;
        }
    }

    /**
     * 解析 http(s) URL 的 host 与 path。不是合法绝对 URL 时返回 {@code null}。
     *
     * <p>只用最小够用的规则：scheme + authority + path。query / fragment 全部丢掉（扩展名
     * 只看 path），userinfo 和端口剥掉，IPv6 字面量保留方括号外的内容。</p>
     */
    static Parsed parse(String url) {
        if (url == null) return null;
        String s = url.trim();
        int colon = s.indexOf("://");
        if (colon <= 0) return null;
        String scheme = s.substring(0, colon).toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) return null;
        String rest = s.substring(colon + 3);
        // authority 到第一个 / ? # 为止
        int end = rest.length();
        for (int i = 0; i < rest.length(); i++) {
            char ch = rest.charAt(i);
            if (ch == '/' || ch == '?' || ch == '#') {
                end = i;
                break;
            }
        }
        String authority = rest.substring(0, end);
        String after = rest.substring(end);
        // 去掉 path 里的 query / fragment
        int cut = after.length();
        for (int i = 0; i < after.length(); i++) {
            char ch = after.charAt(i);
            if (ch == '?' || ch == '#') {
                cut = i;
                break;
            }
        }
        String path = after.substring(0, cut);

        // userinfo
        int at = authority.lastIndexOf('@');
        if (at >= 0) authority = authority.substring(at + 1);
        if (authority.isEmpty()) return null;

        String host;
        if (authority.startsWith("[")) {
            // IPv6 字面量：[::1] 或 [::1]:8080
            int close = authority.indexOf(']');
            if (close < 0) return null;
            host = authority.substring(1, close);
        } else {
            int portSep = authority.lastIndexOf(':');
            host = portSep >= 0 ? authority.substring(0, portSep) : authority;
        }
        if (host.isEmpty()) return null;
        return new Parsed(host, path);
    }

    /** 同一 URL 短时间内重复派发时返回 false，避免 Felldl 里出现两条一样的任务。 */
    public static boolean claimDispatch(String url, long nowMs) {
        if (url == null) return false;
        Long prev = RECENT.get(url);
        if (prev != null && nowMs - prev < DEDUP_WINDOW_MS) return false;
        RECENT.put(url, nowMs);
        // 顺手清掉过期项，表不会无限涨
        if (RECENT.size() > 64) {
            for (Map.Entry<String, Long> e : RECENT.entrySet()) {
                Long ts = e.getValue();
                if (ts == null || nowMs - ts >= DEDUP_WINDOW_MS) RECENT.remove(e.getKey());
            }
        }
        return true;
    }

    /** 接管失败后撤销占位，让用户可以立刻重试同一个地址。 */
    public static void forgetDispatch(String url) {
        if (url != null) RECENT.remove(url);
    }

    // ---------------------------------------------------------------- 网络（阻塞，需后台线程）

    /** 一次派发请求。{@code cookie} 由调用方在主线程从 WebView 取好再传进来。 */
    public static final class Request {
        public final String url;
        public String referer = "";
        public String fileName = "";
        public String cookie = "";
        public String userAgent = "";

        public Request(String url) {
            this.url = url;
        }
    }

    /** ping 结果。 */
    public static final class PingResult {
        public final boolean ok;
        public final String version;

        PingResult(boolean ok, String version) {
            this.ok = ok;
            this.version = version == null ? "" : version;
        }
    }

    /**
     * 探测 Felldl 是否在运行。阻塞调用，务必在后台线程执行。
     *
     * <p>HTTP connect 自身即可快速识别端口拒绝；不再额外发起无 owner 的 TCP 预检。</p>
     */
    public static PingResult ping(Context c) {
        return pingWithPort(port(c));
    }

    /**
     * 按指定端口探测，给设置面板的「测试连接」用 —— 用户在输入框里改了端口还没保存时，
     * 探的应该是他刚填的那个，而不是已存的那份。
     */
    public static PingResult pingWithPort(int port) {
        UpdateTask task = new UpdateTask(CONNECT_TIMEOUT_MS + READ_TIMEOUT_MS);
        try {
            return pingWithPort(port, task);
        } finally {
            task.finish();
        }
    }

    /** Owner may cancel while headers/body are blocked; budget includes the entire probe. */
    public static PingResult pingWithPort(int port, UpdateTask task) {
        if (task == null) throw new IllegalArgumentException("Probe task required");
        if (port < 1 || port > 65535) return new PingResult(false, "");
        try {
            task.check();
            HttpURLConnection conn = localConnection(base(port) + "/ping");
            try {
                task.attach(conn);
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(task.timeout(CONNECT_TIMEOUT_MS));
                conn.setReadTimeout(task.timeout(READ_TIMEOUT_MS));
                conn.setUseCaches(false);
                if (conn.getResponseCode() != 200) return new PingResult(false, "");
                JSONObject o = new JSONObject(readFully(conn.getInputStream()));
                task.check();
                boolean ok = o.optBoolean("ok", false) && "felldl".equals(o.optString("app", ""));
                return new PingResult(ok, o.optString("version", ""));
            } finally {
                task.detach(conn);
                conn.disconnect();
            }
        } catch (Throwable t) {
            if (!task.isStopped()) Logs.d("extdl", "ping 失败", t);
            return new PingResult(false, "");
        }
    }

    /**
     * 把下载任务交给 Felldl，返回对方任务 id。阻塞调用，务必在后台线程执行。
     *
     * <p>失败抛异常，由调用方回落系统下载并提示用户。</p>
     */
    public static String submit(Context c, Request req) throws Exception {
        return submitWithSettings(port(c), token(c), shareCookies(c), req);
    }

    /** Real transport seam for synthetic tests: never reads or changes application preferences. */
    static String submitWithSettings(int port, String token, boolean shareCookies, Request req)
            throws Exception {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid local port");
        JSONObject body = new JSONObject();
        body.put("url", req.url);
        if (notEmpty(req.referer)) body.put("referer", req.referer);
        // Check again here: callers must not bypass the global opt-in with a populated Request.
        if (shareCookies && notEmpty(req.cookie)) body.put("cookie", req.cookie);
        if (notEmpty(req.fileName)) body.put("file_name", req.fileName);
        JSONObject headers = new JSONObject();
        headers.put("User-Agent", notEmpty(req.userAgent)
                ? req.userAgent : "Mozilla/5.0 (Linux; Android)");
        body.put("headers", headers);

        String endpoint = base(port) + "/add" + (token.isEmpty()
                ? "" : "?token=" + java.net.URLEncoder.encode(token, "UTF-8"));
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);

        HttpURLConnection conn = localConnection(endpoint);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setUseCaches(false);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setFixedLengthStreamingMode(payload.length);
        try {
            OutputStream out = conn.getOutputStream();
            try {
                out.write(payload);
            } finally {
                out.close();
            }
            int code = conn.getResponseCode();
            String text = code >= 200 && code < 300
                    ? readFully(conn.getInputStream())
                    : readFullyQuietly(conn.getErrorStream());
            if (code < 200 || code >= 300) {
                throw new IllegalStateException("HTTP " + code + (text.isEmpty() ? "" : " " + clip(text)));
            }
            JSONObject resp = new JSONObject(text);
            if (!resp.optBoolean("ok", false)) {
                String err = resp.optString("error", "");
                throw new IllegalStateException(err.isEmpty() ? "rejected" : err);
            }
            return resp.optString("id", "");
        } finally {
            conn.disconnect();
        }
    }

    /** Never allow the local API to forward a task/token to a Location target or a proxy. */
    private static HttpURLConnection localConnection(String endpoint) throws Exception {
        // A process-wide handler could silently add ambient HTTP cookies. Do not mutate that
        // global handler (other requests may be active); fail closed instead of sharing them.
        if (CookieHandler.getDefault() != null) {
            throw new IllegalStateException("Ambient HTTP cookie handler is not supported");
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection(Proxy.NO_PROXY);
        conn.setInstanceFollowRedirects(false);
        return conn;
    }

    private static String base(int port) {
        return "http://127.0.0.1:" + port;
    }

    private static boolean notEmpty(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private static String clip(String s) {
        String t = s.trim().replaceAll("\\s+", " ");
        return t.length() > 120 ? t.substring(0, 120) : t;
    }

    private static String readFully(InputStream in) throws Exception {
        if (in == null) return "";
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = in.read(chunk)) > 0) {
                buf.write(chunk, 0, n);
                // 本地接口的响应都很小，超过 256 KiB 一定是异常
                if (buf.size() > 256 * 1024) throw new IllegalStateException("response too large");
            }
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }

    private static String readFullyQuietly(InputStream in) {
        try {
            return readFully(in);
        } catch (Throwable t) {
            return "";
        }
    }
}
