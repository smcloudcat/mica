package com.mica.browser.web;

import android.app.Activity;
import android.webkit.WebView;

import com.mica.browser.browser.BrowserTab;

/** 支持滚动回调的 WebView。 */
public class ScrollWebView extends WebView {

    private BrowserTab tab;
    private BrowserHost host;

    public ScrollWebView(Activity a, BrowserTab tab, BrowserHost host) {
        super(a);
        this.tab = tab;
        this.host = host;
    }

    public void bind(BrowserTab t, BrowserHost h) {
        this.tab = t;
        this.host = h;
    }

    @Override
    protected void onScrollChanged(int l, int t, int oldl, int oldt) {
        super.onScrollChanged(l, t, oldl, oldt);
        if (host != null && tab != null) host.onScroll(tab, t - oldt);
    }
}
