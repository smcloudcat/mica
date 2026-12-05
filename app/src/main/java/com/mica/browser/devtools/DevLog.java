package com.mica.browser.devtools;

import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 开发者模式的内存日志：页面 console / 未捕获异常 / 网络请求。
 * 只保留最近 {@link #LIMIT} 条，按 WebView 实例归组（每个标签页各自一份）。
 */
public final class DevLog {

    public static final int LIMIT = 260;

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
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Runnable listener;
    private static boolean notifyPending;

    private DevLog() {}

    public static void setListener(Runnable r) {
        listener = r;
    }

    public static void add(WebView w, String level, String text) {
        if (text == null) return;
        String url = null;
        try {
            url = w == null ? null : w.getUrl();
        } catch (Throwable ignored) {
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

    /** 网络请求（在 IO 线程被调用，注意不要做重活）。 */
    public static void addNet(String url) {
        if (url == null) return;
        addRaw(NET, url, url);
    }

    public static List<Entry> console() {
        List<Entry> out = new ArrayList<>();
        synchronized (all) {
            for (Entry e : all) {
                if (!NET.equals(e.level)) out.add(e);
            }
        }
        return out;
    }

    public static List<Entry> net() {
        List<Entry> out = new ArrayList<>();
        synchronized (all) {
            for (Entry e : all) {
                if (NET.equals(e.level)) out.add(e);
            }
        }
        return out;
    }

    public static void clear() {
        synchronized (all) {
            all.clear();
        }
        notifyChange();
    }

    public static int count() {
        synchronized (all) {
            return all.size();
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
