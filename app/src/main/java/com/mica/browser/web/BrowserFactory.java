package com.mica.browser.web;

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

import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewFeature;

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
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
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
        if (Prefs.nightWeb(a)) {
            try {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                    WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, true);
                } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                    WebSettingsCompat.setForceDark(s, WebSettingsCompat.FORCE_DARK_ON);
                }
            } catch (Throwable ignored) {
            }
        }

        // 插件 / 开发者模式的原生桥：window.Mica
        w.addJavascriptInterface(new PluginBridge(a), "Mica");
        // document-start 脚本必须在导航开始前注册，所以创建时就挂上，
        // 否则第一次打开页面的首屏日志抓不到
        DevTools.installConsole(w);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) cm.setAcceptThirdPartyCookies(w, true);

        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request.getUrl().toString(), tab, host);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(url, tab, host);
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                tab.url = url;
                // about:blank 是回首页时清场用的，不算真正离开首页
                if (url == null || !url.startsWith("about:")) tab.isHome = false;
                tab.error = false;
                if (!tab.incognito) DevTools.setCurrent(view);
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
                    com.mica.browser.data.Db.get(a).addHistory(url, view.getTitle());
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
                    } catch (Throwable ignored) {
                    }
                }
                if (Prefs.adblock(a) && request.isForMainFrame() == false) {
                    String u = request.getUrl().toString();
                    if (AdBlocker.shouldBlock(u)) {
                        return new WebResourceResponse("text/plain", "utf-8",
                                new ByteArrayInputStream(new byte[0]));
                    }
                }
                return null;
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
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

    private static boolean handleUrl(String url, BrowserTab tab, BrowserHost host) {
        if (url == null) return false;
        if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("file://")
                || url.startsWith("about:") || url.startsWith("data:")) {
            if (url.startsWith("http://") || url.startsWith("https://")) {
                tab.url = url;
            }
            return false;
        }
        if (url.startsWith("intent:") || url.startsWith("market:") || url.startsWith("tel:")
                || url.startsWith("mailto:") || url.startsWith("weixin:") || url.startsWith("alipay")
                || url.startsWith("smsto:") || url.startsWith("baiduboxapp:")) {
            host.onExternalScheme(url);
            return true;
        }
        if (url.startsWith("mica://")) return true;
        host.onExternalScheme(url);
        return true;
    }

    public static void applySettings(Activity a, WebView w) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(Prefs.javascript(a));
        s.setUserAgentString(Prefs.desktopMode(a) ? UA_DESKTOP : UA_MOBILE);
        s.setTextZoom(Prefs.fontScale(a));
        s.setBlockNetworkImage(Prefs.imageBlock(a));
        if (Prefs.nightWeb(a)) {
            try {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                    WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, true);
                } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                    WebSettingsCompat.setForceDark(s, WebSettingsCompat.FORCE_DARK_ON);
                }
            } catch (Throwable ignored) {
            }
        } else {
            try {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                    WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, false);
                } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                    WebSettingsCompat.setForceDark(s, WebSettingsCompat.FORCE_DARK_OFF);
                }
            } catch (Throwable ignored) {
            }
        }
    }
}
