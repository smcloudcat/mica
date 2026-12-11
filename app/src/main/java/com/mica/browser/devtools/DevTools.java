package com.mica.browser.devtools;

import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

import com.mica.browser.app.Logs;

import org.json.JSONObject;

/**
 * 开发者模式的页面侧能力：console 抓取、元素选取、布局边框、任意 JS 求值。
 */
public final class DevTools {

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 当前正在看的标签页 WebView（由 MainActivity 维护）。 */
    private static WebView current;

    /**
     * 当前页面的 URL / 标题缓存。
     * WebView.getUrl()/getTitle() 只能在主线程调用，而 @JavascriptInterface 方法是
     * 在 JavaBridge 线程被调用的，直接调会拿到 null。这里由主线程在页面回调里写好，
     * 桥接方法只读缓存。
     */
    private static volatile String curUrl = "";
    private static volatile String curTitle = "";
    private static String pickedJson;
    private static JSONObject lastReport;
    private static String lastReportTag;
    private static Runnable pickListener;
    private static Runnable reportListener;

    private DevTools() {}

    public static void setCurrent(WebView w) {
        current = w;
    }

    /** Release only the page owned by the caller; an old Activity cannot clear a new one. */
    public static void release(WebView expected) {
        if (expected == null || current != expected) return;
        current = null;
        curUrl = "";
        curTitle = "";
        pickedJson = null;
        lastReport = null;
        lastReportTag = null;
        pickListener = null;
        reportListener = null;
    }

    public static WebView currentWeb() {
        return current;
    }

    /** 由主线程在 onPageStarted / onPageFinished / onReceivedTitle 里更新。 */
    public static void setMeta(String url, String title) {
        if (url != null) curUrl = url;
        if (title != null) curTitle = title;
    }

    /**
     * 带来源的更新：后台标签页迟到的回调不能覆盖当前页缓存，
     * 否则插件读到的 URL / 标题会串页。
     */
    public static void setMeta(WebView src, String url, String title) {
        if (src == null || src != current) return;
        setMeta(url, title);
    }

    public static String currentUrl() {
        return curUrl;
    }

    public static String currentTitle() {
        return curTitle;
    }

    public static void setPickListener(Runnable r) {
        pickListener = r;
    }

    public static void setReportListener(Runnable r) {
        reportListener = r;
    }

    public static String pickedJson() {
        return pickedJson;
    }

    public static JSONObject lastReport() {
        return lastReport;
    }

    public static String lastReportTag() {
        return lastReportTag;
    }

    public static void clearPicked() {
        pickedJson = null;
    }

    // ---------------------------------------------------------------- console

    /** 每个 WebView 只注册一次的 document-start 脚本句柄。 */
    private static final java.util.Map<WebView, androidx.webkit.ScriptHandler> START_SCRIPTS =
            new java.util.WeakHashMap<>();

    /**
     * 挂 console 钩子。优先用 document-start 脚本注入，这样页面一解析就能抓到日志；
     * 老 WebView 退回到 evaluateJavascript（会漏掉首屏期间打的日志）。
     */
    public static void installConsole(WebView w) {
        if (w == null) return;
        try {
            if (androidx.webkit.WebViewFeature.isFeatureSupported(
                    androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)) {
                if (!START_SCRIPTS.containsKey(w)) {
                    androidx.webkit.ScriptHandler h = androidx.webkit.WebViewCompat
                            .addDocumentStartJavaScript(w, HOOK,
                                    java.util.Collections.singleton("*"));
                    START_SCRIPTS.put(w, h);
                }
                // document-start 只对后续导航生效，当前已加载的页面再补一次
                w.evaluateJavascript(HOOK, null);
                return;
            }
        } catch (Throwable e) {
            Logs.w("devtools", "注册 document-start 脚本失败，改为加载后注入", e);
        }
        w.evaluateJavascript(HOOK, null);
    }

