package com.mica.browser.plugin;

import android.app.Activity;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import com.mica.browser.MainActivity;
import com.mica.browser.app.Logs;
import com.mica.browser.data.Prefs;
import com.mica.browser.devtools.DevLog;
import com.mica.browser.devtools.DevTools;

import org.json.JSONObject;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * 注入到页面里的原生桥：window.Mica。
 *
 * <p>插件脚本和开发者控制台都用它：打日志、弹提示、读写插件配置、回传元素选取结果。
 * 注意这些方法都在 WebView 的 JS 线程被调用，不能直接碰 UI，统一 post 回主线程。</p>
 *
 * <h3>权限</h3>
 * <p>{@code store / load} 必须带插件专属 token：token 由 {@link #tokenFor} 在主线程签发，
 * 只写进插件自己的闭包里；这是 bearer capability，不是 frame 身份认证。
 * 页面桥不暴露顶层 URL/标题：addJavascriptInterface 无法区分调用 frame。
 * 插件门面直接从自己的 document 读取元数据，日志归属绑定的 WebView。</p>
 */
public final class PluginBridge {

    private static final String TAG = "PluginBridge";
    // Storage keys are versioned by PluginStorageKey; ambiguous legacy values are not migrated.

    /** WebView → 桥，供注入侧签发 token（同一标签页共用一个桥）。 */
    private static final Map<WebView, PluginBridge> REGISTRY = new WeakHashMap<>();

    private final Activity activity;
    private final PluginDocumentTokens tokens = new PluginDocumentTokens();
    private java.lang.ref.WeakReference<WebView> owner = new java.lang.ref.WeakReference<>(null);
    private volatile String pageUrl = "";

    public PluginBridge(Activity a) {
        this.activity = a;
    }

    /** 把自己登记到自己所属的 WebView 上。 */
    public void attach(WebView w) {
        if (w == null) return;
        WebView previous = owner.get();
        tokens.revoke();
        pageUrl = "";
        owner = new java.lang.ref.WeakReference<>(w);
        synchronized (REGISTRY) {
            if (previous != null && REGISTRY.get(previous) == this) REGISTRY.remove(previous);
            PluginBridge replaced = REGISTRY.put(w, this);
            if (replaced != null && replaced != this) replaced.tokens.revoke();
        }
    }

    public static PluginBridge of(WebView w) {
        if (w == null) return null;
        synchronized (REGISTRY) {
            return REGISTRY.get(w);
        }
    }

    /** 同一导航内复用，下一次主文档 onPageStarted 时撤销（包括同 URL reload）。 */
    public String tokenFor(String pluginId) {
        return tokens.issue(pluginId);
    }

    long document(String url) {
        return tokens.document(url);
    }

    String tokenFor(String pluginId, long document) {
        return tokens.issue(pluginId, document);
    }

    /** Main-thread main-document navigation boundary; never called for subframe/history updates. */
    public static void navigated(WebView web, String url) {
        PluginBridge bridge = of(web);
        if (bridge != null) {
            bridge.tokens.begin(url);
            bridge.pageUrl = url == null ? "" : url;
        }
    }

    /** Renderer loss must not leave usable capabilities on a retained bridge reference. */
    public static void revoke(WebView web) {
        PluginBridge bridge = of(web);
        if (bridge != null) {
            bridge.tokens.revoke();
            bridge.pageUrl = "";
        }
    }

    private MainActivity act() {
        return activity instanceof MainActivity ? (MainActivity) activity : null;
    }

    @JavascriptInterface
    public void log(String level, String msg) {
        DevLog.add(owner.get(), level, msg);
    }

    @JavascriptInterface
    public void toast(final String msg) {
        final MainActivity a = act();
        if (a == null || msg == null) return;
        a.runOnUiThread(() -> a.toast(msg));
    }

    @JavascriptInterface
    public String url() {
        // addJavascriptInterface is visible to every frame; do not expose top-level metadata.
        return "";
    }

    @JavascriptInterface
    public String title() {
        return "";
    }

    /**
     * 当前页面命中的广告位隐藏 CSS。
     *
     * <p>由 {@link com.mica.browser.web.AdBlocker} 的 document-start 脚本调用，
     * 只读 {@link DevTools} 的主线程缓存，不碰 WebView。</p>
     */
    @JavascriptInterface
    public String hideCss() {
        if (!Prefs.adblock(activity)) return "";
        return com.mica.browser.web.AdBlocker.hideCss(pageUrl);
    }

    /**
     * 插件私有配置写入（需要 token）。
     *
     * @param token {@link #tokenFor} 签发的 token；伪造或缺失一律忽略
     */
    @JavascriptInterface
    public void storeFor(String token, String key, String value) {
        if (key == null) return;
        tokens.use(token, null, pid -> {
            if (requireStore(pid, "store")) {
                Prefs.setStr(activity, PluginStorageKey.encode(pid, key), value == null ? "" : value);
            }
            return null;
        });
    }

    @JavascriptInterface
    public String loadFor(String token, String key) {
        if (key == null) return "";
        return tokens.use(token, "", pid -> requireStore(pid, "load")
                ? Prefs.getStr(activity, PluginStorageKey.encode(pid, key), "") : "");
    }

    /**
     * 旧版 {@code Mica.store(key, value)}。
     *
     * <p>保留只是为了不抛「Method not found」让页面脚本困惑：没有 token 就无法确定
     * 是哪个插件在写，一律忽略并留一条 warning。插件里的 {@code Mica.store(k, v)}
     * 由注入时的门面转成 {@link #storeFor}，源码不用改。</p>
     */
    @JavascriptInterface
    public void store(String key, String value) {
        Log.w(TAG, "忽略旧版 Mica.store(" + key + ")：需要插件 token");
    }

    @JavascriptInterface
    public String load(String key) {
        Log.w(TAG, "忽略旧版 Mica.load(" + key + ")：需要插件 token");
        return "";
    }

    /**
     * 校验已解析的插件是否仍启用且有 store 权限（由 tokens.use 持有导航锁）。
     *
     * <p>无效 token 在进入此方法前静默拒绝；权限失败只记录日志，不向页面抛错。</p>
     */
    private boolean requireStore(String pid, String op) {
        try {
            Plugin p = PluginStore.find(activity, pid);
            if (p != null && p.enabled && p.manifest.has(PluginPermissions.STORE)) return true;
            Logs.w("plugin", "插件 " + pid + " 调用了未声明的权限 store（" + op + "）");
        } catch (Throwable t) {
            Logs.e("plugin", "校验插件权限失败 " + pid, t);
        }
        return false;
    }

    /** 开发者模式的元素选取结果。 */
    @JavascriptInterface
    public void picked(String json) {
        DevTools.onElementPicked(json);
    }

    /** 页面里自己收集的信息（如性能指标）回传。 */
    @JavascriptInterface
    public void report(String tag, String json) {
        JSONObject o;
        try {
            o = new JSONObject(json == null ? "{}" : json);
        } catch (Throwable t) {
            o = new JSONObject();
        }
        DevTools.onReport(tag, o);
    }
}
