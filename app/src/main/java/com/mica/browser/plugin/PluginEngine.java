package com.mica.browser.plugin;

import com.mica.browser.app.Logs;
import android.content.Context;
import android.util.Log;
import android.webkit.WebView;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import android.os.Handler;
import android.os.Looper;

/**
 * 插件注入引擎。
 *
 * <p>Android WebView 不支持 Chrome 商店那种扩展，所以这里用「清单 + JS/CSS 注入」
 * 实现同样的效果：每个页面在 onPageStarted / onPageFinished 时，把命中的插件的
 * CSS 与 JS 注入进去。JS 里可以用 window.Mica（见 {@link PluginBridge}）回调原生。</p>
 */
public final class PluginEngine {

    private static final String TAG = "PluginEngine";
    private static final ThreadPoolExecutor WORKER = new ThreadPoolExecutor(1, 1, 0,
            TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(128),
            com.mica.browser.app.AppExecutors.factory("plugin-snapshot"),
            new ThreadPoolExecutor.AbortPolicy());
    private static volatile PluginSnapshotPipeline<PluginSnapshot> pipeline;

    private PluginEngine() {}

    private static synchronized PluginSnapshotPipeline<PluginSnapshot> pipeline(Context c) {
        if (pipeline == null) {
            Context app = c.getApplicationContext();
            if (app == null) throw new IllegalStateException("Application context unavailable");
            Handler main = new Handler(Looper.getMainLooper());
            pipeline = new PluginSnapshotPipeline<>(WORKER, task -> {
                if (!main.post(task)) throw new java.util.concurrent.RejectedExecutionException("Main looper rejected plugin delivery");
            }, () -> { try { PluginStore.seedBuiltinsChecked(app); } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); } }, () -> PluginSnapshot.load(app),
                    failure -> Logs.w("plugin", "Plugin snapshot rejected (fail closed)", failure));
        }
        return pipeline;
    }

    /** Schedules seeding on the same serial worker that gates every injection. */
    public static void seedBuiltins(Context c) {
        pipeline(c).request(ignored -> { });
    }

    public static void clearCache() {
        PluginSnapshotPipeline<PluginSnapshot> current = pipeline;
        if (current != null) current.invalidate();
    }

    public static void onPageStarted(Context c, WebView w, String url) {
        inject(c, w, url, true);
    }

    public static void onPageFinished(Context c, WebView w, String url) {
        inject(c, w, url, false);
    }

    /** 当前地址命中的、已启用的插件数量（面板上显示用）。 */
    public static int activeCount(Context c, String url) {
        int count = 0;
        try {
            // PluginsSheet is still a synchronous caller; preserve its exact count semantics.
            for (Plugin plugin : PluginStore.list(c)) {
                if (plugin.enabled && plugin.manifest.matches(url)) count++;
            }
        } catch (Throwable failure) {
            Logs.d("plugin", "统计匹配插件数失败", failure);
        }
        return count;
    }

    private static void inject(Context c, WebView w, String url, boolean atStart) {
        if (w == null || url == null) return;
        if (!url.startsWith("http://") && !url.startsWith("https://")) return;
        PluginBridge bridge = PluginBridge.of(w);
        long document = bridge == null ? -1 : bridge.document(url);
        if (document < 0) return;
        WeakReference<WebView> target = new WeakReference<>(w);
        WeakReference<PluginBridge> expectedBridge = new WeakReference<>(bridge);
        PluginSnapshotPipeline<PluginSnapshot> source = pipeline(c);
        // Neither worker task nor delivery closure owns an Activity, WebView or bridge.
        source.request(snapshot -> deliver(source, target, expectedBridge, url, document, atStart, snapshot));
    }

    private static void deliver(PluginSnapshotPipeline<PluginSnapshot> source,
            WeakReference<WebView> target, WeakReference<PluginBridge> expectedBridge,
            String url, long document, boolean atStart, PluginSnapshot snapshot) {
        WebView w = target.get();
        if (w == null || !source.isCurrent(snapshot)) return;
        PluginBridge bridge = PluginBridge.of(w);
        if (bridge == null || bridge != expectedBridge.get()
                || bridge.document(url) != document || !url.equals(w.getUrl())) return;
        try {
            StringBuilder css = new StringBuilder();
            StringBuilder js = new StringBuilder();
            for (PluginSnapshot.Entry p : snapshot.entries) {
                if (!p.matches(url) || p.atStart != atStart) continue;
                if (!p.css.isEmpty()) css.append(p.css).append('\n');
                String code = p.code;
                if (!code.isEmpty()) {
                    if (!source.isCurrent(snapshot)) return;
                    String token = bridge.tokenFor(p.id, document);
                    if (token.isEmpty()) return;
                    code = p.shim.replace(")(window.Mica," + JSONObject.quote(PluginSnapshot.TOKEN) + ",",
                            ")(window.Mica," + JSONObject.quote(token) + ",") + code;
                    js.append("(function(){if(window.__mica_plg_").append(safeVar(p.id))
                            .append(")return;window.__mica_plg_").append(safeVar(p.id))
                            .append("=1;try{\n").append(code).append("\n}catch(e){"
                                    + "try{Mica.log('error','插件[")
                            .append(escapeJs(p.name))
                            .append("]出错: '+(e&&e.message?e.message:e));}catch(_){}}})();\n");
                }
            }
            if (css.length() == 0 && js.length() == 0) return;
            StringBuilder body = new StringBuilder();
            if (css.length() > 0) {
                body.append("(function(){var d=document;var s=d.getElementById('mica-plg-css');")
                        .append("if(!s){s=d.createElement('style');s.id='mica-plg-css';")
                        .append("(d.head||d.documentElement).appendChild(s);}")
                        .append("s.textContent+=").append(JSONObject.quote(css.toString())).append(";})();");
            }
            body.append(js);
            if (!source.isCurrent(snapshot) || PluginBridge.of(w) != bridge
                    || bridge.document(url) != document || !url.equals(w.getUrl())) return;
            // evaluateJavascript is asynchronous: URL is best effort only, not a same-URL
            // document/frame identity proof. Native generations reject late worker results.
            String guard = "if(String(location.href)!==" + JSONObject.quote(url) + ")return;";
            String script = atStart
                    ? "(function(){var n=0;function g(){try{" + guard + "if(document.documentElement){"
                    + body + "return;}}catch(e){}if(++n<200)setTimeout(g,10);}g();})();"
                    : "(function(){try{" + guard + body + "}catch(e){}})();";
            // Last native gate; concurrent invalidation after this check cannot retract an
            // evaluate already submitted to the renderer. Never lock across token/evaluate.
            if (!source.isCurrent(snapshot)) return;
            w.evaluateJavascript(script, null);
        } catch (Throwable t) {
            Log.w(TAG, "注入失败：" + t);
        }
    }


    /**
     * 插件专属的 {@code Mica} 门面。
     *
     * <p>把真正的 {@code window.Mica} 收进闭包，只暴露清单里声明过的能力；{@code store /
     * load} 额外带上本插件专属 token。插件源码写法不变（还是 {@code Mica.store(k, v)}），
     * 但页面上那个全局 {@code window.Mica} 因为没有 token，既写不进也读不到任何插件数据。</p>
     */
    static String apiShim(PluginManifest m, String token) {
        boolean store = m.has(PluginPermissions.STORE);
        boolean toast = m.has(PluginPermissions.TOAST);
        boolean log = m.has(PluginPermissions.LOG);
        String pid = JSONObject.quote(m.id == null ? "" : m.id);
        StringBuilder sb = new StringBuilder(512);
        sb.append("var Mica=(function(n,t,pid){var a={")
                .append("url:function(){try{return String(location.href);}catch(e){return '';}},")
                .append("title:function(){try{return String(document.title);}catch(e){return '';}},")
                .append("hideCss:function(){try{return n.hideCss();}catch(e){return '';}},");
        // log
        if (log) {
            sb.append("log:function(l,v){try{n.log(l,v);}catch(e){}},");
        } else {
            sb.append("log:").append(deny(pid, PluginPermissions.LOG)).append(',');
        }
        // toast
        if (toast) {
            sb.append("toast:function(v){try{n.toast(v);}catch(e){}},");
        } else {
            sb.append("toast:").append(deny(pid, PluginPermissions.TOAST)).append(',');
        }
        // store / load：要带 token，且必须是本插件自己的 token
        if (store) {
            sb.append("store:function(k,v){try{n.storeFor(t,k,v);}catch(e){}},")
                    .append("load:function(k){try{return n.loadFor(t,k);}catch(e){return '';}}");
        } else {
            sb.append("store:").append(deny(pid, PluginPermissions.STORE)).append(',')
                    .append("load:function(){try{console.warn(")
                    .append(JSONObject.quote("插件 " + (m.id == null ? "" : m.id)
                            + " 未声明 permissions: [\"store\"]，读取被忽略"));
            sb.append(");}catch(e){}return '';}");
        }
        sb.append("};return a;})(window.Mica,")
                .append(JSONObject.quote(token == null ? "" : token))
                .append(',').append(pid).append(");\n");
        return sb.toString();
    }

    /** 无权限时的空实现：只打一条 warning，不抛错（抛错会让整个插件挂掉）。 */
    private static String deny(String pid, String perm) {
        return "function(){try{console.warn("
                + JSONObject.quote("插件 " + pid.replace("\"", "")
                + " 未声明 permissions: [\"" + perm + "\"]，调用被忽略")
                + ");}catch(e){}}";
    }

    /** 油猴脚本的 GM_* 兼容垫片（用 localStorage / Mica 桥实现常用几个）。 */    static String gmShim(PluginManifest m) {
        return "(function(){if(!window.__mica_gm){window.__mica_gm=1;var P='__mica_gm_';"
                + "window.unsafeWindow=window;"
                + "window.GM_addStyle=function(css){var d=document,s=d.createElement('style');"
                + "s.textContent=css;(d.head||d.documentElement).appendChild(s);return s;};"
                + "window.GM_setValue=function(k,v){try{localStorage.setItem(P+k,JSON.stringify(v));}catch(e){}};"
                + "window.GM_getValue=function(k,d){try{var s=localStorage.getItem(P+k);"
                + "return s==null?d:JSON.parse(s);}catch(e){return d;}};"
                + "window.GM_deleteValue=function(k){try{localStorage.removeItem(P+k);}catch(e){}};"
                + "window.GM_listValues=function(){var o=[];try{for(var i=0;i<localStorage.length;i++){"
                + "var k=localStorage.key(i);if(k&&k.indexOf(P)===0)o.push(k.slice(P.length));}}catch(e){}return o;};"
                + "window.GM_log=function(){try{Mica.log('log',Array.prototype.slice.call(arguments).join(' '));}catch(e){}};"
                + "window.GM_notification=function(t,o){try{Mica.toast(typeof t==='string'?t:((o&&o.text)||''));}catch(e){}};"
                + "window.GM_openInTab=function(u){try{window.open(u,'_blank');}catch(e){}};"
                + "window.GM_xmlhttpRequest=function(o){try{var init={method:o.method||'GET',headers:o.headers||{}};"
                + "if(o.data)init.body=o.data;"
                + "fetch(o.url,init).then(function(r){return r.text().then(function(t){"
                + "return {status:r.status,responseText:t,response:t,finalUrl:r.url};});})"
                + ".then(function(r){try{o.onload&&o.onload(r);}catch(e){}})"
                + ".catch(function(e){try{o.onerror&&o.onerror(e);}catch(_){}});}catch(e){"
                + "try{o.onerror&&o.onerror(e);}catch(_){}}};"
                + "window.GM_info={script:{name:" + JSONObject.quote(m.name)
                + ",version:" + JSONObject.quote(m.version) + "},scriptHandler:'Mica',version:'1.0'};"
                + "}})();";
    }

    private static String safeVar(String id) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < id.length(); i++) {
            char ch = id.charAt(i);
            sb.append(Character.isLetterOrDigit(ch) ? ch : '_');
        }
        return sb.toString();
    }

    private static String escapeJs(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ");
    }
}
