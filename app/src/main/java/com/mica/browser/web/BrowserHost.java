package com.mica.browser.web;

import android.graphics.Bitmap;
import android.net.Uri;
import android.view.View;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;

import com.mica.browser.browser.BrowserTab;

/** 浏览器内核回调（由宿主 Activity 实现）。 */
public interface BrowserHost {

    void onPageStarted(BrowserTab tab, String url);

    void onPageFinished(BrowserTab tab, String url);

    /** 主文档加载失败（只报一次，成功导航会清掉）。 */
    void onPageError(BrowserTab tab, String url, int code, String desc);

    /**
     * 页面拦下的混合内容条数变了（https 页面里的 http 子资源）。
     *
     * <p>只在计数变化时回调一次，宿主拿它刷新地址栏的安全图标。</p>
     */
    void onMixedContent(BrowserTab tab, int blocked);

    void onProgress(BrowserTab tab, int progress);

    void onTitle(BrowserTab tab, String title);

    void onFavicon(BrowserTab tab, Bitmap icon);

    /** 为一个 window.open / target=_blank 新建承载 WebView（宿主会同时创建标签页）。 */
    WebView createWindowWebView(BrowserTab from);

    void onDownload(String url, String userAgent, String contentDisposition, String mime, long size);

    void onScroll(BrowserTab tab, int dy);

    void onShowFileChooser(BrowserTab tab, ValueCallback<Uri[]> cb, WebChromeClient.FileChooserParams params);

    void onLongPress(BrowserTab tab, WebView.HitTestResult result);

    void onFullscreen(View view, WebChromeClient.CustomViewCallback callback);

    void onHideFullscreen();

    void onExternalScheme(String url);

    void onRenderGone(BrowserTab tab);
}
