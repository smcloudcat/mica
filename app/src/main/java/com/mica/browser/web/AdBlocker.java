package com.mica.browser.web;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import com.mica.browser.app.Logs;
import android.content.Context;
import android.webkit.WebView;

import com.mica.browser.app.AppExecutors;
import com.mica.browser.data.Prefs;
import com.mica.browser.net.Http;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 广告/追踪拦截。
 *
 * <p>规则来源分两层：{@code assets/adblock/builtin.txt} 内置快照（随包发布），
 * 以及 {@code files/adblock/extra.txt} 用户更新的第三方规则。两层合并后交给
 * {@link AdRules} 做 ABP 语法匹配。
 *
 * <p>除网络请求拦截外，还负责元素隐藏 CSS：把命中的选择器交给页面里的
 * document-start 脚本插入 {@code <style>}，这样广告位不会在渲染后才闪一下。
 */
public final class AdBlocker {

    private static final String EXTRA_FILE = "extra.txt";

    private static volatile AdRules rules = AdRules.empty();
    private static volatile String builtinText = "";
    private static volatile boolean loading;

    private AdBlocker() {}

    /** 应用启动时调用一次：后台解析内置规则 + 已下载的第三方规则。 */
    public static void init(Context context) {
        final Context app = context.getApplicationContext();
        // 白名单必须在这里同步恢复：请求线程只看内存缓存，
        // 少了这一步，进程重启后白名单会静默失效（界面还会显示成没加过）
        allowCache = Prefs.getStr(app, "adblock_allow", "");
        if (loading) return;
        loading = true;
        AppExecutors.run(() -> {
            AdRules r = AdRules.empty();
            String builtin = readAsset(app, "adblock/builtin.txt");
            r.parse(builtin);
            builtinText = builtin;
            r.parse(readFile(new File(dir(app), EXTRA_FILE)));
            rules = r;
        });
    }

    public static AdRules rules() {
        return rules;
    }

    /** 测试用：直接注入规则文本（JVM 单测里没有 Context 可读 assets）。 */
    static void setRulesForTest(String text) {
        rules = AdRules.empty().parse(text);
    }

    /** 测试用：直接设置站点白名单缓存。 */
    static void setAllowCacheForTest(String list) {
        allowCache = list == null ? "" : list;
    }

    // ---------------------------------------------------------------- 判定

    /**
     * 是否应该拦截该请求。
     *
     * @param url      资源地址
     * @param pageHost 打开该资源的页面主机（用于站点白名单）
     */
    public static boolean shouldBlock(String url, String pageHost) {
        if (url == null) return false;
        String lower = url.toLowerCase();
        if (!lower.startsWith("http")) return false;
        if (pageHost != null && isAllowedHost(pageHost)) return false;
        return rules.blocked(lower);
    }

    /** 兼容旧签名：不看页面白名单。 */
    public static boolean shouldBlock(String url) {
        return shouldBlock(url, null);
    }

    /** 某个页面命中的元素隐藏 CSS；没命中返回空串。 */
    public static String hideCss(String pageUrl) {
        try {
            // 站点进了白名单就彻底放行，连元素隐藏也不做
            if (isAllowedHost(AdRules.hostOf(pageUrl))) return "";
            return rules.hideCss(pageUrl);
        } catch (Throwable e) {
            return "";
        }
    }

    // ---------------------------------------------------------------- 站点白名单

    private static volatile String allowCache = "";

    /** 带 Context 的查询（设置页用）。 */
    public static boolean isAllowedHost(Context c, String host) {
        if (host == null || host.isEmpty()) return false;
        if (allowCache.isEmpty()) allowCache = Prefs.getStr(c, "adblock_allow", "");
        return isAllowedHost(host);
    }

