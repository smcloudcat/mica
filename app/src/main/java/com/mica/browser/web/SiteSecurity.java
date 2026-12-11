package com.mica.browser.web;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.content.Context;
import android.webkit.WebSettings;
import android.webkit.WebView;

import com.mica.browser.data.Prefs;

import java.util.Locale;
import java.util.function.IntFunction;

/**
 * 站点连接安全策略。
 *
 * <p>两件事：</p>
 * <ol>
 *   <li><b>混合内容</b>：HTTPS 页面里的 http 子资源默认一律拦掉（NEVER_ALLOW），
 *       只在用户对某个站点明确放行时才降级到 COMPATIBILITY。旧版对所有站点
 *       直接用 COMPATIBILITY，等于允许脚本/样式被明文加载，属于可被劫持的洞。</li>
 *   <li><b>明文提示</b>：http 页面没有加密，地址栏要显性提示，并提供一键升级到 https。</li>
 * </ol>
 *
 * <p>判定逻辑全部是纯函数，方便单测；只有 {@link #applyTo} 与偏好读写碰 Android。</p>
 */
public final class SiteSecurity {

    /** 对应 {@link WebSettings#MIXED_CONTENT_NEVER_ALLOW}。 */
    public static final int MODE_BLOCK = WebSettings.MIXED_CONTENT_NEVER_ALLOW;
    /** 对应 {@link WebSettings#MIXED_CONTENT_COMPATIBILITY_MODE}。 */
    public static final int MODE_ALLOW = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE;

    private SiteSecurity() {}

    public static boolean isHttps(String url) {
        return url != null && url.regionMatches(true, 0, "https://", 0, 8);
    }

    public static boolean isHttp(String url) {
        return url != null && url.regionMatches(true, 0, "http://", 0, 7);
    }

    public static String hostOf(String url) {
        return AdRules.hostOf(url);
    }

    /**
     * 该页面该用哪种混合内容策略。
     *
     * <p>http 页面本身就没有「混合」的概念，模式无所谓；返回 BLOCK 保持默认，
     * 免得 http 页面里的跨域请求被误判。</p>
     */
    public static int mixedMode(String pageUrl, boolean allowed) {
        if (!isHttps(pageUrl)) return MODE_BLOCK;
        return allowed ? MODE_ALLOW : MODE_BLOCK;
    }

    /**
     * 这条子资源请求是否应该由我们主动拦下。
     *
     * <p>{@code NEVER_ALLOW} 时 WebView 自己也会拦，但拦了不会告诉 App，
     * 用户只会看到「样式/图片没了」却不知道为什么。所以再在
     * {@code shouldInterceptRequest} 里判一次：既能拦，也能计数，
     * 还能给出「站点想加载不安全内容」的提示。</p>
     *
     * @param pageUrl   当前主文档地址
     * @param reqUrl    子资源地址
     * @param allowed   用户是否对该站点放行了不安全内容
     * @param mainFrame 是否主文档（主文档不算混合内容，跳转由导航逻辑负责）
     */
    public static boolean shouldBlock(String pageUrl, String reqUrl, boolean allowed, boolean mainFrame) {
        if (mainFrame) return false;
        if (allowed) return false;
        if (!isHttps(pageUrl)) return false;
        return isHttp(reqUrl);
    }

    /**
     * 把 http 地址升级成 https（端口 80 一并去掉）。
     *
     * <p>只做字面替换，不校验站点是否真的支持 https —— 失败会走错误页，
     * 用户能看到并退回明文，比「悄悄用明文」安全。</p>
     */
    public static String upgradeToHttps(String url) {
        if (url == null) return null;
        if (isHttps(url)) return url;
        if (!isHttp(url)) return url;
        String rest = url.substring(7);
        int end = rest.length();
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        String authority = rest.substring(0, end);
        String tail = rest.substring(end);
        // 去掉显式的默认端口
        if (authority.endsWith(":80")) authority = authority.substring(0, authority.length() - 3);
        return "https://" + authority + tail;
    }

    /** 地址栏提示语；返回 null 表示不需要提示。 */
    public static String warningFor(String url, int mixedBlocked) {
        return warningFor(url, mixedBlocked, I18n::s);
    }

    public static String warningFor(String url, int mixedBlocked, IntFunction<String> text) {
        if (isHttp(url)) return text.apply(R.string.p34_module_unencrypted_page);
        if (isHttps(url) && mixedBlocked > 0) return String.format(Locale.ROOT,
                text.apply(R.string.p34_module_blocked_insecure), mixedBlocked);
        return null;
    }

    /** 按站点把策略应用到 WebView（换页时调用）。 */
    public static void applyTo(Context c, WebView w, String url) {
        if (w == null) return;
        String host = hostOf(url);
        boolean allowed = host != null && Prefs.mixedAllowed(c, host);
        try {
            w.getSettings().setMixedContentMode(mixedMode(url, allowed));
        } catch (Throwable t) {
            // 设置失败不致命：维持上一次的档位即可
            com.mica.browser.app.Logs.d("secure", "设置混合内容策略失败 host=" + host, t);
        }
    }
}
