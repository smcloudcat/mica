package com.mica.browser.proxy;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.os.Handler;
import android.os.Looper;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 订阅拉取。 */
public final class SubscriptionFetcher {

    public interface Callback {
        void onResult(ClashParser.Result result, String error);
    }

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private SubscriptionFetcher() {}

    public static void fetch(String url, String name, String userAgent, Callback cb) {
        EXEC.execute(() -> {
            String err = "";
            ClashParser.Result result = null;
            try {
                result = parse(fetchText(url, userAgent), name);
                if (result.entries.isEmpty()) {
                    err = result.error == null || result.error.isEmpty() ? I18n.s(R.string.p34_network_no_nodes) : result.error;
                }
            } catch (Throwable t) {
                err = t.getMessage() == null ? t.toString() : t.getMessage();
            }
            final ClashParser.Result r = result;
            final String e = err;
            MAIN.post(() -> cb.onResult(r, e));
        });
    }

    public static ClashParser.Result parse(String text, String name) {
        return ClashParser.parse(text, name);
    }

    public static String fetchText(String urlStr, String userAgent) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", userAgent == null || userAgent.isEmpty()
                ? "ClashforWindows/0.20.39" : userAgent);
        conn.setRequestProperty("Accept", "*/*");
        int code = conn.getResponseCode();
        if (code >= 400) throw new Exception("HTTP " + code);
        InputStream in = conn.getInputStream();
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
            if (bos.size() > 8 * 1024 * 1024) break;
        }
        in.close();
        conn.disconnect();
        return new String(bos.toByteArray(), "UTF-8");
    }

    public static int count(List<ProxyEntry> list) {
        return list == null ? 0 : list.size();
    }
}
