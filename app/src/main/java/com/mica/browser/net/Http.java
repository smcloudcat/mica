package com.mica.browser.net;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import com.mica.browser.app.Logs;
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
                } catch (Throwable e) {
                    Logs.d("http", "关闭输入流失败", e);
                }
            }
        } finally {
            try {
                conn.disconnect();
            } catch (Throwable e) {
                Logs.d("http", "断开连接失败", e);
            }
        }
    }

    /** 下载进度回调（后台线程，返回 false 表示取消）。 */
    public interface Progress {
        boolean onProgress(long done, long total);
    }

    /** 用户主动取消。 */
    public static final class Cancelled extends Exception {
        public Cancelled() {
            super(I18n.s(R.string.p34_module_cancelled));
        }
    }

    /**
     * 下载到文件：先写 .part，校验长度后再改名，避免中断留下半截包被当成好包安装。
     *
     * @return 实际写入字节数
     */
    public static long download(String url, java.io.File dst, int timeoutMs, Progress p) throws Exception {
        java.io.File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        java.io.File tmp = new java.io.File(dst.getAbsolutePath() + ".part");
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "Mica/1.1 (+https://github.com/smcloudcat/mica)");
        try {
            int code = conn.getResponseCode();
            if (code != 200) throw new IllegalStateException("HTTP " + code);
            long total = conn.getContentLengthLong();
            InputStream in = conn.getInputStream();
            long done = 0;
            try (java.io.OutputStream out = new java.io.FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    if (p != null && !p.onProgress(done, total)) throw new Cancelled();
                }
                out.flush();
            } finally {
                try {
                    in.close();
                } catch (Throwable e) {
                    Logs.d("http", "关闭输入流失败", e);
                }
            }
            if (total > 0 && done != total) {
                throw new IllegalStateException(I18n.s(R.string.p34_module_incomplete_download, done, total));
            }
            if (done <= 0) throw new IllegalStateException(I18n.s(R.string.p34_module_empty_download));
            if (dst.exists() && !dst.delete()) dst = new java.io.File(dst.getAbsolutePath() + "1");
            if (!tmp.renameTo(dst)) throw new IllegalStateException(I18n.s(R.string.p34_module_save_apk_failed));
            return done;
        } catch (Throwable t) {
            if (tmp.exists()) tmp.delete();
            if (t instanceof Exception) throw (Exception) t;
            throw new Exception(t);
        } finally {
            try {
                conn.disconnect();
            } catch (Throwable e) {
                Logs.d("http", "断开连接失败", e);
            }
        }
    }
}
