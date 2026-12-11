package com.mica.browser.proxy;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import com.mica.browser.app.Logs;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URLEncoder;

/**
 * 内置内核的控制接口（mihomo external-controller）。
 *
 * <p>内核启动时会监听 127.0.0.1:(mixed-port + 100)，
 * 通过它可以做真实测速（走代理链路）、在线切换节点、切换分流模式，
 * 全部不需要重启内核。</p>
 *
 * <p>这里手写最小 HTTP 客户端：Android 的 HttpURLConnection 不支持 PATCH，
 * 而切换分流模式恰好要用 PATCH。</p>
 */
public final class CoreApi {

    private static final String TAG = "CoreApi";
    /** 测速目标：204，返回体极小，能真实反映代理链路时延。 */
    private static final String TEST_URL = "http://www.gstatic.com/generate_204";

    private CoreApi() {}

    public static int apiPort() {
        int p = MihomoCore.port();
        return p > 0 ? p + 100 : 0;
    }

    public static boolean available() {
        return MihomoCore.isRunning() && apiPort() > 0;
    }

    /** 单个节点真实延迟（毫秒），失败返回 -1。也可传分组名，取组内当前节点的延迟。 */
    public static int delay(String name, int timeoutMs) {
        if (name == null || name.isEmpty() || !available()) return -1;
        try {
            String q = "?timeout=" + timeoutMs + "&url=" + URLEncoder.encode(TEST_URL, "UTF-8");
            String s = request("/proxies/" + enc(name) + "/delay" + q, "GET", null, timeoutMs + 1500);
            JSONObject o = new JSONObject(s);
            int d = o.optInt("delay", -1);
            return d > 0 ? d : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 在分组里选中某个节点，成功返回 true。 */
    public static boolean select(String group, String name) {
        if (group == null || name == null || !available()) return false;
        try {
            JSONObject body = new JSONObject();
            body.put("name", name);
            request("/proxies/" + enc(group), "PUT", body.toString(), 2500);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "select " + group + " -> " + name + " fail: " + t);
            return false;
        }
    }

    /** 分组里当前选中的节点名。 */
    public static String now(String group) {
        if (group == null || !available()) return "";
        try {
            return new JSONObject(request("/proxies/" + enc(group), "GET", null, 2000)).optString("now", "");
        } catch (Throwable t) {
            return "";
        }
    }

    /** 切换分流模式：rule / global / direct，成功返回 true。 */
    public static boolean setMode(String mode) {
        if (mode == null || !available()) return false;
        try {
            JSONObject body = new JSONObject();
            body.put("mode", mode);
            request("/configs", "PATCH", body.toString(), 2500);
            if ("global".equals(mode)) {
                // 全局模式下流量走 GLOBAL 组，它默认是 DIRECT，
                // 这里指到出口组，否则"全局代理"等于没开。
                select("GLOBAL", MihomoCore.GROUP);
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "setMode " + mode + " fail: " + t);
            return false;
        }
    }

    public static String version() {
        if (!available()) return "";
        try {
            return new JSONObject(request("/version", "GET", null, 1500)).optString("version", "");
        } catch (Throwable t) {
            return "";
        }
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    // ------------------------------------------------------------ 极简 HTTP

    private static String request(String path, String method, String body, int timeout) throws Exception {
        int port = apiPort();
        if (port <= 0) throw new IllegalStateException(I18n.s(R.string.p34_network_core_off));
        byte[] data = body == null ? null : body.getBytes("UTF-8");
        StringBuilder req = new StringBuilder();
        req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
        req.append("Host: 127.0.0.1:").append(port).append("\r\n");
        req.append("Accept: application/json\r\n");
        req.append("Connection: close\r\n");
        if (data != null) {
            req.append("Content-Type: application/json\r\n");
            req.append("Content-Length: ").append(data.length).append("\r\n");
        }
        req.append("\r\n");

        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 1500);
            s.setSoTimeout(Math.max(1200, timeout));
            OutputStream out = s.getOutputStream();
            out.write(req.toString().getBytes("UTF-8"));
            if (data != null) out.write(data);
            out.flush();

            byte[] raw = readAll(s.getInputStream());
            String head = new String(raw, 0, Math.min(raw.length, 2048), "UTF-8");
            int code = 0;
            int sp = head.indexOf(' ');
            if (sp > 0 && head.length() >= sp + 4) {
                try {
                    code = Integer.parseInt(head.substring(sp + 1, sp + 4).trim());
                } catch (Throwable e) {
                    Logs.d("coreapi", "解析控制接口状态码失败", e);
                }
            }
            int split = indexOf(raw, "\r\n\r\n".getBytes("UTF-8"));
            byte[] payload = split < 0 ? new byte[0] : slice(raw, split + 4, raw.length);
            String lowHead = head.toLowerCase();
            if (lowHead.contains("transfer-encoding: chunked")) payload = dechunk(payload);
            String text = new String(payload, "UTF-8");
            if (code >= 400) throw new IllegalStateException("HTTP " + code + " " + text);
            return text;
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        try (InputStream src = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = src.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }

    /** chunked 编码解码（按字节处理，避免中文被截断）。 */
    private static byte[] dechunk(byte[] b) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int i = 0;
        while (i < b.length) {
            int nl = indexOf(b, "\r\n".getBytes(), i);
            if (nl < 0) break;
            String hex = new String(b, i, nl - i, java.nio.charset.StandardCharsets.US_ASCII).trim();
            int semi = hex.indexOf(';');
            if (semi > 0) hex = hex.substring(0, semi);
            int len;
            try {
                len = Integer.parseInt(hex.trim(), 16);
            } catch (Throwable t) {
                break;
            }
            if (len <= 0) break;
            int start = nl + 2;
            int end = Math.min(b.length, start + len);
            out.write(b, start, end - start);
            i = end + 2;
        }
        return out.toByteArray();
    }

    private static int indexOf(byte[] b, byte[] needle) {
        return indexOf(b, needle, 0);
    }

    private static int indexOf(byte[] b, byte[] needle, int from) {
        outer:
        for (int i = Math.max(0, from); i <= b.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (b[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static byte[] slice(byte[] b, int from, int to) {
        int len = Math.max(0, to - from);
        byte[] out = new byte[len];
        System.arraycopy(b, Math.min(from, b.length), out, 0, Math.min(len, b.length - Math.min(from, b.length)));
        return out;
    }
}
