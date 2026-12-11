package com.mica.browser.devtools;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import com.mica.browser.app.Logs;
import com.mica.browser.app.AppExecutors;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 补全一条网络记录的「响应」：状态码、响应头、Content-Type、长度与正文预览。
 *
 * WebView 的 shouldInterceptRequest 只给得到请求侧信息，拿不到响应，
 * 所以这里对同一个 URL 另发一次只读请求（GET + Range 限 64KB，或 HEAD），
 * 并且只在用户点开某一条记录时才触发，不会拖慢正常浏览。
 */
public final class NetProbe {

    private static final int TIMEOUT_MS = 8000;
    private static final int BODY_LIMIT = 64 * 1024;
    private static final int PREVIEW_LIMIT = 4096;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public interface Callback {
        void onDone(NetRecord r);
    }

    private NetProbe() {}

    public static void load(Context ctx, NetRecord rec, Callback cb) {
        if (rec == null) return;
        if (rec.probed) {
            cb.onDone(rec);
            return;
        }
        if (rec.probing) return;
        rec.probing = true;
        final Context app = ctx == null ? null : ctx.getApplicationContext();
        AppExecutors.run(() -> {
            try {
                probe(app, rec);
            } catch (Throwable e) {
                rec.probeError = e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : "：" + e.getMessage());
            } finally {
                rec.probing = false;
                rec.probed = true;
            }
            MAIN.post(() -> cb.onDone(rec));
        });
    }

    private static void probe(Context ctx, NetRecord rec) throws Exception {
        String url = rec.url;
        String scheme = url == null ? "" : url.toLowerCase(Locale.ROOT);
        if (!scheme.startsWith("http://") && !scheme.startsWith("https://")) {
            rec.probeError = I18n.s(R.string.p34_module_non_http_response);
            rec.headOnly = false;
            return;
        }
        // 不可安全重放的请求用 HEAD 探，避免重复提交表单
        boolean safeReplay = "GET".equalsIgnoreCase(rec.method)
                || "HEAD".equalsIgnoreCase(rec.method);
        rec.headOnly = !safeReplay;

        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(TIMEOUT_MS);
        conn.setReadTimeout(TIMEOUT_MS);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod(safeReplay ? "GET" : "HEAD");
        conn.setRequestProperty("User-Agent", pick(rec.requestHeaders, "User-Agent",
                System.getProperty("http.agent", "Mozilla/5.0 (Linux; Android)")));
        String lang = pick(rec.requestHeaders, "Accept-Language", null);
        if (lang != null) conn.setRequestProperty("Accept-Language", lang);
        String ref = pick(rec.requestHeaders, "Referer", null);
        if (ref != null) conn.setRequestProperty("Referer", ref);
        String accept = pick(rec.requestHeaders, "Accept", "*/*");
        conn.setRequestProperty("Accept", accept);
        if (safeReplay) {
            // 只要开头一小段，避免把整个视频/安装包都拉下来
            conn.setRequestProperty("Range", "bytes=0-" + (BODY_LIMIT - 1));
        }
        try {
            if (ctx != null) {
                try {
                    String cookie = CookieManager.getInstance().getCookie(url);
                    if (cookie != null && !cookie.isEmpty()) {
                        conn.setRequestProperty("Cookie", cookie);
                    }
                } catch (Throwable e) {
                    Logs.d("netprobe", "读取 Cookie 失败", e);
                }
            }

            int code = conn.getResponseCode();
            rec.respStatus = code;
            rec.respMessage = conn.getResponseMessage();
            rec.respMime = conn.getContentType();

            Map<String, String> headers = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> e : conn.getHeaderFields().entrySet()) {
                String key = e.getKey() == null ? I18n.s(R.string.p34_module_status_line) : e.getKey();
                StringBuilder sb = new StringBuilder();
                List<String> vals = e.getValue();
                if (vals != null) {
                    for (int i = 0; i < vals.size(); i++) {
                        if (i > 0) sb.append(", ");
                        sb.append(vals.get(i));
                    }
                }
                headers.put(key, sb.toString());
            }
            rec.respHeaders = headers;

            long len = -1;
            String range = conn.getHeaderField("Content-Range");
            if (range != null) {
                int slash = range.lastIndexOf('/');
                if (slash > 0) {
                    try {
                        len = Long.parseLong(range.substring(slash + 1).trim());
                    } catch (Throwable e) {
                        Logs.d("netprobe", "解析 Content-Range 长度失败", e);
                    }
                }
            }
            if (len <= 0) {
                len = conn.getContentLengthLong();
            }
            rec.respLength = len;

            if (!safeReplay) return;

            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) return;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            try {
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() >= BODY_LIMIT) break;
                }
            } finally {
                try {
                    in.close();
                } catch (Throwable e) {
                    Logs.d("netprobe", "关闭探测输入流失败", e);
                }
            }
            byte[] body = bos.toByteArray();
            if (rec.respLength <= 0 && body.length > 0) rec.respLength = body.length;

            String mime = rec.respMime == null ? "" : rec.respMime.toLowerCase(Locale.ROOT);
            boolean textual = mime.contains("text") || mime.contains("json")
                    || mime.contains("xml") || mime.contains("javascript")
                    || mime.contains("x-www-form-urlencoded") || mime.isEmpty();
            if (textual) {
                String s = new String(body, "UTF-8");
                rec.preview = s.length() > PREVIEW_LIMIT
                        ? s.substring(0, PREVIEW_LIMIT) + I18n.s(R.string.p34_module_preview_truncated, body.length)
                        : s;
            } else {
                rec.previewBinary = true;
            }
        } finally {
            try {
                conn.disconnect();
            } catch (Throwable e) {
                Logs.d("netprobe", "断开探测连接失败", e);
            }
        }
    }

    private static String pick(Map<String, String> headers, String key, String fallback) {
        if (headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) {
                    String v = e.getValue();
                    if (v != null && !v.trim().isEmpty()) return v;
                }
            }
        }
        return fallback;
    }
}
