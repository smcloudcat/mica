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

import java.util.HashMap;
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
 * 只写进插件自己的闭包里，页面脚本既拿不到也猜不出。据此做到两件事 ——
 * 页面桥不暴露顶层 URL/标题：addJavascriptInterface 无法区分调用 frame。
 * 插件门面直接从自己的 document 读取元数据，日志归属绑定的 WebView。</p>
 */
public final class PluginBridge {

    private static final String TAG = "PluginBridge";
    /** 插件配置在 SharedPreferences 里的键前缀：plg_&lt;插件id&gt;_&lt;业务键&gt;。 */
    private static final String KEY_PREFIX = "plg_";

    /** WebView → 桥，供注入侧签发 token（同一标签页共用一个桥）。 */
    private static final Map<WebView, PluginBridge> REGISTRY = new WeakHashMap<>();

    private final Activity activity;
    /** token → 插件 id。 */
    private final Map<String, String> tokens = new HashMap<>();
    private final java.security.SecureRandom random = new java.security.SecureRandom();
    private java.lang.ref.WeakReference<WebView> owner = new java.lang.ref.WeakReference<>(null);
    private volatile String pageUrl = "";

    public PluginBridge(Activity a) {
        this.activity = a;
    }

    /** 把自己登记到自己所属的 WebView 上。 */
    public void attach(WebView w) {
        if (w == null) return;
        owner = new java.lang.ref.WeakReference<>(w);
        synchronized (REGISTRY) {
            REGISTRY.put(w, this);
        }
    }

    public static PluginBridge of(WebView w) {
        if (w == null) return null;
        synchronized (REGISTRY) {
            return REGISTRY.get(w);
        }
    }

    /**
     * 给某个插件签发访问存储的 token。
     *
     * <p>同一标签页里同一插件复用同一个 token，避免每次翻页都堆一串映射。</p>
     */
    public String tokenFor(String pluginId) {
        if (pluginId == null || pluginId.isEmpty()) return "";
        synchronized (tokens) {
            for (Map.Entry<String, String> e : tokens.entrySet()) {
                if (e.getValue().equals(pluginId)) return e.getKey();
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) sb.append(Integer.toHexString(random.nextInt(0x10000)));
            String t = sb.toString();
            tokens.put(t, pluginId);
            return t;
        }
    }

    private String pluginOf(String token) {
        if (token == null || token.isEmpty()) return null;
        synchronized (tokens) {
            return tokens.get(token);
        }
    }

    /** Main-thread navigation cache, private to this WebView (never exposed as metadata). */
    public static void navigated(WebView web, String url) {
        PluginBridge bridge = of(web);
        if (bridge != null) bridge.pageUrl = url == null ? "" : url;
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
        String pid = requireStore(token, "store");
        if (pid == null || key == null) return;
        Prefs.setStr(activity, KEY_PREFIX + pid + "_" + key, value == null ? "" : value);
    }

    @JavascriptInterface
    public String loadFor(String token, String key) {
        String pid = requireStore(token, "load");
        if (pid == null || key == null) return "";
        return Prefs.getStr(activity, KEY_PREFIX + pid + "_" + key, "");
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
     * 校验 token → 插件 → 是否有 store 权限。
     *
     * <p>失败时只写一条日志：页面脚本无权知道「这个 token 存在但权限不够」，
     * 静默失败比抛错更不容易被当成探测手段。</p>
     */
    private String requireStore(String token, String op) {
        String pid = pluginOf(token);
        if (pid == null) {
            Log.w(TAG, "拒绝 " + op + "：token 无效（可能来自页面脚本而非插件）");
            return null;
        }
        try {
            Plugin p = PluginStore.find(activity, pid);
            if (p != null && p.manifest.has(PluginPermissions.STORE)) return pid;
            Logs.w("plugin", "插件 " + pid + " 调用了未声明的权限 store（" + op + "）");
        } catch (Throwable t) {
            Logs.e("plugin", "校验插件权限失败 " + pid, t);
        }
        return null;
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
