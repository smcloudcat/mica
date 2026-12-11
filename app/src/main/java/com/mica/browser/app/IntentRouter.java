package com.mica.browser.app;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;

/**
 * 外部 Intent 路由：冷启动 / 已有实例 / 页面里跳外部 scheme，三类入口原本都挤在
 * Activity 里，且各自带一套延迟加载的处理，容易改了一处漏另一处。
 */
public final class IntentRouter {

    /** 外部链接要等布局与标签恢复完成后再加载，否则会覆盖恢复出来的当前页。 */
    private static final long LOAD_DELAY_MS = 220;

    public interface Host {
        void openUrl(String url);

        void openUrlInNewTab(String url);

        void toast(String msg);

        /** 打开「检查更新」面板（通知点击进来时用）。 */
        void openUpdate();
    }

    private final Activity activity;
    private final Host host;

    public IntentRouter(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    /**
     * @param openInNewTab 冷启动时若已恢复旧标签，外部链接另开一页而不是覆盖用户原页面
     */
    public void handle(Intent intent, final boolean openInNewTab) {
        if (intent == null) return;
        // 更新通知点进来：直接弹更新面板，别把用户丢到首页
        if (intent.getBooleanExtra("open_update", false)) {
            intent.removeExtra("open_update");
            AppExecutors.mainDelayed(host::openUpdate, LOAD_DELAY_MS);
            return;
        }
        if (intent.getData() == null) return;
        final String url = intent.getData().toString();
        AppExecutors.mainDelayed(() -> {
            if (openInNewTab) host.openUrlInNewTab(url);
            else host.openUrl(url);
        }, LOAD_DELAY_MS);
    }

    static Intent sanitizedIntent(Intent parsed) {
        Uri data = parsed == null ? null : parsed.getData();
        if (data == null || !ExternalIntentPolicy.isAllowedExternalData(data.toString())) return null;
        // Never launch or clone the parsed intent: no component, selector, action,
        // package, categories, flags, ClipData or extras may cross this boundary.
        Intent safe = new Intent(Intent.ACTION_VIEW, data);
        safe.addCategory(Intent.CATEGORY_BROWSABLE);
        return safe;
    }

    static String safeFallback(Intent parsed) {
        return parsed == null ? null : ExternalIntentPolicy.safeFallback(
                parsed.getStringExtra("browser_fallback_url"));
    }

    /** Called only after BrowserFactory has verified a main-frame user gesture. */
    public void openExternal(String url) {
        if (!ExternalIntentPolicy.mayDispatch(url, true, true)) return;
        String fallback = null;
        try {
            Intent parsed;
            if ("intent".equals(ExternalIntentPolicy.scheme(url))) {
                parsed = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                fallback = safeFallback(parsed);
            } else {
                parsed = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            }
            Intent safe = sanitizedIntent(parsed);
            if (safe == null) {
                if (fallback != null) host.openUrl(fallback);
                return;
            }
            activity.startActivity(safe);
        } catch (Exception e) {
            if (fallback != null) host.openUrl(fallback);
            else host.toast(I18n.s(R.string.p34_module_link_failed));
        }
    }
}