    private static final String HOOK =
            "(function(){if(window.__mica_console)return;window.__mica_console=1;" +
            "function fmt(a){try{if(a===null)return 'null';if(a===undefined)return 'undefined';" +
            "var t=typeof a;if(t==='string')return a;if(t==='number'||t==='boolean')return String(a);" +
            "if(a instanceof Error)return a.message+'\\n'+(a.stack||'');" +
            "return JSON.stringify(a);}catch(e){return String(a);}}" +
            "['log','info','warn','error','debug'].forEach(function(k){" +
            "var o=console[k]?console[k].bind(console):function(){};" +
            "console[k]=function(){try{var s=[];for(var i=0;i<arguments.length;i++)s.push(fmt(arguments[i]));" +
            "Mica.log(k==='debug'?'log':k,s.join(' '));}catch(e){}return o.apply(null,arguments);};});" +
            "window.addEventListener('error',function(e){try{Mica.log('error',(e.message||'Error')+' @'+(e.filename||'')+':'+(e.lineno||0));}catch(_){}});" +
            "window.addEventListener('unhandledrejection',function(e){try{Mica.log('error','未处理的 Promise 拒绝: '+fmt(e.reason));}catch(_){}});" +
            "})();";

    // ---------------------------------------------------------------- 求值

    public static void eval(WebView w, String js, android.webkit.ValueCallback<String> cb) {
        if (w == null) {
            if (cb != null) cb.onReceiveValue(null);
            return;
        }
        try {
            w.evaluateJavascript(js, cb);
        } catch (Throwable t) {
            if (cb != null) cb.onReceiveValue(null);
        }
    }

    // ---------------------------------------------------------------- 元素选取

    private static final String PICKER =
            "(function(){" +
            "if(window.__mica_pick){return;}" +
            "window.__mica_pick=1;" +
            "var box=document.createElement('div');" +
            "box.style.cssText='position:fixed;z-index:2147483647;pointer-events:none;" +
            "border:2px solid #4d7cff;background:rgba(77,124,255,.18);border-radius:2px;'+" +
            "'transition:all .04s linear;display:none';" +
            "(document.body||document.documentElement).appendChild(box);" +
            "var tip=document.createElement('div');" +
            "tip.style.cssText='position:fixed;z-index:2147483647;pointer-events:none;left:8px;bottom:8px;" +
            "background:#111a;color:#fff;font:12px/1.5 -apple-system,sans-serif;padding:6px 10px;" +
            "border-radius:8px;max-width:80vw;display:none';" +
            "(document.body||document.documentElement).appendChild(tip);" +
            "window.__mica_pick_stop=function(){" +
            "document.removeEventListener('mousemove',mv,true);document.removeEventListener('click',ck,true);" +
            "document.removeEventListener('touchmove',tm,true);" +
            "if(box.parentNode)box.parentNode.removeChild(box);" +
            "if(tip.parentNode)tip.parentNode.removeChild(tip);window.__mica_pick=0;};" +
            "function sel(el){var parts=[];while(el&&el.nodeType===1&&parts.length<6){" +
            "if(el.id){parts.unshift('#'+el.id);break;}" +
            "var p=el.nodeName.toLowerCase();var par=el.parentElement;" +
            "if(par){var i=1,s=el;while((s=s.previousElementSibling)){if(s.nodeName===el.nodeName)i++;}" +
            "p+=':nth-of-type('+i+')';}parts.unshift(p);el=par;}return parts.join(' > ');}" +
            "function hit(x,y){var el=document.elementFromPoint(x,y);" +
            "while(el&&el!==box&&el!==tip&&el.shadowRoot&&el.shadowRoot.elementFromPoint){var d=el.shadowRoot.elementFromPoint(x,y);if(!d||d===el)break;el=d;}return el;}" +
            "function paint(el){if(!el||el===box||el===tip)return;var r=el.getBoundingClientRect();" +
            "box.style.display='block';box.style.left=r.left+'px';box.style.top=r.top+'px';" +
            "box.style.width=r.width+'px';box.style.height=r.height+'px';" +
            "var cs=getComputedStyle(el);" +
            "tip.style.display='block';" +
            "tip.textContent=el.tagName.toLowerCase()+(el.id?'#'+el.id:'')+'  '+Math.round(r.width)+'x'+Math.round(r.height)+'  '+cs.display;}" +
            "function mv(e){var el=hit(e.clientX,e.clientY);paint(el);}" +
            "function tm(e){if(e.touches&&e.touches[0]){var el=hit(e.touches[0].clientX,e.touches[0].clientY);paint(el);}}" +
            "function ck(e){e.preventDefault();e.stopPropagation();" +
            "var el=hit(e.clientX,e.clientY);" +
            "if(el){var r=el.getBoundingClientRect();var cs=getComputedStyle(el);" +
            "var info={selector:sel(el),tag:el.tagName.toLowerCase(),id:el.id||'',cls:(el.className&&el.className.toString)?el.className.toString():''," +
            "w:Math.round(r.width),h:Math.round(r.height),x:Math.round(r.left),y:Math.round(r.top)," +
            "color:cs.color,fontSize:cs.fontSize,zIndex:cs.zIndex," +
            "text:(el.innerText||'').trim().slice(0,120)," +
            "html:(el.outerHTML||'').slice(0,400)};" +
            "try{Mica.picked(JSON.stringify(info));}catch(err){}" +
            "window.__mica_pick_def=info.selector;}" +
            "window.__mica_pick_stop();};" +
            "document.addEventListener('mousemove',mv,true);" +
            "document.addEventListener('touchmove',tm,true);" +
            "document.addEventListener('click',ck,true);" +
            "})();";

