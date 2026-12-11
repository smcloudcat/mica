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

    /** 页面里遇到非 http(s) 链接（intent: / tel: / market: …）时转交系统。 */
    public void openExternal(String url) {
        try {
            Intent i = url.startsWith("intent:")
                    ? Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                    : new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            activity.startActivity(i);
        } catch (Exception e) {
            host.toast(I18n.s(R.string.p34_module_link_failed));
        }
    }
}
