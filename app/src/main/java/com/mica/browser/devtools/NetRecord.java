package com.mica.browser.devtools;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 一条网络请求的完整记录。
 *
 * 字段分三段来源：
 * 1. {@code shouldInterceptRequest}：方法、请求头、是否主文档 —— 请求发出时就有；
 * 2. 页面里的 PerformanceResourceTiming：资源类型（发起者）、状态码、耗时、传输大小；
 * 3. 用户点开详情时由 {@link NetProbe} 真实抓一次：响应头与响应体预览。
 */
public final class NetRecord {

    public final long id;
    public final long time;
    public final String url;
    public final String method;
    public final boolean mainFrame;
    public final Map<String, String> requestHeaders = new LinkedHashMap<>();

    /** 来自 PerformanceResourceTiming 的补充信息。 */
    public volatile String initiatorType;
    public volatile String initiator;
    public volatile int status;
    public volatile long durationMs = -1;
    public volatile long transferSize = -1;
    public volatile long encodedSize = -1;
    public volatile String protocol;

    /** 详情面板抓到的响应（点开后才填充）。 */
    public volatile boolean probed;
    public volatile boolean probing;
    public volatile int respStatus;
    public volatile String respMessage;
    public volatile String respMime;
    public volatile long respLength = -1;
    public volatile Map<String, String> respHeaders;
    public volatile String preview;
    public volatile boolean previewBinary;
    public volatile String probeError;
    /** 响应是用 HEAD 探的（原请求是不可安全重放的 POST 等）。 */
    public volatile boolean headOnly;

    NetRecord(long id, String url, String method, boolean mainFrame) {
        this.id = id;
        this.time = System.currentTimeMillis();
        this.url = url == null ? "" : url;
        this.method = method == null || method.isEmpty() ? "GET" : method;
        this.mainFrame = mainFrame;
    }

    public String timeText() {
        return new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(new Date(time));
    }

    /** 发起者描述：优先 Referer，其次主文档。 */
    public String initiatorText() {
        if (initiator != null && !initiator.isEmpty()) return initiator;
        String ref = requestHeaders.get("Referer");
        if (ref == null) ref = requestHeaders.get("referer");
        if (ref != null && !ref.isEmpty()) return ref;
        return mainFrame ? I18n.s(R.string.p34_module_address_navigation) : I18n.s(R.string.p34_module_unknown);
    }

    /** 资源类型的中文说法，对应浏览器「发起者类型」。 */
    public String typeText() {
        String t = initiatorType;
        if (t == null) t = "";
        switch (t) {
            case "document":
                return I18n.s(R.string.p34_module_document);
            case "script":
                return I18n.s(R.string.p34_module_script);
            case "stylesheet":
            case "css":
                return I18n.s(R.string.p34_module_stylesheet);
            case "img":
            case "image":
                return I18n.s(R.string.p34_module_image);
            case "xmlhttprequest":
                return "XHR";
            case "fetch":
                return "Fetch";
            case "font":
                return I18n.s(R.string.p34_module_font);
            case "media":
            case "video":
            case "audio":
                return I18n.s(R.string.p34_module_media);
            case "beacon":
                return "Beacon";
            case "iframe":
                return I18n.s(R.string.p34_module_subframe);
            case "":
                if (mainFrame) return I18n.s(R.string.p34_module_document);
                return guessByExt();
            default:
                return t;
        }
    }

    private String guessByExt() {
        String u = url.toLowerCase(Locale.ROOT);
        int q = u.indexOf('?');
        if (q > 0) u = u.substring(0, q);
        if (u.endsWith(".js") || u.endsWith(".mjs")) return I18n.s(R.string.p34_module_script);
        if (u.endsWith(".css")) return I18n.s(R.string.p34_module_stylesheet);
        if (u.endsWith(".png") || u.endsWith(".jpg") || u.endsWith(".jpeg")
                || u.endsWith(".gif") || u.endsWith(".webp") || u.endsWith(".svg")
                || u.endsWith(".ico") || u.endsWith(".avif")) return I18n.s(R.string.p34_module_image);
        if (u.endsWith(".woff") || u.endsWith(".woff2") || u.endsWith(".ttf")
                || u.endsWith(".otf")) return I18n.s(R.string.p34_module_font);
        if (u.endsWith(".mp4") || u.endsWith(".m3u8") || u.endsWith(".mp3")
                || u.endsWith(".webm")) return I18n.s(R.string.p34_module_media);
        if (u.endsWith(".json")) return "XHR";
        return I18n.s(R.string.p34_module_other);
    }

    public String statusText() {
        if (status > 0) return String.valueOf(status);
        if (respStatus > 0) return String.valueOf(respStatus);
        if (probing) return "…";
        return "-";
    }

    public String sizeText() {
        long n = transferSize > 0 ? transferSize : encodedSize;
        if (n <= 0 && respLength > 0) n = respLength;
        if (n <= 0) return "-";
        if (n < 1024) return n + " B";
        if (n < 1048576) return String.format(Locale.CHINA, "%.1f KB", n / 1024f);
        return String.format(Locale.CHINA, "%.1f MB", n / 1048576f);
    }

    public String durationText() {
        if (durationMs < 0) return "-";
        if (durationMs < 1000) return durationMs + " ms";
        return String.format(Locale.CHINA, "%.2f s", durationMs / 1000f);
    }

    /** 列表里显示的短地址。 */
    public String shortUrl() {
        String s = url.replace("https://", "").replace("http://", "");
        return s.length() > 52 ? s.substring(0, 52) + "…" : s;
    }
}