    public static void startPicker(WebView w) {
        if (w == null) return;
        clearPicked();
        w.evaluateJavascript(PICKER, null);
    }

    public static void stopPicker(WebView w) {
        if (w == null) return;
        w.evaluateJavascript("try{window.__mica_pick_stop&&window.__mica_pick_stop();}catch(e){}", null);
    }

    public static void onElementPicked(String json) {
        pickedJson = json;
        MAIN.post(() -> {
            Runnable r = pickListener;
            if (r != null) r.run();
        });
    }

    public static void onReport(String tag, JSONObject o) {
        lastReportTag = tag;
        lastReport = o;
        MAIN.post(() -> {
            Runnable r = reportListener;
            if (r != null) r.run();
        });
    }

    // ---------------------------------------------------------------- 布局边框

    public static void setLayoutBounds(WebView w, boolean on) {
        if (w == null) return;
        if (on) {
            w.evaluateJavascript("(function(){if(document.getElementById('mica-bounds'))return;" +
                    "var s=document.createElement('style');s.id='mica-bounds';" +
                    "s.textContent='*{outline:1px solid rgba(255,0,255,.5)!important;outline-offset:-1px!important}';" +
                    "(document.head||document.documentElement).appendChild(s);})();", null);
        } else {
            w.evaluateJavascript("(function(){var s=document.getElementById('mica-bounds');if(s)s.remove();})();", null);
        }
    }

    // ---------------------------------------------------------------- 源码 / 数据清理

    /** 取整页 HTML（回调里需要做一次 JSON 反转义）。 */
    public static final String HTML_JS =
            "(function(){try{return document.documentElement.outerHTML||'';}catch(e){return '';}})()";

    private static WebView noCacheWeb;

    /** 本次刷新忽略缓存，加载完成后自动恢复（见 restoreCache）。 */
    public static void reloadNoCache(WebView w) {
        if (w == null) return;
        noCacheWeb = w;
        try {
            w.getSettings().setCacheMode(android.webkit.WebSettings.LOAD_NO_CACHE);
        } catch (Throwable e) {
            Logs.w("devtools", "设置无缓存模式失败", e);
        }
        w.reload();
    }

    public static void restoreCache(WebView w) {
        if (w == null || w != noCacheWeb) return;
        noCacheWeb = null;
        try {
            w.getSettings().setCacheMode(android.webkit.WebSettings.LOAD_DEFAULT);
        } catch (Throwable e) {
            Logs.w("devtools", "恢复默认缓存模式失败", e);
        }
    }

