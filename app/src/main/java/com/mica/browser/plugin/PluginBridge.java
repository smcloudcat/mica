package com.mica.browser.plugin;

import android.app.Activity;
import android.webkit.JavascriptInterface;

import com.mica.browser.MainActivity;
import com.mica.browser.data.Prefs;
import com.mica.browser.devtools.DevLog;
import com.mica.browser.devtools.DevTools;

import org.json.JSONObject;

/**
 * 注入到页面里的原生桥：window.Mica。
 *
 * <p>插件脚本和开发者控制台都用它：打日志、弹提示、读写插件配置、回传元素选取结果。
 * 注意这些方法都在 WebView 的 JS 线程被调用，不能直接碰 UI，统一 post 回主线程。</p>
 */
public final class PluginBridge {

    private final Activity activity;

    public PluginBridge(Activity a) {
        this.activity = a;
    }

    private MainActivity act() {
        return activity instanceof MainActivity ? (MainActivity) activity : null;
    }

    @JavascriptInterface
    public void log(String level, String msg) {
        DevLog.add(DevTools.currentWeb(), level, msg);
    }

    @JavascriptInterface
    public void toast(final String msg) {
        final MainActivity a = act();
        if (a == null || msg == null) return;
        a.runOnUiThread(() -> a.toast(msg));
    }

    @JavascriptInterface
    public String url() {
        try {
            return DevTools.currentWeb() == null ? "" : DevTools.currentWeb().getUrl();
        } catch (Throwable t) {
            return "";
        }
    }

    @JavascriptInterface
    public String title() {
        try {
            return DevTools.currentWeb() == null ? "" : DevTools.currentWeb().getTitle();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 插件私有配置读写（按 key 存 SharedPreferences）。 */
    @JavascriptInterface
    public void store(String key, String value) {
        if (key == null) return;
        Prefs.setStr(activity, "plg_" + key, value == null ? "" : value);
    }

    @JavascriptInterface
    public String load(String key) {
        if (key == null) return "";
        return Prefs.getStr(activity, "plg_" + key, "");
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
