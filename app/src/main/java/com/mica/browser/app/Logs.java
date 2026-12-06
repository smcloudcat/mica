package com.mica.browser.app;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.util.Log;

import com.mica.browser.data.Prefs;
import com.mica.browser.devtools.DevLog;

import java.util.HashMap;
import java.util.Map;

/**
 * 统一日志口，把捕获到的异常按「是否值得留痕」分三档。
 *
 * <p>这套分级是为了收掉散落各处的 {@code catch (Throwable ignored) {}}：那样写等于
 * 出问题时日志里一个字都没有，线上只能靠猜。但反过来把每一处都打成 ERROR 又会
 * 刷爆 logcat —— 浏览器每个资源、每帧 JS 桥调用都可能失败，噪声远大于信号。</p>
 *
 * <p>三档约定：</p>
 * <ul>
 *   <li><b>资源清理失败</b>（{@code close()} / {@code disconnect()} / 取消任务）——
 *       调用方已不再需要该资源，失败不改变任何状态，可以吞。但必须在 catch 里写清
 *       {@code // 忽略：} 的理由，让下一个读代码的人知道这是判断过的，不是漏的。</li>
 *   <li>{@link #w}：**可降级**的失败 —— 网络抖动、解析失败、可选功能不可用。
 *       功能退化但仍可用，属于「想知道但不该惊动用户」。</li>
 *   <li>{@link #e}：**真错误** —— 数据可能丢、状态可能不一致、用户操作没生效。</li>
 * </ul>
 *
 * <p>WARN 及以上会同时写 logcat 和开发者模式面板（{@link DevLog}），
 * 用户遇到怪问题打开「开发者」就能看到，不用连电脑。同一 scope 做了节流，
 * 避免一个坏页面刷掉整块日志。</p>
 */
public final class Logs {

    /** logcat 统一 tag 前缀，用 {@code adb logcat -s Mica:*} 一次拿全。 */
    private static final String TAG = "Mica";

    /** logcat 单条上限，超了会被截断，手动分段。 */
    private static final int MAX_LINE = 3800;

    /** 同一 scope 每秒最多往开发者面板写几条（logcat 不节流）。 */
    private static final int PANEL_PER_SEC = 4;

    private static final Map<String, long[]> BUDGET = new HashMap<>();

    /** 是否为 debuggable 构建；null 表示还没算过。 */
    private static volatile Boolean debuggable;

    private Logs() {}

    /** 详细日志开关：debug 构建默认开，release 可以在开发者面板里手动打开。 */
    public static boolean verbose() {
        if (isDebuggable()) return true;
        try {
            return Prefs.verboseLog(App.get());
        } catch (Throwable e) {
            // 忽略：App 未初始化（单元测试/极早期）时按「非 debug」处理
            return false;
        }
    }

    /**
     * 用 {@code FLAG_DEBUGGABLE} 而不是 {@code BuildConfig.DEBUG}：AGP 8 起默认不生成
     * BuildConfig，而且运行时标志对「debug 签名但已打包」的构建也成立，更贴近事实。
     */
    private static boolean isDebuggable() {
        Boolean v = debuggable;
        if (v != null) return v;
        boolean r = false;
        try {
            Context c = App.get();
            if (c != null) {
                r = (c.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
            }
        } catch (Throwable e) {
            // 忽略：拿不到 ApplicationInfo 就当 release，最多少打几条日志
        }
        debuggable = r;
        return r;
    }

    public static void d(String scope, String msg) {
        if (!verbose()) return;
        Log.d(TAG + "/" + scope, msg);
    }

    public static void d(String scope, String msg, Throwable t) {
        if (!verbose()) return;
        Log.d(TAG + "/" + scope, msg, t);
    }

    public static void w(String scope, String msg) {
        w(scope, msg, null);
    }

    public static void w(String scope, String msg, Throwable t) {
        String line = msg == null ? "" : msg;
        if (t != null) line = line + " · " + brief(t);
        Log.w(TAG + "/" + scope, line, t);
        panel("warn", scope, line);
    }

    public static void e(String scope, String msg) {
        e(scope, msg, null);
    }

    public static void e(String scope, String msg, Throwable t) {
        String line = msg == null ? "" : msg;
        if (t != null) line = line + " · " + brief(t);
        Log.e(TAG + "/" + scope, line, t);
        panel("error", scope, line);
    }

    /** 异常的单行摘要：类型 + message，不铺栈（栈在 logcat 里）。 */
    public static String brief(Throwable t) {
        if (t == null) return "";
        String m = t.getMessage();
        String n = t.getClass().getSimpleName();
        return m == null || m.isEmpty() ? n : n + ": " + m;
    }

    private static void panel(String level, String scope, String line) {
        if (!allowPanel(scope)) return;
        try {
            DevLog.addRaw(level, "[" + scope + "] " + truncate(line), null);
        } catch (Throwable e) {
            // 忽略：面板日志本身失败时没有更低一级的落点，写 logcat 兜底
            Log.w(TAG, "写入开发者日志失败", e);
        }
    }

    /** 按 scope 做秒级配额，超了只留 logcat。 */
    private static boolean allowPanel(String scope) {
        long now = System.currentTimeMillis();
        long[] box;
        synchronized (BUDGET) {
            box = BUDGET.get(scope);
            if (box == null) {
                box = new long[]{now, 0};
                BUDGET.put(scope, box);
            }
            if (now - box[0] >= 1000) {
                box[0] = now;
                box[1] = 0;
            }
            if (box[1] >= PANEL_PER_SEC) return false;
            box[1]++;
        }
        return true;
    }

    private static String truncate(String s) {
        if (s == null) return "";
        return s.length() <= MAX_LINE ? s : s.substring(0, MAX_LINE) + "…";
    }
}