    /** 清页面本地存储 + 全部 Cookie / WebStorage（会影响其它站点）。 */
    public static void clearSiteData(WebView w) {
        eval(w, "(function(){" +
                "try{localStorage.clear();sessionStorage.clear();}catch(e){}" +
                "try{if(window.indexedDB&&indexedDB.databases){indexedDB.databases().then(" +
                "function(ds){ds.forEach(function(d){indexedDB.deleteDatabase(d.name);});});}}catch(e){}" +
                "try{if(window.caches){caches.keys().then(function(ks){" +
                "ks.forEach(function(k){caches.delete(k);});});}}catch(e){}" +
                "})();", null);
        try {
            android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
            cm.removeAllCookies(null);
            cm.flush();
            android.webkit.WebStorage.getInstance().deleteAllData();
        } catch (Throwable e) {
            Logs.e("devtools", "清除 Cookie / WebStorage 失败", e);
        }
    }

    /** 清 HTTP 缓存（不动 Cookie）。 */
    public static void clearHttpCache(WebView w) {
        if (w == null) return;
        try {
            w.clearCache(true);
        } catch (Throwable e) {
            Logs.w("devtools", "清除 HTTP 缓存失败", e);
        }
    }

    // ---------------------------------------------------------------- 网络计时

    /** 抓页面里所有资源的时间线与发起者类型（Chrome 的 PerformanceResourceTiming）。 */
    public static final String PERF_JS =
            "(function(){try{var a=performance.getEntriesByType('resource'),o=[];"
                    + "for(var i=0;i<a.length;i++){var e=a[i];"
                    + "o.push({u:e.name,t:e.initiatorType||'',s:e.responseStatus||0,"
                    + "d:Math.round(e.duration||0),ts:e.transferSize||0,"
                    + "es:e.encodedBodySize||0,n:e.nextHopProtocol||''});}"
                    + "var nav=performance.getEntriesByType('navigation')[0];"
                    + "if(nav&&nav.name){o.push({u:nav.name,t:'document',s:nav.responseStatus||0,"
                    + "d:Math.round(nav.duration||0),ts:nav.transferSize||0,"
                    + "es:nav.encodedBodySize||0,n:nav.nextHopProtocol||''});}"
                    + "return JSON.stringify(o);}catch(e){return '[]';}})()";

    /** 页面加载完成后回填网络记录的状态码、类型、耗时与大小。 */
    public static void collectPerf(WebView w) {
        if (w == null) return;
        eval(w, PERF_JS, result -> {
            String json = unescape(result);
            if (json != null && json.length() > 2) DevLog.applyPerf(json);
        });
    }

    /** evaluateJavascript 回传的是 JSON 字面量，去掉外层引号与转义。 */
    public static String unescape(String result) {
        if (result == null) return null;
        String text = result;
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            try {
                text = new org.json.JSONArray("[" + text + "]").getString(0);
            } catch (Throwable e) {
                // 忽略：仅用于反转义 evaluateJavascript 的 JSON 包装，失败时保留原文
            }
        }
        return text;
    }

    /** 页面环境信息（一次性抓取，结果塞进 currentReport）。 */
    public static String INFO_JS =
            "(function(){var d=document,de=d.documentElement;" +
            "return JSON.stringify({url:location.href,title:d.title," +
            "vw:innerWidth,vh:innerHeight,dpr:devicePixelRatio," +
            "docW:de.scrollWidth,docH:de.scrollHeight," +
            "charset:d.characterSet,ua:navigator.userAgent," +
            "lang:navigator.language,online:navigator.onLine," +
            "cookies:(d.cookie||'').split('; ').filter(function(x){return !!x}).length," +
            "nodes:d.getElementsByTagName('*').length," +
            "imgs:d.images.length,scripts:d.scripts.length,styles:d.styleSheets.length," +
            "links:d.links.length,forms:d.forms.length,ready:d.readyState});})();";
}
