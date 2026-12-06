package com.mica.browser.web;

import com.mica.browser.app.Logs;
import android.content.Context;
import android.content.res.Configuration;
import android.webkit.WebView;

import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewFeature;

import com.mica.browser.data.Prefs;

/**
 * 网页夜间模式。
 *
 * <p>两条路径，按能力选择：
 * <ol>
 *   <li><b>算法暗化</b>（Android 13+ 且 WebView 支持）：官方方案，只给没写
 *       {@code prefers-color-scheme} 的页面加暗色，质量最好。但它有一个硬条件：
 *       <b>应用本身必须处于深色主题</b>，否则设置不生效——这就是之前「开了夜间
 *       没反应」的根因。</li>
 *   <li><b>反色兜底</b>：注入 CSS {@code filter:invert(1) hue-rotate(180deg)}，
 *       图片/视频再反一次抵消。生效条件与应用主题无关，所以在浅色主题下也能用。</li>
 * </ol>
 *
 * <p>反色脚本会先看页面背景亮度，本来就是深色的站点跳过，避免「深色站被反成浅色」。
 */
public final class NightMode {

    private static final java.util.Map<WebView, androidx.webkit.ScriptHandler> HANDLERS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private NightMode() {}

    // ---------------------------------------------------------------- 状态

