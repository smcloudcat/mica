package com.mica.browser.devtools;

import com.mica.browser.app.Logs;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * 开发者模式的内存日志：页面 console / 未捕获异常 / 网络请求。
 *
 * console 日志保留最近 {@link #LIMIT} 条，网络请求保留最近 {@link #NET_LIMIT} 条。
 * 网络记录是结构化的 {@link NetRecord}，点开可以看请求头、响应头与发起者。
 */
public final class DevLog {

    public static final int LIMIT = 260;
    public static final int NET_LIMIT = 200;

    public static final String NET = "net";
    public static final String CMD = "cmd";

    public static class Entry {
        public final long time;
        public final String level;
        public final String text;
        public final String url;

        Entry(long time, String level, String text, String url) {
            this.time = time;
            this.level = level;
            this.text = text;
            this.url = url;
        }

        public String timeText() {
            return new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(new Date(time));
        }

        public boolean isError() {
            return "error".equals(level);
        }

        public boolean isWarn() {
            return "warn".equals(level);
        }
    }

    private static final List<Entry> all = new ArrayList<>();
    private static final List<NetRecord> nets = new ArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Runnable listener;
    private static boolean notifyPending;
    private static long netSeq;

    private DevLog() {}

    public static void setListener(Runnable r) {
        listener = r;
    }

    public static void add(WebView w, String level, String text) {
        if (text == null) return;
        String url = null;
        try {
            url = w == null ? null : w.getUrl();
        } catch (Throwable e) {
            // 忽略：WebView 可能已销毁，拿不到 URL 就记空
            Logs.d("devlog", "读取页面 URL 失败", e);
        }
        addRaw(level == null ? "log" : level, text, url);
    }

    public static void addRaw(String level, String text, String url) {
        synchronized (all) {
            all.add(new Entry(System.currentTimeMillis(), level, text, url));
            while (all.size() > LIMIT) all.remove(0);
        }
        notifyChange();
    }

    // ---------------------------------------------------------------- 网络

    /** 记录一条请求（在 IO 线程被调用，注意不要做重活）。 */
    public static NetRecord addNet(WebResourceRequest req) {
        if (req == null || req.getUrl() == null) return null;
        NetRecord r = new NetRecord(++netSeq, req.getUrl().toString(), req.getMethod(),
                req.isForMainFrame());
        try {
            java.util.Map<String, String> hs = req.getRequestHeaders();
            if (hs != null) {
                for (java.util.Map.Entry<String, String> e : hs.entrySet()) {
                    r.requestHeaders.put(e.getKey(), e.getValue());
                }
            }
        } catch (Throwable e) {
            // 忽略：请求头拿不到时该记录仍可展示 URL 与状态码
            Logs.d("devlog", "读取请求头失败", e);
        }
        synchronized (nets) {
            nets.add(r);
            while (nets.size() > NET_LIMIT) nets.remove(0);
        }
        notifyChange();
        return r;
    }

    public static List<NetRecord> net() {
        synchronized (nets) {
            return new ArrayList<>(nets);
        }
    }

    public static NetRecord netById(long id) {
        synchronized (nets) {
            for (int i = nets.size() - 1; i >= 0; i--) {
                if (nets.get(i).id == id) return nets.get(i);
            }
        }
        return null;
    }

    /**
     * 用页面里的 PerformanceResourceTiming 回填状态码、资源类型（发起者）、耗时与大小。
     * 同 URL 可能被请求多次，按时间顺序给还没填过状态码的记录各配一条。
     */
    public static void applyPerf(String json) {
        if (json == null || json.isEmpty()) return;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String u = o.optString("u", "");
                if (u.isEmpty()) continue;
                NetRecord target = null;
                synchronized (nets) {
                    for (int k = 0; k < nets.size(); k++) {
                        NetRecord r = nets.get(k);
                        if (r.url.equals(u) && r.status == 0) {
                            target = r;
                            break;
                        }
                    }
                }
                if (target == null) continue;
                target.initiatorType = o.optString("t", "");
                target.status = o.optInt("s", 0);
                target.durationMs = o.optLong("d", -1);
                target.transferSize = o.optLong("ts", -1);
                target.encodedSize = o.optLong("es", -1);
                String p = o.optString("n", "");
                if (!p.isEmpty()) target.protocol = p;
            }
        } catch (Throwable e) {
            Logs.w("devlog", "回填 PerformanceResourceTiming 失败", e);
        }
        notifyChange();
    }

    /** 请求的发起者（Referer）有时只在页面侧能补到。 */
    public static void applyInitiators() {
        synchronized (nets) {
            for (NetRecord r : nets) {
                if (r.initiator != null) continue;
                String ref = headerIgnoreCase(r.requestHeaders, "Referer");
                if (ref != null && !ref.isEmpty()) r.initiator = ref;
            }
        }
    }

    private static String headerIgnoreCase(java.util.Map<String, String> hs, String key) {
        if (hs == null) return null;
        for (Iterator<java.util.Map.Entry<String, String>> it = hs.entrySet().iterator(); it.hasNext(); ) {
            java.util.Map.Entry<String, String> e = it.next();
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) return e.getValue();
        }
        return null;
    }

    // ---------------------------------------------------------------- console

    public static List<Entry> console() {
        List<Entry> out = new ArrayList<>();
        synchronized (all) {
            for (Entry e : all) {
                if (!NET.equals(e.level)) out.add(e);
            }
        }
        return out;
    }

    public static void clear() {
        synchronized (all) {
            all.clear();
        }
        synchronized (nets) {
            nets.clear();
        }
        notifyChange();
    }

    public static void clearNet() {
        synchronized (nets) {
            nets.clear();
        }
        notifyChange();
    }

    public static int count() {
        synchronized (all) {
            return all.size();
        }
    }

    public static int netCount() {
        synchronized (nets) {
            return nets.size();
        }
    }

    private static void notifyChange() {
        if (listener == null || notifyPending) return;
        notifyPending = true;
        // 合并高频回调（一个页面加载能刷几百条请求）
        MAIN.postDelayed(() -> {
            notifyPending = false;
            Runnable r = listener;
            if (r != null) r.run();
        }, 120);
    }
}
