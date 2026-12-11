package com.mica.browser.web;

import com.mica.browser.app.Logs;
import com.mica.browser.app.ExternalIntentPolicy;
import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Message;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;


import com.mica.browser.browser.BrowserTab;
import com.mica.browser.data.Prefs;
import com.mica.browser.devtools.DevLog;
import com.mica.browser.devtools.DevTools;
import com.mica.browser.plugin.PluginBridge;
import com.mica.browser.plugin.PluginEngine;
import com.mica.browser.search.SearchEngines;
import com.mica.browser.web.AdBlocker;

import java.io.ByteArrayInputStream;
import java.util.Collections;

/** WebView 创建与行为绑定。 */
public final class BrowserFactory {

    public static final String UA_MOBILE =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/126.0.0.0 Mobile Safari/537.36";

    public static final String UA_DESKTOP =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/126.0.0.0 Safari/537.36";

    private BrowserFactory() {}

    public static WebView create(Activity a, BrowserTab tab, BrowserHost host) {
        WebView w = new ScrollWebView(a, tab, host);
        w.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        w.setBackgroundColor(0x00000000);
        w.setOverScrollMode(View.OVER_SCROLL_NEVER);

        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(Prefs.javascript(a));
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setSupportMultipleWindows(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        // 混合内容默认拦死，只对用户明确放行的站点降级（见 SiteSecurity）
        s.setMixedContentMode(SiteSecurity.mixedMode(tab.url, false));
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setUserAgentString(Prefs.desktopMode(a) ? UA_DESKTOP : UA_MOBILE);
        s.setTextZoom(Prefs.fontScale(a));
        s.setBlockNetworkImage(Prefs.imageBlock(a));
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setGeolocationEnabled(false);
        s.setSaveFormData(!tab.incognito);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            s.setSafeBrowsingEnabled(true);
        }
        NightMode.apply(a, w);

        // 插件 / 开发者模式的原生桥：window.Mica
        PluginBridge bridge = new PluginBridge(a);
        bridge.attach(w);
        w.addJavascriptInterface(bridge, "Mica");
        // document-start 脚本必须在导航开始前注册，所以创建时就挂上，
        // 否则第一次打开页面的首屏日志抓不到
        DevTools.installConsole(w);
        // 广告位隐藏样式：document-start 注入，首屏绘制前就把广告位收掉
        if (Prefs.adblock(a)) AdBlocker.install(w);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) cm.setAcceptThirdPartyCookies(w, true);

        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request.getUrl().toString(), tab, host,
                        request.isForMainFrame(), request.hasGesture());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                // The legacy callback cannot attest frame or gesture provenance.
                return handleUrl(url, tab, host, false, false);
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                tab.url = url;
                // about:blank 是回首页时清场用的，不算真正离开首页
                if (url == null || !url.startsWith("about:")) tab.isHome = false;
                tab.error = false;
                // 混合内容计数与策略都按新页重置
                tab.mixedBlocked = 0;
                SiteSecurity.applyTo(a, view, url);
                PluginBridge.navigated(view, url);
                DevTools.setMeta(view, url, null);
                // 尽早挂 console 钩子（页面脚本可能马上就跑），失败也无害，
                // onPageFinished 会再补一次
                DevTools.installConsole(view);
                // 有插件声明 run_at=start 时尽早注入（样式不留白）
                PluginEngine.onPageStarted(a, view, url);
                host.onPageStarted(tab, url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                tab.url = url;
                DevTools.setMeta(view, url, view.getTitle());
                DevTools.restoreCache(view);
                DevTools.installConsole(view);
                // 资源时间线（状态码/类型/耗时）在 load 之后才有，抓两次兜住懒加载
                DevTools.collectPerf(view);
                view.postDelayed(() -> DevTools.collectPerf(view), 1200);
                PluginEngine.onPageFinished(a, view, url);
                host.onPageFinished(tab, url);
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                tab.url = url;
                if (!tab.incognito && !isReload) {
                    com.mica.browser.data.Db.get(a).enqueueHistory(url, view.getTitle());
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
                if (!request.isForMainFrame()) return;
                int code = error == null ? WebViewClient.ERROR_UNKNOWN : error.getErrorCode();
                // ERROR_UNKNOWN 多数是用户主动停止 / 被新导航打断，不该弹错误页
                if (code == WebViewClient.ERROR_UNKNOWN) {
                    host.onPageFinished(tab, request.getUrl().toString());
                    return;
                }
                tab.error = true;
                tab.errorCode = code;
                tab.errorUrl = request.getUrl().toString();
                tab.errorDesc = error.getDescription() == null ? "" : error.getDescription().toString();
                host.onPageError(tab, tab.errorUrl, tab.errorCode, tab.errorDesc);
                host.onPageFinished(tab, tab.errorUrl);
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (Prefs.devMode(a)) {
                    try {
                        DevLog.addNet(request);
                    } catch (Throwable e) {
                        Logs.d("devlog", "记录网络请求失败", e);
                    }
                }
                String reqUrl = request.getUrl().toString();
                String pageUrl = tab.url;
                // https 页面里的 http 子资源：默认拦掉并记数，用户放行的站点才放过
                String reqHost = SiteSecurity.hostOf(pageUrl);
                if (SiteSecurity.shouldBlock(pageUrl, reqUrl,
                        reqHost != null && Prefs.mixedAllowed(a, reqHost), request.isForMainFrame())) {
                    countMixed(view, tab, host);
                    return new WebResourceResponse("text/plain", "utf-8",
                            new ByteArrayInputStream(new byte[0]));
                }
                if (Prefs.adblock(a) && request.isForMainFrame() == false) {
                    String u = reqUrl;
                    // 站点白名单按「当前页面主机」判断，而不是资源自己的主机
                    String pageHost = tab.url == null ? null : com.mica.browser.web.AdRules.hostOf(tab.url);
                    if (AdBlocker.shouldBlock(u, pageHost)) {
                        return new WebResourceResponse("text/plain", "utf-8",
                                new ByteArrayInputStream(new byte[0]));
                    }
                }
                return null;
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                PluginBridge.revoke(view);
                host.onRenderGone(tab);
                return true;
            }
        });

        w.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                tab.progress = newProgress;
                host.onProgress(tab, newProgress);
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                tab.title = title;
                DevTools.setMeta(view, null, title);
                host.onTitle(tab, title);
            }

            @Override
            public void onReceivedIcon(WebView view, Bitmap icon) {
                tab.favicon = icon;
                host.onFavicon(tab, icon);
            }

            /**
             * WebView 拦下混合内容时不会回调 App，只在控制台留一条日志。
             * 这里顺手嗅一下：即使用户把子资源挡住了也拿不到请求（NEVER_ALLOW
             * 在渲染进程就拦了），至少能让地址栏亮起提示，而不是让用户对着
             * 「样式没了」猜原因。
             */
            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage cm) {
                String msg = cm == null ? null : cm.message();
                if (msg != null && msg.toLowerCase(java.util.Locale.ROOT).contains("mixed content")) {
                    flagMixed(w, tab, host);
                }
                return false;
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                WebView nw = host.createWindowWebView(tab);
                if (nw == null) return false;
                transport.setWebView(nw);
                resultMsg.sendToTarget();
                return true;
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                callback.invoke(origin, false, false);
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                request.deny();
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                host.onShowFileChooser(tab, callback, params);
                return true;
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                host.onFullscreen(view, callback);
            }

            @Override
            public void onHideCustomView() {
                host.onHideFullscreen();
            }
        });

        w.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) ->
                host.onDownload(url, userAgent, contentDisposition, mimeType, contentLength));

        w.setOnLongClickListener(v -> {
            WebView.HitTestResult r = w.getHitTestResult();
            if (r != null && r.getType() != WebView.HitTestResult.UNKNOWN_TYPE) {
                host.onLongPress(tab, r);
                return true;
            }
            return false;
        });

        return w;
    }

    /**
     * 记一次混合内容拦截。
     *
     * <p>在 shouldInterceptRequest 的 IO 线程上跑，所以计数用 tab 对象本身做锁；
     * 回调再 post 回主线程，宿主只会碰 UI。</p>
     */
    private static void countMixed(WebView view, BrowserTab tab, BrowserHost host) {
        int n;
        synchronized (tab) {
            n = ++tab.mixedBlocked;
        }
        view.post(() -> host.onMixedContent(tab, n));
    }

    /** 只知道「被拦了」但不知道具体几条时，至少把计数拉起来一次。 */
    private static void flagMixed(WebView view, BrowserTab tab, BrowserHost host) {
        boolean changed = false;
        synchronized (tab) {
            if (tab.mixedBlocked == 0) {
                tab.mixedBlocked = 1;
                changed = true;
            }
        }
        if (changed) view.post(() -> host.onMixedContent(tab, tab.mixedBlocked));
    }

    private static boolean handleUrl(String url, BrowserTab tab, BrowserHost host,
                                     boolean mainFrame, boolean userGesture) {
        if (url == null) return false;
        String scheme = ExternalIntentPolicy.scheme(url);
        if (ExternalIntentPolicy.isWebUrl(url)) {
            if (mainFrame) tab.url = url;
            return false;
        }
        if ("file".equals(scheme) || "about".equals(scheme) || "data".equals(scheme)) {
            return false;
        }
        if (ExternalIntentPolicy.mayDispatch(url, mainFrame, userGesture)) {
            host.onExternalScheme(url);
        }
        // Consume denied and unknown schemes instead of letting WebView or the OS handle them.
        return true;
    }

    public static void applySettings(Activity a, WebView w) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(Prefs.javascript(a));
        s.setUserAgentString(Prefs.desktopMode(a) ? UA_DESKTOP : UA_MOBILE);
        s.setTextZoom(Prefs.fontScale(a));
        s.setBlockNetworkImage(Prefs.imageBlock(a));
        NightMode.apply(a, w);
    }
}