    /** 不看 Context 的版本，供请求线程使用（白名单缓存一份在内存里）。 */
    public static boolean isAllowedHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String list = allowCache;
        if (list == null || list.isEmpty()) return false;
        String h = host.toLowerCase();
        for (String raw : list.split("\n")) {
            String d = raw.trim().toLowerCase();
            if (!d.isEmpty() && (h.equals(d) || h.endsWith("." + d))) return true;
        }
        return false;
    }

    public static String allowList(Context c) {
        if (allowCache.isEmpty()) allowCache = Prefs.getStr(c, "adblock_allow", "");
        return allowCache;
    }

    private static void setAllowList(Context c, String list) {
        allowCache = list == null ? "" : list;
        Prefs.setStr(c, "adblock_allow", allowCache);
    }

    /** 清空白名单。 */
    public static void clearAllowList(Context c) {
        setAllowList(c, "");
    }

    /** 切换当前站点的白名单，返回切换后「是否放行」。 */
    public static boolean toggleSite(Context c, String host) {
        if (host == null || host.isEmpty()) return false;
        String list = allowList(c);
        StringBuilder sb = new StringBuilder();
        boolean removed = false;
        for (String raw : list.split("\n")) {
            String d = raw.trim();
            if (d.isEmpty()) continue;
            if (d.equalsIgnoreCase(host)) {
                removed = true;
                continue;
            }
            if (sb.length() > 0) sb.append('\n');
            sb.append(d);
        }
        if (!removed) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(host.toLowerCase());
        }
        setAllowList(c, sb.toString());
        return !removed;
    }

    // ---------------------------------------------------------------- 规则更新

    public interface UpdateCallback {
        void onResult(boolean ok, int blockRules, String message);
    }

    /** 规则更新源（多源回退，和检查更新同一套思路）。 */
    private static final String[] RULE_SOURCES = {
            "https://gh-proxy.com/https://raw.githubusercontent.com/easylist/easylistchina/master/easylistchina.txt",
            "https://ghfast.top/https://raw.githubusercontent.com/easylist/easylistchina/master/easylistchina.txt",
            "https://raw.githubusercontent.com/easylist/easylistchina/master/easylistchina.txt",
    };

    /** 拉取第三方规则并落盘；失败保留原有规则。 */
    public static void updateRules(Context context, UpdateCallback cb) {
        final Context app = context.getApplicationContext();
        AppExecutors.run(() -> {
            String body = null;
            String err = I18n.s(R.string.p34_module_rules_unreachable);
            for (String src : RULE_SOURCES) {
                try {
                    String t = Http.getText(src, 6000, 4 * 1024 * 1024);
                    if (t != null && t.contains("##")) {
                        body = t;
                        break;
                    }
                } catch (Throwable e) {
                    err = e.getClass().getSimpleName();
                }
            }
            if (body == null) {
                String m = err;
                AppExecutors.main(() -> cb.onResult(false, rules.blockCount(), m));
                return;
            }
            // 先用新规则试解析，确认有货再落盘，避免写坏文件
            AdRules test = AdRules.empty();
            test.parse(builtinText);
            test.parse(body);
            if (test.blockCount() <= 0) {
                AppExecutors.main(() -> cb.onResult(false, rules.blockCount(), I18n.s(R.string.p34_module_rules_parse_failed)));
                return;
            }
            boolean saved = writeFile(new File(dir(app), EXTRA_FILE), body);
            if (saved) rules = test;
            final int n = test.blockCount();
            AppExecutors.main(() -> cb.onResult(saved, n, saved ? I18n.s(R.string.p34_module_updated) : I18n.s(R.string.p34_module_write_failed)));
        });
    }

    public static int ruleCount() {
        return rules.blockCount();
    }

    public static boolean hasExtraRules(Context c) {
        File f = new File(dir(c), EXTRA_FILE);
        return f.exists() && f.length() > 0;
    }

    public static String extraRulesInfo(Context c) {
        File f = new File(dir(c), EXTRA_FILE);
        if (!f.exists() || f.length() == 0) return "";
        java.text.SimpleDateFormat fmt =
                new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA);
        return fmt.format(new java.util.Date(f.lastModified())) + " · " + (f.length() / 1024) + " KB";
    }

    // ---------------------------------------------------------------- 元素隐藏脚本

    private static final String HIDE_JS =
            "(function(){if(window.__mica_hide)return;window.__mica_hide=1;" +
                    "function apply(){try{var css=Mica.hideCss();if(!css)return;" +
                    "var e=document.getElementById('__mica_hide_css');" +
                    "if(!e){e=document.createElement('style');e.id='__mica_hide_css';" +
                    "(document.head||document.documentElement).appendChild(e);}" +
                    "if(e.textContent!==css)e.textContent=css;}catch(err){}}" +
                    "apply();" +
                    "document.addEventListener('DOMContentLoaded',apply);" +
                    "window.addEventListener('load',apply);" +
                    // 单页应用与懒加载的广告位：低频补几次，别一直跑
                    "var n=0,t=setInterval(function(){apply();if(++n>12)clearInterval(t);},700);" +
                    "})();";

    /** 挂 document-start 脚本，让隐藏样式在首屏绘制前就位。 */
    public static void install(WebView w) {
        if (w == null) return;
        try {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(
                    androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
                        w, HIDE_JS, java.util.Collections.singleton("*"));
                return;
            }
        } catch (Throwable e) {
            Logs.w("adblock", "document-start 注入隐藏规则失败，改为加载后注入", e);
        }
        try {
            w.evaluateJavascript(HIDE_JS, null);
        } catch (Throwable e) {
            Logs.w("adblock", "注入元素隐藏规则失败，本页可能残留广告", e);
        }
    }

    // ---------------------------------------------------------------- 文件

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), "adblock");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static String readAsset(Context c, String name) {
        try {
            InputStream in = c.getAssets().open(name);
            try {
                return readAll(in);
            } finally {
                in.close();
            }
        } catch (Throwable e) {
            return "";
        }
    }

    private static String readFile(File f) {
        if (!f.exists()) return "";
        try {
            FileInputStream in = new FileInputStream(f);
            try {
                return readAll(in);
            } finally {
                in.close();
            }
        } catch (Throwable e) {
            return "";
        }
    }

    private static boolean writeFile(File f, String text) {
        try {
            FileOutputStream out = new FileOutputStream(f);
            try {
                out.write(text.getBytes("UTF-8"));
                out.flush();
            } finally {
                out.close();
            }
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), "UTF-8");
    }

    /** 供设置/调试面板展示规则概况。 */
    public static List<String> summary(Context c) {
        AdRules r = rules;
        List<String> out = new ArrayList<>();
        out.add(I18n.s(R.string.p34_module_block_rules, r.blockCount()));
        out.add(I18n.s(R.string.p34_module_allow_rules, r.allowCount()));
        out.add(I18n.s(R.string.p34_module_hide_rules, r.hideCount()));
        out.add(I18n.s(R.string.p34_module_skipped_rules, r.skippedCount()));
        String extra = extraRulesInfo(c);
        out.add(extra.isEmpty() ? I18n.s(R.string.p34_module_extra_rules_missing) : I18n.s(R.string.p34_module_extra_rules, extra));
        return out;
    }
}
