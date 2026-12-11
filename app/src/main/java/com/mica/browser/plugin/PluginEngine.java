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
            PluginBridge bridge = PluginBridge.of(w);
            long document = bridge == null ? -1 : bridge.document(url);
            // A late finish for a different URL must not mint capabilities for this document.
            if (document < 0) return;
            StringBuilder css = new StringBuilder();
            StringBuilder js = new StringBuilder();
            for (Plugin p : all) {
                if (!p.enabled || !p.manifest.matches(url)) continue;
                if (p.manifest.runsAtStart() != atStart) continue;
                String shim = p.manifest.userscript ? gmShim(p.manifest) : "";
                String style = read(p, p.manifest.css);
                if (!style.isEmpty()) css.append(style).append('\n');
                String code = read(p, p.manifest.js);
                if (p.builtin() && "builtin-video-speed".equals(p.id())) {
                    // 旧安装保留原脚本；只替换内置倍速提示的已知字面量，保留其余用户改动。
                    String speed = JSONObject.quote(com.mica.browser.i18n.I18n.s(
                            com.mica.browser.R.string.p34_module_speed_prefix));
                    code = code.replace("'倍速 '", speed).replace("'Speed '", speed);
                }
                if (!code.isEmpty()) {
                    String token = bridge.tokenFor(p.id(), document);
                    if (token.isEmpty()) return;
                    code = apiShim(p.manifest, token) + shim + code;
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

            if (bridge.document(url) != document) return;
            // evaluateJavascript is asynchronous: do not deliberately run in another URL.
            // This is only a best-effort guard, not proof of same-URL document/frame identity.
            String guard = "if(String(location.href)!==" + JSONObject.quote(url) + ")return;";
            String script = atStart
                    // 文档刚开始时 documentElement 可能还没建好，轮询等一下（最多 2s）
                    ? "(function(){var n=0;function g(){try{" + guard + "if(document.documentElement){"
                    + body + "return;}}catch(e){}if(++n<200)setTimeout(g,10);}g();})();"
                    : "(function(){try{" + guard + body + "}catch(e){}})();";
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

    /** 油猴脚本的 GM_* 兼容垫片（用 localStorage / Mica 桥实现常用几个）。 */    private static String gmShim(PluginManifest m) {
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

    private static String read(Plugin plugin, String reference) {
        try {
            // Revalidate before every cache lookup, including existing installations and symlinks.
            File file = PluginResource.resolve(plugin.dir, reference);
            if (file == null) return "";
            String key = plugin.dir.getCanonicalPath() + "|" + file.getCanonicalPath()
                    + "|" + file.lastModified() + "|" + file.length();
            synchronized (cache) {
                String value = cache.get(key);
                if (value != null) return value;
            }
            String text = PluginResource.read(plugin.dir, reference);
            synchronized (cache) {
                cache.put(key, text);
            }
            return text;
        } catch (java.io.IOException e) {
            Logs.w("plugin", "Rejected plugin resource", e);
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
