package com.mica.browser.plugin;

import com.mica.browser.app.Logs;
import android.content.Context;
import android.util.Log;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 插件注入引擎。
 *
 * <p>Android WebView 不支持 Chrome 商店那种扩展，所以这里用「清单 + JS/CSS 注入」
 * 实现同样的效果：每个页面在 onPageStarted / onPageFinished 时，把命中的插件的
 * CSS 与 JS 注入进去。JS 里可以用 window.Mica（见 {@link PluginBridge}）回调原生。</p>
 */
public final class PluginEngine {

    private static final String TAG = "PluginEngine";
    /** 文件内容缓存：key = 路径 + 修改时间。 */
    private static final Map<String, String> cache = new HashMap<>();

    private PluginEngine() {}

    public static void clearCache() {
        synchronized (cache) {
            cache.clear();
        }
    }

    public static void onPageStarted(Context c, WebView w, String url) {
        inject(c, w, url, true);
    }

    public static void onPageFinished(Context c, WebView w, String url) {
        inject(c, w, url, false);
    }

    /** 当前地址命中的、已启用的插件数量（面板上显示用）。 */
    public static int activeCount(Context c, String url) {
        int n = 0;
        try {
            for (Plugin p : PluginStore.list(c)) {
                if (p.enabled && p.manifest.matches(url)) n++;
            }
        } catch (Throwable e) {
            Logs.d("plugin", "统计匹配插件数失败", e);
        }
        return n;
    }

    private static void inject(Context c, WebView w, String url, boolean atStart) {
        if (w == null || url == null) return;
        if (!url.startsWith("http://") && !url.startsWith("https://")) return;
        try {
            List<Plugin> all = PluginStore.list(c);
            if (all.isEmpty()) return;
            StringBuilder css = new StringBuilder();
            StringBuilder js = new StringBuilder();
            for (Plugin p : all) {
                if (!p.enabled || !p.manifest.matches(url)) continue;
                if (p.manifest.runsAtStart() != atStart) continue;
                String shim = p.manifest.userscript ? gmShim(p.manifest) : "";
                String style = read(p.cssFile());
                if (!style.isEmpty()) css.append(style).append('\n');
                String code = read(p.jsFile());
                if (!code.isEmpty()) {
                    code = shim + code;
                    // 同一个文档里只跑一次，避免重复挂载
                    js.append("(function(){if(window.__mica_plg_").append(safeVar(p.id()))
                            .append(")return;window.__mica_plg_").append(safeVar(p.id()))
                            .append("=1;try{\n").append(code).append("\n}catch(e){"
                                    + "try{Mica.log('error','插件[")
                            .append(escapeJs(p.manifest.name))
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

            String script = atStart
                    // 文档刚开始时 documentElement 可能还没建好，轮询等一下（最多 2s）
                    ? "(function(){var n=0;function g(){try{if(document.documentElement){"
                    + body + "return;}}catch(e){}if(++n<200)setTimeout(g,10);}g();})();"
                    : "(function(){try{" + body + "}catch(e){}})();";
            w.evaluateJavascript(script, null);
        } catch (Throwable t) {
            Log.w(TAG, "注入失败：" + t);
        }
    }


    /** 油猴脚本的 GM_* 兼容垫片（用 localStorage / Mica 桥实现常用几个）。 */
    private static String gmShim(PluginManifest m) {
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

    private static String read(File f) {
        if (f == null || !f.exists() || !f.isFile()) return "";
        String key = f.getAbsolutePath() + "|" + f.lastModified() + "|" + f.length();
        synchronized (cache) {
            String v = cache.get(key);
            if (v != null) return v;
        }
        try {
            String s = PluginStore.readText(f);
            synchronized (cache) {
                cache.put(key, s);
            }
            return s;
        } catch (Throwable t) {
            return "";
        }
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
