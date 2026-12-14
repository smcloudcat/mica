package com.mica.browser.browser;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.graphics.Bitmap;
import android.webkit.WebView;

/** 单个标签页。 */
public class BrowserTab {

    public long id;
    public WebView web;
    public String url = "";
    public String title = "";
    public boolean incognito;
    public boolean isHome = true;
    /** 主文档加载失败（用于错误页占位，导航开始时清除）。 */
    public boolean error;
    public int errorCode;
    public String errorDesc = "";
    public String errorUrl = "";
    public int progress;
    public Bitmap favicon;
    /** 当前页开着阅读模式（页面内覆盖层）；换页/刷新时置 false。 */
    public boolean reading;
    /** Reader callbacks from an older document or toggle must not change this tab. */
    public long readerGeneration;
    /** 本页被拦下的混合内容条数（https 页面里的 http 子资源）。换页时归零。 */
    public int mixedBlocked;

    public BrowserTab(long id, boolean incognito) {
        this.id = id;
        this.incognito = incognito;
    }

    public String displayTitle() {
        if (error) return I18n.s(R.string.p34_module_page_failed);
        if (title != null && !title.trim().isEmpty()) return title;
        if (isHome) return I18n.s(R.string.p34_module_new_tab);
        return url == null ? "" : url;
    }

    public boolean canGoBack() {
        return web != null && web.canGoBack();
    }

    public boolean canGoForward() {
        return web != null && web.canGoForward();
    }
}
