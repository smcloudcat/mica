package com.mica.browser.browser;

import android.app.Activity;
import android.view.ViewGroup;

import com.mica.browser.web.BrowserFactory;
import com.mica.browser.web.BrowserHost;

/**
 * 页面导航：打开地址、前进后退、回首页、重载。
 *
 * <p>原先这些方法既改 {@link BrowserTab} 状态，又直接操作首页/错误页显隐与地址栏，
 * 现在把「文档换了」这件事收敛成一个 {@link Host#onDocumentOpened} 回调。
 */
public final class Navigator {

    public interface Host {
        BrowserTab current();

        void newTab(boolean incognito);

        ViewGroup contentHost();

        /** 新文档开始加载：收起首页与错误页、刷新地址栏。 */
        void onDocumentOpened(BrowserTab tab);

        /** 回到首页：恢复首页视图并刷新工具栏。 */
        void onHomeShown();
    }

    private final Activity activity;
    private final BrowserHost browserHost;
    private final Host host;

    public Navigator(Activity activity, BrowserHost browserHost, Host host) {
        this.activity = activity;
        this.browserHost = browserHost;
        this.host = host;
    }

    public void load(String url) {
        // 首页伪地址（mica://home 等）不能交给 WebView，否则会变成「地址不太对」
        if (url == null || url.isEmpty()
                || url.startsWith("mica://") || url.equals("about:home")) {
            showHome();
            return;
        }
        BrowserTab tab = host.current();
        if (tab == null) {
            host.newTab(false);
            tab = host.current();
            if (tab == null) return;
        }
        if (tab.web == null) tab.web = BrowserFactory.create(activity, tab, browserHost);
        if (tab.web.getParent() == null) host.contentHost().addView(tab.web);
        tab.isHome = false;
        tab.error = false;
        tab.url = url;
        tab.web.loadUrl(url);
        host.onDocumentOpened(tab);
    }

    public void loadInNewTab(String url) {
        host.newTab(false);
        load(url);
    }

    public void reload() {
        BrowserTab t = host.current();
        if (t == null) return;
        if (t.isHome) {
            // 首页没有可刷新的文档，只刷新状态（代理 / DNS 摘要）
            host.onHomeShown();
            return;
        }
        if (t.web != null) t.web.reload();
    }

    public void goBack() {
        BrowserTab t = host.current();
        if (t == null) return;
        if (t.web != null && t.web.canGoBack()) {
            t.web.goBack();
        } else if (!t.isHome) {
            showHome();
        }
    }

    public void goForward() {
        BrowserTab t = host.current();
        if (t != null && t.web != null && t.web.canGoForward()) t.web.goForward();
    }

    public void showHome() {
        BrowserTab t = host.current();
        if (t != null) {
            t.isHome = true;
            t.error = false;
            if (t.web != null) t.web.loadUrl("about:blank");
            t.title = "";
            t.url = "";
        }
        host.onHomeShown();
    }
}
