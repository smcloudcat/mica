package com.mica.browser.net;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** 极简 HTTP 文本 GET（下载规则、探测可用性用）。 */
public final class Http {

    private Http() {}

    /** 读取文本响应；超时或非 200 抛异常，由调用方决定是否换源。 */
    public static String getText(String url, int timeoutMs, int maxBytes) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestProperty("User-Agent", "Mica/1.1 (+https://github.com/smcloudcat/mica)");
        conn.setInstanceFollowRedirects(true);
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new IllegalStateException("HTTP " + code);
            InputStream in = conn.getInputStream();
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() >= maxBytes) break;
                }
                return new String(bos.toByteArray(), "UTF-8");
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        } finally {
            try {
                conn.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }
}