    /** 当前时间点是否应该进入网页夜间。 */
    public static boolean active(Context c) {
        switch (Prefs.nightMode(c)) {
            case Prefs.NIGHT_ALWAYS:
                return true;
            case Prefs.NIGHT_OFF:
                return false;
            case Prefs.NIGHT_SCHEDULE:
                return inSchedule(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY),
                        Prefs.nightStartHour(c), Prefs.nightEndHour(c));
            case Prefs.NIGHT_SYSTEM:
            default:
                return systemDark(c);
        }
    }

    /** 定时区间判断，支持跨零点（22 → 7）。 */
    public static boolean inSchedule(int hour, int start, int end) {
        if (start == end) return true;
        if (start < end) return hour >= start && hour < end;
        return hour >= start || hour < end;
    }

    public static boolean systemDark(Context c) {
        try {
            Configuration cfg = c.getResources().getConfiguration();
            return (cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable e) {
            return false;
        }
    }

    /** 能否走官方算法暗化（要求：特性可用 + 应用处于深色主题）。 */
    public static boolean nativeAvailable(Context c) {
        try {
            return WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)
                    && systemDark(c);
        } catch (Throwable e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- 应用到 WebView

    /**
     * 把当前夜间设置应用到某个 WebView。切换开关后调用即可，无需重建 WebView。
     */
    public static void apply(Context c, WebView w) {
        if (w == null) return;
        boolean on = active(c);
        boolean nativeOk = on && nativeAvailable(c);

        // 1) 官方算法暗化
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(w.getSettings(), nativeOk);
            } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                WebSettingsCompat.setForceDark(w.getSettings(),
                        nativeOk ? WebSettingsCompat.FORCE_DARK_ON : WebSettingsCompat.FORCE_DARK_OFF);
            }
        } catch (Throwable e) {
            Logs.w("night", "设置 WebView 原生深色失败，退回 CSS 反色", e);
        }

        // 2) 反色兜底（算法暗化已生效时不再叠加，否则会被反两次）
        boolean needCss = on && !nativeOk && Prefs.nightForceInvert(c);
        if (needCss) installCss(w);
        else removeCss(w);
    }

    private static void installCss(WebView w) {
        try {
            if (HANDLERS.containsKey(w)) {
                // 已挂过：新页面导航会自动执行，不用重复注册
                w.evaluateJavascript(CSS_JS, null);
                return;
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                androidx.webkit.ScriptHandler h = androidx.webkit.WebViewCompat
                        .addDocumentStartJavaScript(w, CSS_JS, java.util.Collections.singleton("*"));
                HANDLERS.put(w, h);
                w.evaluateJavascript(CSS_JS, null);
                return;
            }
        } catch (Throwable e) {
            Logs.w("night", "document-start 注入夜间样式失败，改为加载后注入", e);
        }
        try {
            w.evaluateJavascript(CSS_JS, null);
        } catch (Throwable e) {
            Logs.w("night", "立即注入夜间样式失败，本页可能未变暗", e);
        }
    }

    private static void removeCss(WebView w) {
        androidx.webkit.ScriptHandler h = HANDLERS.remove(w);
        if (h != null) {
            try {
                h.remove();
            } catch (Throwable e) {
                Logs.d("night", "移除 document-start 句柄失败", e);
            }
        }
        try {
            // 已经插进去的样式要清掉，否则关掉开关后页面还是暗的
            w.evaluateJavascript(
                    "(function(){var e=document.getElementById('__mica_night_css');" +
                            "if(e)e.parentNode.removeChild(e);" +
                            "window.__mica_night=0;})();", null);
        } catch (Throwable e) {
            Logs.w("night", "移除夜间样式失败，关闭后页面可能仍是暗的", e);
        }
    }

    /** 页面跳转/销毁后清理登记（避免 WeakHashMap 长期持有脚本句柄）。 */
    public static void forget(WebView w) {
        if (w == null) return;
        HANDLERS.remove(w);
    }

    // ---------------------------------------------------------------- 注入脚本

    /** 反色样式本体，单独暴露便于单测。 */
    static final String INVERT_CSS =
            // 先把根布景设成白，再整页反色：白底会被反成黑底、黑字反成白字。
            // 若直接给 html 设深色底，它自己也会被反一次，变回浅色。
            "html{background:#fff !important;"
                    + "filter:invert(1) hue-rotate(180deg) !important}" +
                    "img,video,picture,canvas,iframe,embed,object," +
                    "[style*=\"background-image\"]{filter:invert(1) hue-rotate(180deg) !important}";

    static final String CSS_JS =
            "(function(){" +
                    "if(window.__mica_night)return;window.__mica_night=1;" +
                    "var ID='__mica_night_css';" +
                    "var CSS=" + jsString(INVERT_CSS) + ";" +
                    // 亮度判断要往上找不透明的背景：很多页面 body 背景是透明的
                    // （rgba(0,0,0,0)），不能当成纯黑，否则白底页面会被当成深色站跳过。
                    "function lum(){" +
                    "try{var el=document.body||document.documentElement;" +
                    "while(el){var c=getComputedStyle(el).backgroundColor||'';" +
                    "var m=c.match(/rgba?\\((\\d+),\\s*(\\d+),\\s*(\\d+)(?:,\\s*([0-9.]+))?/);" +
                    "if(m){var a=(m[4]===undefined)?1:parseFloat(m[4]);" +
                    "if(a>0.05)return (0.2126*(+m[1])+0.7152*(+m[2])+0.0722*(+m[3]))/255;}" +
                    "el=el.parentElement;}}catch(e){}" +
                    "return 1;}" +
                    "function apply(){" +
                    "try{if(document.getElementById(ID))return;" +
                    // 本来就是深色底的站点不动它，否则深色站会被反成浅色
                    "if(lum()<0.45)return;" +
                    "var s=document.createElement('style');s.id=ID;s.textContent=CSS;" +
                    "(document.head||document.documentElement).appendChild(s);}catch(e){}}" +
                    "apply();" +
                    "document.addEventListener('DOMContentLoaded',apply);" +
                    "window.addEventListener('load',apply);" +
                    "})();";

    /** 生成 JS 字符串字面量（转义引号与换行）。 */
    static String jsString(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                default:
                    sb.append(ch);
            }
        }
        return sb.append('"').toString();
    }

    /** 定时区间的可读描述，例如「22:00 - 07:00」。 */
    public static String scheduleLabel(Context c) {
        return String.format(java.util.Locale.CHINA, "%02d:00 - %02d:00",
                Prefs.nightStartHour(c), Prefs.nightEndHour(c));
    }
}
