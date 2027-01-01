package cn.czzu.mica;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.UiModeManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.provider.OpenableColumns;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.PopupMenu;
import androidx.core.content.FileProvider;
import androidx.webkit.ScriptHandler;
import androidx.webkit.WebViewAssetLoader;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebStorageCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import androidx.webkit.WebMessageCompat;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Trusted React chrome and a separate opaque native WebView per untrusted website. */
public final class MainActivity extends Activity {
    private static final String UI_URL = "https://appassets.androidplatform.net/assets/web/index.html";
    private static final String HOME = "mica://newtab";
    private static final String RELEASE_PAGE = "https://github.com/smcloudcat/mica/releases";
    private static final String UPDATE_API = "https://api.github.com/repos/smcloudcat/mica/releases/latest";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService operations = Executors.newSingleThreadExecutor();
    // 发往界面的消息按顺序在后台序列化：满资料库快照可达数百 KB，主线程只负责投递 JS。
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private final List<Tab> tabs = new ArrayList<>();
    private final TabWorkspace workspace = new TabWorkspace(tabs);
    private final PageTools.SiteZoom siteZoom = new PageTools.SiteZoom();
    private long bookmarkRevision, historyRevision, searchQueryRevision;
    private final PageMotion motion = new PageMotion();
    private boolean chromeOverlay, chromeFinding, immersive;
    private String readerProgram, readerRequest;
    private Translation translations;
    private TranslationConfig translationConfig = new TranslationConfig();
    private boolean translationConfigLocked;
    private PopupMenu moreMenu;
    private final CredentialSubmissions credentialSubmissions = new CredentialSubmissions();
    private String credentialMonitorProgram;
    private final List<Map<String, Object>> bookmarks = new ArrayList<>(), history = new ArrayList<>(), searchQueries = new ArrayList<>(), credentials = new ArrayList<>();
    private long credentialRevision;
    private final CredentialVault.PublicCache credentialSummaries = new CredentialVault.PublicCache();
    private boolean credentialsLocked, localStateReady;
    private javax.crypto.SecretKey vaultKey;
    private String credentialFormProgram, credentialRequest;
    private boolean credentialImportBusy;
    private AlertDialog credentialImportDialog;
    private Runnable credentialPickerCompletion;
    private final List<MicaProxy.Profile> profiles = new CopyOnWriteArrayList<>();
    private final Map<String, Object> settings = new LinkedHashMap<>();
    private FrameLayout root;
    private WebView ui;
    private WebViewAssetLoader assets;
    private SharedPreferences preferences;
    private MicaDownloads downloads;
    private MicaProxy proxy;
    private UserScripts userScripts;
    private volatile AdBlock adFilter;
    private String lastNormalId = "";
    private final PrivateSession privateSession = new PrivateSession();
    private final ViewportState viewportState = new ViewportState();
    private AlertDialog pendingInstall, pendingDebugging, pendingSiteClear, externalDialog;
    private PageSave pageSave;
    private WebFileChooser webUploads;
    private VideoRoom videoRoom;
    private String videoProgram, videoRequest, sleepRequest;
    private boolean autoSleepBusy, scriptValuesWarned, scriptInstallBusy;
    private long lastBackgroundScriptPoll;
    private String selectionRequest;
    private boolean pipCover;
    private String activeId;
    private boolean ready, destroyed, foreground, changeQueued, downloadsQueued, viewportVisible, webDebuggingEnabled;
    private long lastDownloadsSent;
    private boolean restoringSession = true;
    private boolean startupRoutePending = true;
    private Boolean appliedNightMode;
    private int requestedNightMode = Integer.MIN_VALUE;
    private int viewportX, viewportY, viewportWidth, viewportHeight;
    private int connectionCount = 8;
    // Main-thread only. A tab ID alone cannot distinguish A -> private -> A,
    // including when WebView batches both changes into a single snapshot.
    static final class ViewportState {
        long revision;
        boolean protectedWindow;
        private long acknowledged = -1;
        void invalidate() { revision++; acknowledged = -1; }
        boolean matches(JsonObject payload, String activeId) {
            JsonElement value = payload.get("viewportRevision");
            return activeId != null && activeId.equals(string(payload,"tabId","")) && value != null
                && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()
                && Long.toString(revision).equals(value.getAsString());
        }
        boolean acknowledge(boolean foreground, boolean hasPrivate) {
            if (!protectedWindow || !foreground || hasPrivate || acknowledged == revision) return false;
            acknowledged = revision;
            return true;
        }
        boolean canReveal(long frame, boolean foreground, boolean hasPrivate) {
            return protectedWindow && foreground && !hasPrivate && frame == revision && frame == acknowledged;
        }
    }
    static final class Tab {
        String id = UUID.randomUUID().toString(), title = "新标签页", url = HOME, error = "";
        boolean loading, loaded, scriptBlocked, titleReady, isPrivate, pinned, desktopMode, sleeping;
        boolean loadedIcon;
        long documentRevision, lastActiveAt;
        int zoom = 100;
        String mobileAgent;
        boolean mobileWide, mobileOverview;
        PageFind find;
        // Request callbacks run off the main thread. Do not access WebView there.
        volatile String topHost = "", pausedHost = "";
        final java.util.concurrent.atomic.AtomicInteger blockedCount = new java.util.concurrent.atomic.AtomicInteger();
        Map<String,Object> lastVisit;
        final Map<String,String> scriptNonces = new LinkedHashMap<>();
        final Map<String,List<Map<String,Object>>> scriptCommands = new LinkedHashMap<>();
        final List<ScriptHandler> startHandlers = new ArrayList<>();
        ScriptHandler credentialHandler;
        boolean credentialBridge;
        long credentialMessageAt = -10000;
        WebView view, popup;
    }
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        preferences = getSharedPreferences("mica-local-v1", MODE_PRIVATE);
        FutureTask<LocalState> initialState = LocalState.start(preferences);
        try {
            WebView.setWebContentsDebuggingEnabled(false);
            privateSession.initialize();
            try (java.io.Reader rules = new java.io.InputStreamReader(getAssets().open("ad-domains.json"), StandardCharsets.UTF_8)) {
                adFilter = AdBlock.defaults(rules);
            } catch (IOException missing) { throw new IllegalStateException("缺少内置过滤规则", missing); }
            try { adFilter = adFilter.updated(SafeHttp.JSON.fromJson(preferences.getString("adBlock","{}"),JsonObject.class)); }
            catch (RuntimeException ignored) { /* Use the built-in policy for old or invalid preferences. */ }
            loadSettings();
            // Publish once on the UI thread, before any bridge, page or lifecycle save can use the lists.
            applyLocalState(LocalState.await(initialState));
        } finally { initialState.cancel(true); }
        userScripts = new UserScripts(getFilesDir(), loadUserscriptRuntime()); proxy = new MicaProxy(this, settings); downloads = new MicaDownloads(this);
        blockWorkers(true);
        downloads.setRateLimit(downloadLimit());
        applyNativeTheme();
        root = new FrameLayout(this); setContentView(root);
        videoRoom = new VideoRoom(this,root,this::skipVideo);
        pageSave = new PageSave(this,operations);
        webUploads = new WebFileChooser(this, this::toast, saved == null ? 0 : saved.getInt("webUploadCode",0));
        scheduleAutoSleep();
        assets = new WebViewAssetLoader.Builder().addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this)).build();
        ui = new WebView(this); configure(ui, true);
        try (InputStream input = getAssets().open("web/build-info.json")) {
            buildIdentity = BuildIdentity.parse(SafeHttp.text(SafeHttp.limited(input, 2048)), BuildConfig.VERSION_NAME);
        } catch (Exception missing) { buildIdentity = null; }
        android.content.pm.PackageInfo webViewPackage = WebView.getCurrentWebViewPackage();
        runtimeIdentity = Map.of("applicationId",BuildConfig.APPLICATION_ID,"engine","WebView",
            "engineVersion",webViewPackage == null || webViewPackage.versionName == null ? "unknown" : webViewPackage.versionName);
        applyNativeTheme();
        ui.addJavascriptInterface(new AndroidBridge(), "MicaAndroid");
        ui.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (!trustedAsset(request.getUrl())) return blocked();
                WebResourceResponse response = assets.shouldInterceptRequest(request.getUrl());
                if (response != null) { Map<String, String> headers = new HashMap<>(); headers.put("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'"); headers.put("X-Content-Type-Options", "nosniff"); response.setResponseHeaders(headers); }
                return response == null ? blocked() : response;
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) { return !request.getUrl().toString().equals(UI_URL); }
            @Override public void onPageStarted(WebView view, String url, Bitmap icon) { if (!url.equals(UI_URL)) view.stopLoading(); }
            @Override public void onPageFinished(WebView view, String url) {
                // 页面（重新）载入后界面没有任何快照：下一次推送必须带上完整的资料数组。
                if (UI_URL.equals(url)) { ready = true; sentBookmarkRevision = sentHistoryRevision = sentSearchQueryRevision = sentCredentialRevision = -1; changed(); positionPages(); }
            }
            @Override public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) { handler.cancel(); }
        });
        ui.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onJsAlert(WebView view, String url, String message, JsResult result) { if (!UI_URL.equals(url)) { result.cancel(); return true; } new AlertDialog.Builder(MainActivity.this).setMessage(message).setPositiveButton("确定", (d,w) -> result.confirm()).setOnCancelListener(d -> result.cancel()).show(); return true; }
            @Override public boolean onJsConfirm(WebView view, String url, String message, JsResult result) { if (!UI_URL.equals(url)) { result.cancel(); return true; } new AlertDialog.Builder(MainActivity.this).setMessage(message).setPositiveButton("确认", (d,w) -> result.confirm()).setNegativeButton("取消", (d,w) -> result.cancel()).setOnCancelListener(d -> result.cancel()).show(); return true; }
            @Override public void onPermissionRequest(PermissionRequest request) { request.deny(); }
            @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) { callback.invoke(origin, false, false); }
            @Override public boolean onConsoleMessage(ConsoleMessage message) { if (BuildConfig.DEBUG) android.util.Log.d("MicaUI", message.messageLevel() + ": " + message.message().replaceAll("https?://\\S+", "[url]")); return true; }
        });
        root.addView(ui, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        restoreTabs();
        if (saved == null) openBrowserIntent(getIntent());
        ui.loadUrl(UI_URL);
        if (!proxy.blocked() && !String.valueOf(settings.get("dns")).isEmpty()) applyDnsAsync(String.valueOf(settings.get("dns")), null);
        scheduleUserScriptPoll();
        root.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> { if (r-l != or-ol || b-t != ob-ot) positionPages(); });
        operations.execute(() -> { loadProfiles(); proxy.restoreStartup(profiles); });
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openBrowserIntent(intent);
    }
    private void openBrowserIntent(Intent intent) {
        if (intent == null || destroyed) return;
        String url = BrowserIntent.webUrl(intent.getAction(), intent.getDataString());
        // Do not retain external extras or replay a consumed URL on recreation.
        setIntent(new Intent(Intent.ACTION_MAIN).setComponent(intent.getComponent()));
        if (url == null) return;
        try { navigate(newTab(false), url); }
        catch (RuntimeException unavailable) {
            android.widget.Toast.makeText(this,"无法新建标签页，请先关闭部分标签页后重试",android.widget.Toast.LENGTH_LONG).show();
        }
    }
    private static boolean trustedAsset(Uri uri) { return "https".equals(uri.getScheme()) && "appassets.androidplatform.net".equals(uri.getHost()) && uri.getPort() == -1 && uri.getPath() != null && uri.getPath().startsWith("/assets/web/") && uri.getUserInfo() == null; }
    private static WebResourceResponse blocked() { return new WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", Map.of("Cache-Control", "no-store"), new ByteArrayInputStream(new byte[0])); }
    @SuppressWarnings("deprecation") private void configure(WebView view, boolean chrome) {
        WebSettings options = view.getSettings(); options.setJavaScriptEnabled(true); options.setDomStorageEnabled(true); options.setAllowFileAccess(false); options.setAllowContentAccess(false); options.setAllowFileAccessFromFileURLs(false); options.setAllowUniversalAccessFromFileURLs(false); options.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW); options.setGeolocationEnabled(false); options.setMediaPlaybackRequiresUserGesture(true); options.setSafeBrowsingEnabled(true); options.setSupportMultipleWindows(!chrome); options.setJavaScriptCanOpenWindowsAutomatically(false); options.setUseWideViewPort(true); options.setLoadWithOverviewMode(!chrome); options.setBuiltInZoomControls(!chrome); options.setDisplayZoomControls(false); options.setDefaultTextEncodingName("UTF-8");
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false);
        applyWebViewTheme(view, effectiveDarkTheme());
        if (!chrome) { view.removeJavascriptInterface("searchBoxJavaBridge_"); view.removeJavascriptInterface("accessibility"); view.removeJavascriptInterface("accessibilityTraversal"); }
    }
    private Tab active() { for (Tab tab : tabs) if (tab.id.equals(activeId)) return tab; return null; }
    private Tab tabById(String id) { for (Tab tab : tabs) if (tab.id.equals(id)) return tab; throw new IllegalArgumentException("标签页不存在"); }
    private WebView createPage(boolean isPrivate) {
        WebView view = new WebView(this);
        try {
            if (isPrivate) privateSession.bind(view);
            configure(view, false);
            view.getSettings().setBlockNetworkLoads(startupRoutePending || proxy.blocked());
            return view;
        } catch (RuntimeException unavailable) {
            view.destroy();
            throw new IllegalStateException(isPrivate ? "无法隔离网站数据，未打开无痕页。请更新系统 WebView" : "无法创建网页");
        }
    }
    private void attach(Tab tab) {
        if (tab.view != null) return;
        WebView view = createPage(tab.isPrivate); view.setVisibility(View.GONE); tab.view = view;
        WebSettings options = view.getSettings();
        tab.mobileAgent = options.getUserAgentString();
        tab.mobileWide = options.getUseWideViewPort(); tab.mobileOverview = options.getLoadWithOverviewMode();
        attachMotion(tab,view);
        refreshCredentialMonitor(tab);
        if (tab.desktopMode) applyDesktopMode(tab,true);
        view.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView web, WebResourceRequest request) {
                if (proxy.blocked()) return true;
                String url = request.getUrl().toString();
                if (!SafeHttp.webUrl(url)) {
                    if (request.isForMainFrame() && SafeHttp.externalSchemeUrl(url) != null) confirmExternalScheme(url, tab.url);
                    else toast("已阻止脚本、本地文件或不支持的协议跳转");
                    return true;
                }
                return false;
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView web, WebResourceRequest request) {
                if (proxy.blocked()) return blocked();
                String scheme = request.getUrl().getScheme(), host = request.getUrl().getHost();
                if (host != null && (host.equals("appassets.androidplatform.net") || host.equals("localhost") || host.equals("127.0.0.1") || host.equals("::1") || host.equals("0.0.0.0"))) return blocked();
                if (scheme == null || !(scheme.equals("https") || scheme.equals("http"))) return blocked();
                if (adFilter.blocks(tab.topHost,host,request.isForMainFrame(),tab.pausedHost)) {
                    tab.blockedCount.incrementAndGet(); changed(); return blocked();
                }
                return null;
            }
            @Override public void onPageStarted(WebView web, String url, Bitmap icon) {
                if (HOME.equals(tab.url) || web != tab.view) return;
                if (proxy.blocked()) { web.stopLoading(); tab.loading = false; return; }
                leavePage(tab); clearFind(tab); tab.documentRevision++; tab.loadedIcon = false;
                tab.blockedCount.set(0); tab.titleReady = false;
                if (!tab.scriptCommands.isEmpty()) { tab.scriptCommands.clear(); if (tab == active()) changed(); }
                if (!SafeHttp.webUrl(url)) { web.stopLoading(); tab.loading = false; tab.error = "已阻止不安全网页地址"; changed(); return; }
                tab.topHost = AdBlock.domain(Uri.parse(url).getHost());
                tab.url = url; applyZoom(tab); tab.loading = true; tab.error = ""; tab.scriptBlocked = false; changed(); positionPages();
            }
            @Override public void onPageFinished(WebView web, String url) {
                if (proxy.blocked() || web != tab.view || HOME.equals(tab.url) || !url.equals(web.getUrl())) return;
                tab.topHost = AdBlock.domain(Uri.parse(url).getHost());
                tab.loading = false;
                if (tab.error.isEmpty() && !tab.scriptBlocked && SafeHttp.webUrl(url)) {
                    if (!tab.url.equals(url)) { leavePage(tab); clearFind(tab); tab.url = url; applyZoom(tab); }
                    tab.title = cleanTitle(web.getTitle(), tab.url); tab.titleReady = true; recordHistory(tab);
                }
                saveSession(); changed(); positionPages(); injectUserScripts(tab,web,url);
            }
            @Override public void doUpdateVisitedHistory(WebView web, String url, boolean reload) {
                if (web != tab.view || HOME.equals(tab.url) || !SafeHttp.webUrl(url)) return;
                if (!tab.url.equals(url)) { leavePage(tab); clearFind(tab); tab.url = url; applyZoom(tab); }
                changed(); saveSession();
            }
            @Override public void onReceivedError(WebView web, WebResourceRequest request, WebResourceError error) { if (web == tab.view && request.isForMainFrame() && !HOME.equals(tab.url)) { leavePage(tab); tab.loading = false; tab.titleReady = false; tab.error = error.getErrorCode() == ERROR_HOST_LOOKUP ? "无法解析此网站，请检查地址或代理设置" : error.getErrorCode() == ERROR_CONNECT ? "无法连接网站，请检查网络或代理" : "网页加载失败（" + error.getErrorCode() + "）"; changed(); positionPages(); } }
            @Override public void onReceivedHttpError(WebView web, WebResourceRequest request, WebResourceResponse response) { if (web == tab.view && request.isForMainFrame() && response.getStatusCode() >= 400) { leavePage(tab); tab.loading = false; tab.titleReady = false; tab.scriptBlocked = true; changed(); } }
            @Override public void onReceivedSslError(WebView web, SslErrorHandler handler, SslError error) { handler.cancel(); if (web != tab.view) return; leavePage(tab); tab.loading = false; tab.titleReady = false; tab.error = "网站 TLS 证书无效，为保护安全已停止加载"; changed(); positionPages(); }
            @Override public boolean onRenderProcessGone(WebView web, android.webkit.RenderProcessGoneDetail detail) {
                if (web != tab.view) return true;
                leavePage(tab); root.removeView(web); tab.view = null; clearFind(tab);
                tab.loaded = false; tab.loading = false; tab.titleReady = false; tab.error = "网页进程已退出，请刷新";
                web.destroy(); changed(); positionPages(); return true;
            }
        });
        view.setWebChromeClient(new WebChromeClient() {
            @Override public void onShowCustomView(View custom, CustomViewCallback done) {
                if (tab.isPrivate || viewportState.protectedWindow || !visiblePage(tab,view) || !tab.titleReady || tab.scriptBlocked
                        || !tab.url.equals(view.getUrl()) || videoRoom.active()) { if (done!=null) done.onCustomViewHidden(); return; }
                revealBars(tab); videoRoom.show(view,custom,done);
            }
            @Override public void onHideCustomView() { if (videoRoom.owns(view)) finishVideo(); }
            @Override public void onReceivedIcon(WebView web, Bitmap bitmap) {
                if (destroyed || tab.isPrivate || tab.loadedIcon || web != tab.view || !tabs.contains(tab)
                        || !tab.loaded || tab.documentRevision <= 0 || tab.scriptBlocked || !tab.error.isEmpty()
                        || !tab.url.equals(web.getUrl()) || !SessionState.webUrl(tab.url) || !SafeHttp.webUrl(tab.url)) return;
                String icon = PageImages.icon(bitmap);
                if (icon == null) return;
                tab.loadedIcon = true;
                send(Map.of("type","siteIcon","tabId",tab.id,"documentRevision",tab.documentRevision,"url",tab.url,"icon",icon));
            }
            @Override public void onReceivedTitle(WebView web, String title) {
                if (HOME.equals(tab.url) || !tab.titleReady || !tab.error.isEmpty() || tab.scriptBlocked || !tab.url.equals(web.getUrl())) return;
                tab.title = cleanTitle(title, tab.url);
                // A late title must not replace a newer visit from another tab or
                // recreate a record the user already removed.
                if (!tab.isPrivate && tab.lastVisit != null && tab.url.equals(tab.lastVisit.get("url"))
                        && !tab.title.equals(tab.lastVisit.get("title")) && history.stream().anyMatch(row -> row == tab.lastVisit)) {
                    // 行写入历史列表后不再原地改字段：快照会在后台线程序列化，这里用替换整行代替修改。
                    Map<String,Object> updated = new LinkedHashMap<>(tab.lastVisit); updated.put("title",tab.title);
                    for (int i = 0; i < history.size(); i++) if (history.get(i) == tab.lastVisit) { history.set(i,updated); break; }
                    for (Tab open : tabs) if (open.lastVisit == tab.lastVisit) open.lastVisit = updated;
                    historyRevision++; saveLocal();
                }
                saveSession(); changed();
            }
            @Override public void onProgressChanged(WebView web, int progress) { if (progress == 100) { tab.loading = false; changed(); } }
            @Override public void onPermissionRequest(PermissionRequest request) { request.deny(); toast("网页摄像头、麦克风等权限默认拒绝"); }
            @Override public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) { callback.invoke(origin, false, false); }
            @Override public boolean onShowFileChooser(WebView web, android.webkit.ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (tab.isPrivate) { callback.onReceiveValue(null); toast("无痕页暂不支持文件上传，请切换到普通标签页"); return true; }
                if (!visiblePage(tab,web) || documentPickerBusy()) { callback.onReceiveValue(null); return true; }
                final long revision = tab.documentRevision;
                final String url = tab.url;
                webUploads.start(web, callback, params, () -> !destroyed && !proxy.blocked() && tabs.contains(tab)
                    && active() == tab && tab.view == web && tab.documentRevision == revision && tab.url.equals(url) && url.equals(web.getUrl()));
                return true;
            }
            @Override public boolean onCreateWindow(WebView parent, boolean dialog, boolean userGesture, Message resultMsg) {
                if (!userGesture || tab.view != parent || !tabs.contains(tab) || tab.popup != null || tabs.size() >= 40) return false;
                WebView popup;
                try { popup = createPage(tab.isPrivate); }
                catch (RuntimeException unavailable) { toast(unavailable.getMessage()); return false; }
                tab.popup = popup;
                popup.setWebViewClient(new WebViewClient() {
                    private void open(String url) {
                        if (tab.popup != popup) return;
                        disposePopup(tab);
                        if (!destroyed && tabs.contains(tab) && SafeHttp.webUrl(url)) {
                            try { navigate(newTab(tab.isPrivate), url); }
                            catch (RuntimeException failure) { toast(SafeHttp.error(failure)); }
                        } else if (SafeHttp.externalSchemeUrl(url) != null) {
                            confirmExternalScheme(url, tab.url);
                        }
                    }
                    @Override public WebResourceResponse shouldInterceptRequest(WebView web, WebResourceRequest request) { return blocked(); }
                    @Override public boolean shouldOverrideUrlLoading(WebView web, WebResourceRequest request) { open(request.getUrl().toString()); return true; }
                    @Override public void onPageStarted(WebView web, String url, Bitmap icon) { open(url); }
                });
                main.postDelayed(() -> { if (tab.popup == popup) disposePopup(tab); }, 10000);
                ((WebView.WebViewTransport) resultMsg.obj).setWebView(popup); resultMsg.sendToTarget(); return true;
            }
        });
        view.setDownloadListener((url, userAgent, disposition, mimeType, length) -> {
            if (tab.isPrivate) { toast("无痕页不保存下载记录，请切换到普通标签页再下载"); return; }
            if (!SafeHttp.webUrl(url)) { toast("仅支持 HTTP／HTTPS 文件下载"); return; }
            requestNotifications(); operations.execute(() -> { try { downloads.add(url); toast("下载已添加；离开应用会暂停"); } catch (Exception e) { toast(SafeHttp.error(e)); } });
        });
        root.addView(view, new FrameLayout.LayoutParams(1,1));
        refreshStartScripts(tab);
    }
    private boolean visiblePage(Tab tab, WebView web) {
        return !destroyed && foreground && tab.id.equals(activeId) && tab.view == web && web.isShown()
            && viewportVisible && !chromeOverlay && !chromeFinding && !HOME.equals(tab.url)
            && tab.loaded && !tab.loading && tab.error.isEmpty() && tab.documentRevision > 0;
    }
    @SuppressWarnings("ClickableViewAccessibility") // Pass every tap through to WebView; consume only a completed navigation.
    private void attachMotion(Tab tab, WebView web) {
        web.setOnTouchListener((view,event) -> {
            if (!tab.id.equals(activeId) || web != tab.view) return false;
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN && !web.hasFocus()) web.requestFocus();
            if (!Boolean.TRUE.equals(settings.get("edgeSwipe")) || !visiblePage(tab,web) || event.getPointerCount() != 1
                    || event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER || web.canScrollHorizontally(-1) || web.canScrollHorizontally(1)
                    || (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_UP)) {
                motion.cancel(); return false;
            }
            float density = getResources().getDisplayMetrics().density;
            if (action == MotionEvent.ACTION_DOWN) {
                motion.begin(event.getX()/density,event.getY()/density,web.getWidth()/density,event.getEventTime());
                return false;
            }
            for (int i = 0; i < event.getHistorySize(); i++)
                motion.swipe(event.getHistoricalX(i)/density,event.getHistoricalY(i)/density,event.getHistoricalEventTime(i),false);
            int step = motion.swipe(event.getX()/density,event.getY()/density,event.getEventTime(),action == MotionEvent.ACTION_UP);
            boolean exitFullScreen = immersive && step == PageMotion.BACK;
            if (step == 0 || !tab.url.equals(web.getUrl()) || !exitFullScreen && !web.canGoBackOrForward(step)) return false;
            // Finish the sequence the page saw without also dispatching a click or fling.
            MotionEvent cancel = MotionEvent.obtain(event);
            try { cancel.setAction(MotionEvent.ACTION_CANCEL); web.onTouchEvent(cancel); }
            finally { cancel.recycle(); }
            if (exitFullScreen) setImmersive(tab,false); else historyStep(tab,step);
            return true;
        });
        web.setOnScrollChangeListener((view,x,y,oldX,oldY) -> {
            if (tab.isPrivate || immersive || !Boolean.TRUE.equals(settings.get("autoHide")) || !visiblePage(tab,web)) return;
            float density = getResources().getDisplayMetrics().density;
            if (motion.scroll(y/density,oldY/density)) pageEvent(tab,"bars","hidden",motion.hidden());
        });
    }
    private void historyStep(Tab tab, int step) {
        if (proxy.blocked()) return;
        if (tab.view != null && tab.view.canGoBackOrForward(step)) {
            leavePage(tab); clearFind(tab); tab.error = ""; tab.view.goBackOrForward(step);
        }
    }
    private void pageEvent(Tab tab, String type, String field, boolean value) {
        send(Map.of("type",type,field,value,"tabId",tab.id,"viewportRevision",viewportState.revision,"documentRevision",tab.documentRevision));
    }
    private void revealBars(Tab tab) {
        motion.cancel();
        if (motion.reveal() && tab != null) pageEvent(tab,"bars","hidden",false);
    }
    private void setImmersive(Tab tab, boolean enabled) {
        revealBars(tab);
        immersive = enabled;
        // The trusted UI resizes its viewport after closing the tools overlay. Never place an
        // untrusted WebView above a panel or remove Android's system bars/back affordance.
        pageEvent(tab,"immersive","enabled",enabled);
    }
    private String videoCode(Map<String,Object> action) {
        if (videoProgram==null) {
            try (InputStream in=getAssets().open("video.js")) { videoProgram=SafeHttp.text(SafeHttp.limited(in,32768)); }
            catch (IOException e) { throw new IllegalStateException("视频工具暂不可用"); }
        }
        return "("+videoProgram+")("+SafeHttp.JSON.toJson(action)+")";
    }
    private void skipVideo(int seconds) {
        Tab tab=active();
        if (tab==null || tab.isPrivate || !foreground || !videoRoom.owns(tab.view) || !tab.url.equals(tab.view.getUrl())) return;
        try {
            tab.view.evaluateJavascript(videoCode(Map.of("command","skip","seconds",seconds)),raw->{
                if (destroyed || tab!=active() || !videoRoom.owns(tab.view)) return;
                android.widget.Toast.makeText(this,VideoRoom.parse(raw)==null?"该视频暂不支持跳转":seconds>0?"前进 10 秒":"后退 10 秒",android.widget.Toast.LENGTH_SHORT).show();
            });
        } catch (RuntimeException ignored) { }
    }
    private void videoControl(JsonObject payload,String request) {
        Tab tab=regularPage(payload); WebView web=tab.view;
        if (videoRequest!=null) { reply(request,null,null); return; }
        String code=videoCode(VideoRoom.action(payload));
        videoRequest=request;
        try {
            web.evaluateJavascript(code,raw->{
                if (destroyed || !request.equals(videoRequest)) return;
                videoRequest=null;
                boolean current=tab==active() && foreground && tab.view==web && !tab.isPrivate && tab.titleReady && !tab.scriptBlocked && matchesPage(tab,payload);
                reply(request,current?VideoRoom.parse(raw):null,null);
            });
        } catch (RuntimeException ex) { videoRequest=null; throw new IllegalStateException("视频不可用"); }
        main.postDelayed(()->{ if (request.equals(videoRequest)) { videoRequest=null; reply(request,null,null); } },4500);
    }
    private static final String SLEEP_GUARD = "(()=>!document.querySelector('input:not([type=hidden]), textarea, select, [contenteditable], iframe, object, embed')&&!document.pictureInPictureElement&&!document.fullscreenElement&&Array.from(document.querySelectorAll('video,audio')).every(v=>v.paused||v.ended))()";
    private void sleepTab(JsonObject payload, String request) {
        Tab current = active();
        if (!foreground || current == null || current.isPrivate || viewportState.protectedWindow || hasPrivateTabs()
                || !viewportState.matches(payload, activeId))
            throw new IllegalStateException("当前页面已变化或为无痕页");
        Tab tab = tabById(string(payload, "id", ""));
        String expected = string(payload, "expectedUrl", "");
        double document = number(payload, "documentRevision", -1);
        if (tab == current || tab.isPrivate || tab.pinned || HOME.equals(tab.url) || tab.view == null || tab.popup != null
                || !tab.loaded || tab.loading || !tab.titleReady || tab.scriptBlocked || !tab.error.isEmpty()
                || !SafeHttp.webUrl(tab.url) || !tab.url.equals(expected)
                || !Double.isFinite(document) || tab.documentRevision != (long) document
                || !tab.url.equals(tab.view.getUrl()))
            throw new IllegalStateException("该页正在使用、含表单或无法安全休眠");
        if (sleepRequest != null) throw new IllegalStateException("正在处理另一个休眠请求");
        WebView web = tab.view;
        sleepRequest = request;
        try {
            web.evaluateJavascript(SLEEP_GUARD, raw -> {
                if (!request.equals(sleepRequest)) return;
                sleepRequest = null;
                if (destroyed || !"true".equals(raw)) { reply(request, false, null); return; }
                boolean still = foreground && !viewportState.protectedWindow && !hasPrivateTabs() && active() == current
                        && viewportState.matches(payload, activeId) && tabs.contains(tab) && tab != current && tab.view == web
                        && !tab.isPrivate && !tab.pinned && !HOME.equals(tab.url) && tab.loaded && !tab.loading
                        && tab.titleReady && !tab.scriptBlocked && tab.error.isEmpty() && SafeHttp.webUrl(tab.url)
                        && tab.url.equals(expected) && tab.documentRevision == (long) document
                        && tab.url.equals(web.getUrl());
                if (!still) { reply(request, false, null); return; }
                try {
                    disposePage(tab);
                    tab.loaded = false; tab.loading = false; tab.titleReady = false; tab.sleeping = true; tab.error = "";
                    saveSession(); changed(); positionPages();
                    reply(request, true, null);
                } catch (RuntimeException failure) { reply(request, null, "无法休眠此页"); }
            });
        } catch (RuntimeException unavailable) { sleepRequest = null; throw new IllegalStateException("无法休眠此页"); }
        main.postDelayed(() -> { if (request.equals(sleepRequest)) { sleepRequest = null; reply(request, null, "休眠操作超时"); } }, 4000);
    }
    private void scheduleAutoSleep() {
        main.postDelayed(new Runnable() {
            @Override public void run() {
                if (destroyed) return;
                try { autoSleepTick(); } finally { if (!destroyed) main.postDelayed(this, 30000); }
            }
        }, 30000);
    }
    private List<String> sleepAllowList() {
        Object value = settings.get("sleepAllow");
        if (value instanceof List<?> list) {
            List<String> result = new ArrayList<>();
            for (Object entry : list) if (entry instanceof String text) {
                String host = AutoSleep.domain(text);
                if (!host.isEmpty()) result.add(host);
            }
            return result;
        }
        return List.of();
    }
    private void autoSleepTick() {
        if (!foreground || destroyed || !Boolean.TRUE.equals(settings.get("autoSleep"))) return;
        Tab current = active();
        if (current == null || current.isPrivate || viewportState.protectedWindow || hasPrivateTabs()
                || sleepRequest != null || autoSleepBusy) return;
        long now = System.currentTimeMillis();
        int minutes = settings.get("autoSleepMinutes") instanceof Number ? ((Number) settings.get("autoSleepMinutes")).intValue() : AutoSleep.DEFAULT_MINUTES;
        List<String> allow = sleepAllowList();
        for (Tab tab : new ArrayList<>(tabs)) {
            if (autoSleepBusy || sleepRequest != null || !foreground || destroyed) break;
            if (tab == current) continue;
            if (AutoSleep.due(Boolean.TRUE.equals(settings.get("autoSleep")), foreground, false, tab.isPrivate, tab.pinned, tab.sleeping,
                    tab.loaded, tab.loading, tab.titleReady, tab.scriptBlocked, tab.error, tab.url, tab.view != null,
                    tab.lastActiveAt, now, minutes, allow)) {
                autoSleepTab(tab);
            }
        }
    }
    private void autoSleepTab(Tab tab) {
        WebView web = tab.view;
        String expected = tab.url;
        long document = tab.documentRevision;
        autoSleepBusy = true;
        try {
            web.evaluateJavascript(SLEEP_GUARD, raw -> {
                autoSleepBusy = false;
                if (destroyed || !"true".equals(raw)) { tab.lastActiveAt = System.currentTimeMillis(); return; }
                Tab current = active();
                boolean still = foreground && !viewportState.protectedWindow && !hasPrivateTabs() && current != null && !current.isPrivate
                        && tabs.contains(tab) && tab != current && tab.view == web && !tab.isPrivate && !tab.pinned && !HOME.equals(tab.url)
                        && tab.loaded && !tab.loading && tab.titleReady && !tab.scriptBlocked && tab.error.isEmpty() && SafeHttp.webUrl(tab.url)
                        && tab.url.equals(expected) && tab.documentRevision == document && tab.url.equals(web.getUrl());
                if (!still) { tab.lastActiveAt = System.currentTimeMillis(); return; }
                try {
                    disposePage(tab);
                    tab.loaded = false; tab.loading = false; tab.titleReady = false; tab.sleeping = true; tab.error = "";
                    saveSession(); changed(); positionPages();
                } catch (RuntimeException failure) { tab.lastActiveAt = System.currentTimeMillis(); }
            });
        } catch (RuntimeException unavailable) { autoSleepBusy = false; tab.lastActiveAt = System.currentTimeMillis(); }
    }
    private void searchSelection(JsonObject payload, String request) {
        Tab tab = regularPage(payload);
        if (selectionRequest != null) throw new IllegalStateException("正在读取选中文字");
        WebView web = tab.view;
        selectionRequest = request;
        try {
            web.evaluateJavascript("(window.getSelection&&window.getSelection().toString())||''", raw -> {
                if (destroyed || !request.equals(selectionRequest)) return;
                selectionRequest = null;
                if (tab != active() || !foreground || web != tab.view || !matchesPage(tab, payload)) {
                    reply(request, null, "网页已变化，请重试"); return;
                }
                String selected = "";
                try { selected = SafeHttp.JSON.fromJson(raw == null ? "\"\"" : raw, String.class); }
                catch (RuntimeException ignored) { }
                String query = SafeHttp.selectionQuery(selected);
                if (query.isEmpty()) { reply(request, null, "请先在网页中选中文字"); return; }
                try {
                    String url = SafeHttp.searchUrl(query, String.valueOf(settings.getOrDefault("searchEngine", "bing")),
                        String.valueOf(settings.getOrDefault("searchTemplate", "")));
                    recordSearchQuery(query, tab.isPrivate);
                    Tab next = newTab(false);
                    navigate(next, url);
                    reply(request, true, null);
                } catch (RuntimeException failure) { replyFailure(request,failure); }
            });
        } catch (RuntimeException unavailable) { selectionRequest = null; throw new IllegalStateException("无法读取选中文字"); }
        main.postDelayed(() -> {
            if (request.equals(selectionRequest)) { selectionRequest = null; reply(request, null, "读取选中文字超时"); }
        }, 4000);
    }
    private void savePage(JsonObject payload, String request) {
        Tab tab = regularPage(payload);
        if (documentPickerBusy()) throw new IllegalStateException("请先完成文件选择或保存");
        if (payload.has("viewport") && !hasBoolean(payload,"viewport")) throw new IllegalArgumentException("截图模式无效");
        String format = string(payload, "format", "");
        if (hasBoolean(payload,"viewport") && payload.get("viewport").getAsBoolean()) {
            if (!"png".equals(format)) throw new IllegalArgumentException("网页或格式无效");
            format = "png-viewport";
        }
        WebView web = tab.view;
        final String mode = format;
        pageSave.start(web, mode, () -> !destroyed && tab == active() && tab.view == web
                && matchesPage(tab, payload) && !tab.scriptBlocked && tab.titleReady,
            (ok, error) -> reply(request, ok, error));
    }
    private int downloadLimit() {
        Object value = settings.get("downloadLimit");
        return value instanceof Number ? ((Number) value).intValue() : 0;
    }
    private void finishVideo() {
        if (videoRoom==null || !videoRoom.active()) return;
        if (videoRoom.inPip()) { pipCover=true; ui.setVisibility(View.INVISIBLE); }
        videoRoom.close(); positionPages();
    }
    private void leavePage(Tab tab) {
        leavePage(tab, false);
    }
    private void leavePage(Tab tab, boolean preserveUpload) {
        if (tab != null && webUploads != null && !preserveUpload) webUploads.cancelDocument(tab.view);
        if (tab == null || !tab.id.equals(activeId)) return;
        if (translations != null) translations.cancel(tab.id,false);
        finishVideo();
        if (videoRequest!=null) { reply(videoRequest,null,null); videoRequest=null; }
        if (immersive) setImmersive(tab,false); else revealBars(tab);
        if (pendingSiteClear != null) pendingSiteClear.cancel();
        if (readerRequest != null) {
            reply(readerRequest,null,"网页已变化，请重新提取正文");
            readerRequest = null;
        }
        if (selectionRequest != null) {
            reply(selectionRequest,null,"网页已变化，请重新操作");
            selectionRequest = null;
        }
    }
    private boolean matchesPage(Tab tab, JsonObject payload) {
        return !destroyed && tab != null && tab.view != null && PageTools.matchesPage(tab,viewportState,tab.view.getUrl(),payload);
    }
    private Tab currentPage(JsonObject payload) {
        Tab tab = active();
        if (!foreground || !matchesPage(tab,payload)) throw new IllegalStateException("网页已变化或尚未就绪，请重试");
        return tab;
    }
    private Tab regularPage(JsonObject payload) {
        Tab tab = currentPage(payload);
        if (tab.isPrivate) throw new IllegalStateException("请在普通网页中操作");
        if (tab.scriptBlocked || !tab.titleReady) throw new IllegalStateException("网页尚未就绪，请稍后再试");
        return tab;
    }
    private void readArticle(JsonObject payload, String request) {
        Tab tab = regularPage(payload);
        if (readerRequest != null) throw new IllegalStateException("正在提取网页正文");
        if (readerProgram == null) {
            try (InputStream input = getAssets().open("reader.js")) {
                readerProgram = SafeHttp.text(SafeHttp.limited(input,64 * 1024));
            } catch (IOException unavailable) { throw new IllegalStateException("未能加载内置阅读器"); }
        }
        // The tools panel can hide the view; keep evaluating on the original attached document.
        WebView web = tab.view;
        readerRequest = request;
        try {
            web.evaluateJavascript(readerProgram,raw -> {
                if (destroyed || !request.equals(readerRequest)) return;
                readerRequest = null;
                if (tab != active() || !foreground || tab.isPrivate || tab.scriptBlocked || !tab.titleReady
                        || web != tab.view || !matchesPage(tab,payload)) {
                    reply(request,null,"网页已变化，请重新提取正文"); return;
                }
                reply(request,PageTools.article(raw),null);
            });
        } catch (RuntimeException unavailable) {
            readerRequest = null; throw new IllegalStateException("无法提取网页正文");
        }
        main.postDelayed(() -> {
            if (request.equals(readerRequest)) { readerRequest = null; reply(request,null,"提取网页正文超时"); }
        },15000);
    }
    private void translatePage(JsonObject payload, String request) {
        Tab tab = regularPage(payload);
        if (translations == null) {
            try (InputStream input = getAssets().open("translation-page.js")) {
                translations = new Translation(main,SafeHttp.text(SafeHttp.limited(input,64 * 1024)),() -> translationConfig);
            } catch (IOException unavailable) { throw new IllegalStateException("未能加载内置翻译器"); }
        }
        if (translationConfigLocked) throw new ActionErrors.Failure(ActionErrors.Code.VAULT_LOCKED,"翻译配置不可用");
        WebView web = tab.view;
        translations.command(tab.id,tab.url,tab.documentRevision,payload,
            (script,callback) -> web.evaluateJavascript(script,callback::accept),
            () -> foreground && tab == active() && tab.view == web && !tab.isPrivate && !tab.scriptBlocked && tab.titleReady && matchesPage(tab,payload),
            value -> reply(request,value,null), error -> replyFailure(request,error));
    }
    private void translationSettings(JsonObject payload, String request) {
        String operation = string(payload,"operation","");
        if (operation.equals("get")) { reply(request,translationConfig.publicValue(translationConfigLocked),null); return; }
        if (active() == null || active().isPrivate || translationConfigLocked || vaultKey == null) throw new IllegalStateException("请在普通标签页使用可用的本机加密配置");
        if (operation.equals("save")) {
            JsonObject input = payload.has("settings") && payload.get("settings").isJsonObject() ? payload.getAsJsonObject("settings") : null;
            TranslationConfig next = TranslationConfig.update(input,translationConfig);
            if (next.autoTranslate && !translationConfig.autoTranslate && !(hasBoolean(input,"confirmed") && input.get("confirmed").getAsBoolean())) throw new IllegalArgumentException("请先确认自动发送网页正文；AI 接口可能产生费用");
            try {
                String encoded = CredentialVault.encrypt(SafeHttp.JSON.toJson(next).getBytes(StandardCharsets.UTF_8),vaultKey);
                if (!preferences.edit().putString("translationConfig",encoded).commit()) throw new IllegalStateException();
            } catch (Exception unavailable) { throw new ActionErrors.Failure(ActionErrors.Code.SAVE_FAILED,"翻译配置加密保存失败，未修改配置",unavailable); }
            translationConfig = next; if (translations != null) translations.cancelAll();
            reply(request,next.publicValue(false),null); return;
        }
        if (!operation.equals("test")) throw new IllegalArgumentException("翻译配置操作无效");
        SafeHttp.requireNetwork();
        TranslationConfig service = translationConfig; Object route = SafeHttp.translationRoute(); long started = System.currentTimeMillis();
        operations.execute(() -> {
            boolean success;
            ActionErrors.Code failure = null;
            try { success = !new SafeHttp.TranslationRequest("Hello world.","zh-CN",route,service).execute().isBlank(); }
            catch (Exception unavailable) { success = false; failure = ActionErrors.classify(unavailable); }
            final boolean ok = success;
            final ActionErrors.Code failed = failure;
            main.post(() -> {
                if (destroyed) return;
                if (ok && translationConfig == service && route == SafeHttp.translationRoute()) reply(request,Map.of("ok",true,"elapsedMs",System.currentTimeMillis() - started),null);
                else {
                    ActionErrors.Code code = translationConfig != service ? ActionErrors.Code.STALE_DOCUMENT :
                        route != SafeHttp.translationRoute() ? ActionErrors.Code.NETWORK_BLOCKED :
                        failed != null && failed != ActionErrors.Code.OPERATION_FAILED ? failed : ActionErrors.Code.NETWORK_FAILED;
                    replyFailure(request,new ActionErrors.Failure(code,"连接测试失败，请检查接口地址、密钥、模型、额度或网络。测试未使用网页正文。"));
                }
            });
        });
    }
    private void showMoreMenu(JsonObject payload, String request) {
        if (moreMenu != null) { reply(request,null,null); return; }
        Tab tab = active(); long frame = viewportState.revision;
        final long bookmarksAtOpen = bookmarkRevision;
        if (payload.has("bookmarkRevision")) {
            JsonObject check = new JsonObject(); check.add("revision",payload.get("bookmarkRevision"));
            BrowserLibrary.checkRevision(check,bookmarkRevision);
        }
        if (tab == null || !viewportState.matches(payload,activeId) || !payload.has("items") || !payload.get("items").isJsonArray()) throw new IllegalArgumentException("菜单无效");
        JsonArray items = payload.getAsJsonArray("items");
        if (items.isEmpty() || items.size() > 24) throw new IllegalArgumentException("菜单项目无效");
        List<String> ids = new ArrayList<>(), labels = new ArrayList<>();
        for (JsonElement item : items) {
            if (!item.isJsonObject()) throw new IllegalArgumentException("菜单项目无效");
            String id = string(item.getAsJsonObject(),"id",""), label = string(item.getAsJsonObject(),"label","");
            if (!id.matches("[a-z-]{1,32}") || ids.contains(id) || label.isBlank() || label.length() > 80 || label.matches("(?s).*[\\x00-\\x1f\\x7f].*")) throw new IllegalArgumentException("菜单项目无效");
            ids.add(id); labels.add(label);
        }
        View anchor = new View(this); FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(1,1);
        float ratio = getResources().getDisplayMetrics().density;
        params.leftMargin = Math.max(0,Math.min(root.getWidth()-1,(int)(number(payload,"x",0)*ratio)));
        params.topMargin = Math.max(0,Math.min(root.getHeight()-1,(int)(number(payload,"y",0)*ratio)));
        root.addView(anchor,params);
        PopupMenu popup = new PopupMenu(this,anchor); moreMenu = popup;
        for (int index = 0; index < ids.size(); index++) popup.getMenu().add(0,index,index,labels.get(index));
        final String[] selected = {null};
        popup.setOnMenuItemClickListener(item -> { if (foreground && active() == tab && viewportState.revision == frame && (!payload.has("bookmarkRevision") || bookmarkRevision == bookmarksAtOpen)) selected[0] = ids.get(item.getItemId()); return true; });
        popup.setOnDismissListener(menu -> { if (moreMenu == popup) moreMenu = null; root.removeView(anchor); reply(request,foreground && active() == tab && viewportState.revision == frame && (!payload.has("bookmarkRevision") || bookmarkRevision == bookmarksAtOpen) ? selected[0] : null,null); });
        popup.show();
        main.postDelayed(() -> { if (moreMenu == popup) popup.dismiss(); },60000);
    }
    private static boolean siteClearAvailable() {
        try { return WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA); }
        catch (RuntimeException unavailable) { return false; }
    }
    private void clearSiteData(JsonObject payload, String request) {
        Tab tab = regularPage(payload);
        if (!siteClearAvailable()) throw new IllegalStateException("系统 WebView 不支持按站点清理，请更新后重试");
        if (pendingSiteClear != null || pendingInstall != null || pendingDebugging != null)
            throw new IllegalStateException("请先处理当前原生确认框");
        WebView web = tab.view;
        String domain = PageTools.clearDomain(tab);
        String details = "当前网页：" + SafeHttp.url(tab.url,false).host() + "\n\n将清除普通浏览中 " + domain
            + " 及其所有子域的 Cookie、登录信息、缓存和本地网站数据。其他标签页也可能退出登录。\n\n此操作不可撤销。";
        final boolean[] handled = {false};
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("清除站点数据？").setMessage(details)
            .setNegativeButton("取消",null)
            .setPositiveButton("清除",(d,w) -> {
                if (handled[0] || d != pendingSiteClear || !pendingSiteClear.isShowing()) return;
                handled[0] = true;
                if (destroyed || !foreground || ui == null || !UI_URL.equals(ui.getUrl()) || active() != tab
                        || tab.isPrivate || web != tab.view || !matchesPage(tab,payload) || tab.scriptBlocked || !tab.titleReady) {
                    reply(request,false,null); return;
                }
                try {
                    // Use the default profile only for a verified ordinary tab. Never fall back to a global purge.
                    WebStorageCompat.deleteBrowsingDataForSite(WebStorage.getInstance(),domain,() -> reply(request,true,null));
                } catch (RuntimeException unsupported) { reply(request,null,"系统 WebView 无法按站点清理，未执行全局清除"); }
            }).create();
        Runnable expire = dialog::cancel;
        dialog.setOnDismissListener(d -> {
            main.removeCallbacks(expire);
            if (pendingSiteClear == dialog) pendingSiteClear = null;
            if (!handled[0]) { handled[0] = true; reply(request,false,null); }
        });
        dialog.show(); pendingSiteClear = dialog;
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        main.postDelayed(expire,60000);
    }
    private void applyZoom(Tab tab) {
        tab.zoom = siteZoom.get(tab.url,tab.isPrivate);
        if (tab.view != null && tab.view.getSettings().getTextZoom() != tab.zoom) tab.view.getSettings().setTextZoom(tab.zoom);
    }
    private void setSiteZoom(Tab tab, JsonObject payload) {
        siteZoom.set(tab.url,tab.isPrivate,payload.get("zoom"));
        if (!tab.isPrivate) preferences.edit().putString("siteZoom",siteZoom.encode()).apply();
        // Apply changes (including eviction) to the entire group, without attaching lazy pages.
        for (Tab other : tabs) if (other.isPrivate == tab.isPrivate) applyZoom(other);
        changed();
    }
    private static void applyDesktopMode(Tab tab, boolean enabled) {
        WebSettings options = tab.view.getSettings();
        options.setUseWideViewPort(enabled || tab.mobileWide);
        options.setLoadWithOverviewMode(enabled || tab.mobileOverview);
        options.setUserAgentString(enabled ? PageTools.desktopAgent(tab.mobileAgent) : tab.mobileAgent);
        tab.desktopMode = enabled;
    }
    private void sendLink(Tab tab, boolean share) {
        String url = PageTools.shareableLink(tab);
        try {
            if (share) {
                Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,url);
                startActivity(Intent.createChooser(intent,"分享链接"));
            } else {
                ClipboardManager clipboard = getSystemService(ClipboardManager.class);
                if (clipboard == null) throw new IllegalStateException();
                clipboard.setPrimaryClip(ClipData.newPlainText("链接",url));
            }
        } catch (RuntimeException unavailable) { throw new IllegalStateException(share ? "无法打开系统分享面板" : "无法复制链接"); }
    }
    private static void clearFind(Tab tab) {
        if (tab == null || tab.find == null) return;
        tab.find.cancel(); tab.find = null;
        if (tab.view != null) { tab.view.setFindListener(null); tab.view.clearMatches(); }
    }
    private void findInPage(Tab tab, JsonObject payload) {
        if (tab.find == null) {
            WebView web = tab.view;
            String url = tab.url;
            long frame = viewportState.revision, document = tab.documentRevision;
            PageFind find = new PageFind() {
                @Override void start(String query) { web.findAllAsync(query); }
                @Override void advance(boolean forward) { web.findNext(forward); }
                @Override void result(String token, int active, int total) {
                    send(Map.of("type","findResult","tabId",tab.id,"token",token,"active",active,"total",total));
                }
            };
            tab.find = find;
            web.setFindListener((ordinal,count,done) -> {
                if (destroyed || tab.find != find || web != tab.view) return;
                if (active() != tab || frame != viewportState.revision || document != tab.documentRevision
                        || !url.equals(tab.url) || !url.equals(web.getUrl()) || !tab.error.isEmpty()) { clearFind(tab); return; }
                find.received(ordinal,count,done);
            });
        }
        tab.find.submit(payload);
    }
    private void invalidateViewport() {
        leavePage(active()); clearFind(active()); chromeFinding = false; viewportState.invalidate();
    }
    private String loadUserscriptRuntime() {
        try (InputStream input = getAssets().open("userscript-runtime.js")) {
            return SafeHttp.text(SafeHttp.limited(input,65536));
        } catch (IOException missing) { return ""; }
    }
    private void injectUserScripts(Tab tab, WebView web, String url) {
        if (tab.isPrivate || destroyed || userScripts == null || tab.view != web || HOME.equals(tab.url) || !tab.error.isEmpty() || tab.scriptBlocked
            || !url.equals(tab.url) || !url.equals(web.getUrl()) || UserScripts.safeTarget(url) == null) return;
        String program = userScripts.injection(url, tab.scriptNonces);
        if (!program.isEmpty()) web.evaluateJavascript(program,null);
        main.postDelayed(() -> pollUserScripts(tab, false), 600);
    }
    private void scheduleUserScriptPoll() {
        main.postDelayed(() -> {
            if (destroyed) return;
            if (userScripts != null && foreground) {
                Tab current = active();
                if (current != null && !current.isPrivate) pollUserScripts(current, true);
                long now = android.os.SystemClock.elapsedRealtime();
                if (now - lastBackgroundScriptPoll >= 15000) {
                    lastBackgroundScriptPoll = now;
                    for (Tab tab : new ArrayList<>(tabs)) if (tab != current && !tab.isPrivate) pollUserScripts(tab, false);
                }
            }
            scheduleUserScriptPoll();
        }, 1000);
    }
    private void pollUserScripts(Tab tab, boolean foregroundOnly) {
        if (destroyed || tab == null || tab.isPrivate || tab.view == null || tab.scriptNonces.isEmpty() || userScripts == null) return;
        if (foregroundOnly && (!foreground || tab != active())) return;
        if (tab.loading) return;
        WebView web = tab.view;
        long revision = tab.documentRevision;
        String url = tab.url;
        Map<String,String> reverse = new LinkedHashMap<>();
        for (Map.Entry<String,String> entry : tab.scriptNonces.entrySet()) reverse.put(entry.getValue(), entry.getKey());
        String program = UserScripts.pollProgram(tab.scriptNonces.values());
        if (program.isEmpty()) return;
        try {
            web.evaluateJavascript(program, raw -> {
                if (destroyed || raw == null || raw.length() > 3 * 1024 * 1024 || tab.view != web
                        || tab.documentRevision != revision || !tab.url.equals(url)) return;
                String decoded;
                try { decoded = SafeHttp.JSON.fromJson(raw, String.class); }
                catch (RuntimeException invalid) { return; }
                if (decoded == null || decoded.isEmpty() || decoded.equals("[]") || decoded.length() > 2 * 1024 * 1024) return;
                JsonElement parsed;
                try { parsed = SafeHttp.JSON.fromJson(decoded, JsonElement.class); }
                catch (RuntimeException invalid) { return; }
                if (parsed == null || !parsed.isJsonArray()) return;
                JsonArray list = parsed.getAsJsonArray();
                if (list.size() > reverse.size()) return;
                boolean commandsChanged = false, valuesChanged = false;
                for (JsonElement item : list) {
                    if (!item.isJsonArray() || item.getAsJsonArray().size() != 2) continue;
                    JsonArray pair = item.getAsJsonArray();
                    if (!pair.get(0).isJsonPrimitive() || !pair.get(0).getAsJsonPrimitive().isString()
                            || !pair.get(1).isJsonPrimitive() || !pair.get(1).getAsJsonPrimitive().isString()) continue;
                    String nonce = pair.get(0).getAsString(), payload = pair.get(1).getAsString();
                    String scriptId = reverse.get(nonce);
                    if (scriptId == null || !userScripts.enabled(scriptId)) continue;
                    UserScripts.PollResult result;
                    try { result = userScripts.applyPoll(scriptId, payload); }
                    catch (IOException storageError) {
                        if (!scriptValuesWarned) { scriptValuesWarned = true; toast("用户脚本数据未能保存；请检查本地存储或 8 MiB 上限"); }
                        continue;
                    }
                    if (result.changed) {
                        valuesChanged = true;
                        if (userScripts.valuesFailed() && !scriptValuesWarned) { scriptValuesWarned = true; toast("用户脚本数据未能保存；请检查本地存储或 8 MiB 上限"); }
                    }
                    if (result.commandsPresent) {
                        List<Map<String,Object>> commands = new ArrayList<>();
                        for (Map<String,String> command : result.commands) {
                            Map<String,Object> entry = new LinkedHashMap<>();
                            entry.put("id", scriptId + ":" + command.get("id")); entry.put("caption", command.get("caption"));
                            commands.add(entry);
                        }
                        if (commands.isEmpty()) tab.scriptCommands.remove(scriptId); else tab.scriptCommands.put(scriptId, commands);
                        commandsChanged = true;
                    }
                }
                if (valuesChanged) refreshAllStartScripts();
                if (commandsChanged) changed();
            });
        } catch (RuntimeException unavailable) { /* The page is navigating or its WebView is gone. */ }
    }
    private void refreshStartScripts(Tab tab) {
        if (tab == null) return;
        for (ScriptHandler handler : tab.startHandlers) { try { handler.remove(); } catch (RuntimeException ignored) {} }
        tab.startHandlers.clear();
        if (destroyed || tab.isPrivate || tab.view == null || userScripts == null) return;
        boolean supported;
        try { supported = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT); }
        catch (RuntimeException unavailable) { supported = false; }
        if (!supported) return;
        for (UserScripts.StartScript script : userScripts.startScripts(tab.scriptNonces)) {
            try {
                ScriptHandler handler = WebViewCompat.addDocumentStartJavaScript(tab.view, script.program, script.origins);
                tab.startHandlers.add(handler);
            } catch (RuntimeException unavailable) { /* Fall back to injection after the page finishes loading. */ }
        }
    }
    private void refreshAllStartScripts() {
        for (Tab tab : tabs) if (!tab.isPrivate && tab.view != null) refreshStartScripts(tab);
    }
    private void refreshAllUserScripts() {
        if (userScripts == null) return;
        for (Tab tab : tabs) {
            if (tab.isPrivate || tab.view == null) { tab.startHandlers.clear(); continue; }
            tab.scriptNonces.keySet().removeIf(id -> !userScripts.enabled(id));
            tab.scriptCommands.keySet().removeIf(id -> !userScripts.enabled(id));
            refreshStartScripts(tab);
        }
    }
    private static List<Map<String,Object>> scriptCommandsList(Tab tab) {
        List<Map<String,Object>> list = new ArrayList<>();
        for (List<Map<String,Object>> commands : tab.scriptCommands.values()) list.addAll(commands);
        return list;
    }
    private void runUserScriptCommand(JsonObject payload, String request) {
        Tab tab = regularPage(payload);
        Matcher matcher = Pattern.compile("^([0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}):(c[0-9]{1,3})$")
            .matcher(string(payload,"commandId",""));
        if (!matcher.matches()) throw new IllegalArgumentException("脚本命令无效");
        String scriptId = matcher.group(1), local = matcher.group(2);
        String nonce = tab.scriptNonces.get(scriptId);
        if (nonce == null || !userScripts.enabled(scriptId)) { reply(request,false,null); return; }
        String program = UserScripts.invokeProgram(nonce, local);
        WebView web = tab.view;
        long revision = tab.documentRevision;
        String url = tab.url;
        final boolean[] done = {false};
        main.postDelayed(() -> { if (!done[0]) { done[0] = true; reply(request,false,null); } }, 3000);
        try {
            web.evaluateJavascript(program, raw -> {
                if (done[0]) return;
                done[0] = true;
                boolean current = !destroyed && tab == active() && tab.view == web && tab.documentRevision == revision && tab.url.equals(url);
                reply(request, current && "true".equals(raw), null);
            });
        } catch (RuntimeException unavailable) {
            if (!done[0]) { done[0] = true; reply(request,false,null); }
        }
    }
    private static void disposePopup(Tab tab) {
        WebView popup = tab.popup; tab.popup = null;
        if (popup != null) { popup.stopLoading(); popup.destroy(); }
    }
    private void disposePage(Tab tab) {
        credentialSubmissions.clear(tab.id);
        if (tab.credentialHandler != null) { tab.credentialHandler.remove(); tab.credentialHandler = null; }
        tab.credentialBridge = false;
        leavePage(tab); clearFind(tab); disposePopup(tab);
        if (translations != null) translations.cancel(tab.id,true);
        for (ScriptHandler handler : tab.startHandlers) { try { handler.remove(); } catch (RuntimeException ignored) {} }
        tab.startHandlers.clear(); tab.scriptCommands.clear();
        WebView page = tab.view; tab.view = null;
        if (page != null) { root.removeView(page); page.stopLoading(); page.destroy(); }
    }
    private boolean hasPrivateTabs() {
        for (Tab tab : tabs) if (tab.isPrivate) return true;
        return false;
    }
    private Tab newTab(boolean isPrivate) {
        credentialSubmissions.clear(null);
        if (tabs.size() >= SessionState.TAB_LIMIT) throw new IllegalStateException("最多同时打开 40 个标签页");
        Tab tab = new Tab(); tab.isPrivate = isPrivate; tab.lastActiveAt = System.currentTimeMillis();
        if (isPrivate) {
            if (webDebuggingEnabled || pendingDebugging != null) throw new IllegalStateException("请先关闭 WebView 调试再使用无痕浏览");
            privateSession.begin();
            // Confirm isolation before accepting this tab, never navigate a default WebView on failure.
            try { attach(tab); }
            catch (RuntimeException failure) { if (!hasPrivateTabs()) privateSession.end(); throw failure; }
            tab.title = "无痕标签页";
            viewportState.protectedWindow = true;
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            ui.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        }
        tabs.add(tab); switchTab(tab.id); return tab;
    }
    private String reopenTab(JsonObject payload) {
        Tab tab = workspace.reopen(active(),string(payload,"tabId",""),next -> {
            try { loadExisting(next); }
            catch (RuntimeException failure) { disposePage(next); throw new IllegalStateException("无法恢复标签页，请稍后重试"); }
        });
        switchTab(tab.id);
        return tab.id;
    }
    private void navigate(Tab tab, String input) {
        String url = SafeHttp.normalize(input, String.valueOf(settings.get("searchEngine")), String.valueOf(settings.getOrDefault("searchTemplate","")));
        if (!url.equals(tab.url)) recordSearchQuery(input, tab.isPrivate);
        leavePage(tab); clearFind(tab); tab.url = url; tab.error = ""; tab.titleReady = false; tab.scriptBlocked = false;
        tab.topHost = HOME.equals(url) ? "" : AdBlock.domain(Uri.parse(url).getHost()); tab.blockedCount.set(0);
        if (HOME.equals(url)) { applyZoom(tab); if (tab.view != null) { tab.view.stopLoading(); tab.view.loadUrl("about:blank"); } tab.loading = false; tab.loaded = false; tab.title = tab.isPrivate ? "无痕标签页" : "新标签页"; viewportVisible = false; }
        else { tab.title = cleanTitle(null, url); tab.loaded = false; loadExisting(tab); }
        positionPages(); saveSession(); changed();
    }
    /** Restore/switch lazy pages without replacing their persisted title or rewriting the session mid-restore. */
    private void loadExisting(Tab tab) {
        if (HOME.equals(tab.url) || tab.loaded) return;
        if (proxy.blocked()) { tab.loading = false; tab.error = NetworkGuard.BLOCKED; return; }
        // A previous Activity's WebView route may still be installed. Wait for its replacement
        // instead of loading once here and again when the startup route is acknowledged.
        if (startupRoutePending) { tab.loading = true; return; }
        tab.sleeping = false;
        tab.topHost = AdBlock.domain(Uri.parse(tab.url).getHost());
        attach(tab); applyZoom(tab); tab.loaded = true; tab.loading = true; tab.titleReady = false; tab.scriptBlocked = false; tab.error = ""; tab.view.loadUrl(tab.url);
    }
    private void switchTab(String id) {
        Tab tab = tabById(id);
        Tab previous = active();
        if (previous != tab && webUploads != null) webUploads.cancel();
        if (previous != tab) credentialSubmissions.clear(null);
        if (moreMenu != null) moreMenu.dismiss();
        if (previous != null && !previous.id.equals(id)) { previous.lastActiveAt = System.currentTimeMillis(); pollUserScripts(previous, false); }
        invalidateViewport(); activeId = id; viewportVisible = false;
        loadExisting(tab); positionPages(); changed(); saveSession();
    }
    private void retirePrivateSession() {
        // The last private tab can be in the background: still require a new
        // committed UI without its title, even when the active ID did not change.
        invalidateViewport(); siteZoom.clearPrivate();
        if (!privateSession.end()) send(Map.of("type","toast","global",true,"message","部分无痕数据将在下次启动时重试清理"));
    }
    private boolean canReveal(WebView chrome, long frame) {
        return !destroyed && ui == chrome && viewportState.canReveal(frame, foreground, hasPrivateTabs());
    }
    private void normalFrameReady() {
        if (!viewportState.acknowledge(foreground, hasPrivateTabs())) return;
        WebView chrome = ui;
        chrome.postVisualStateCallback(viewportState.revision, new WebView.VisualStateCallback() {
            @Override public void onComplete(long frame) {
                if (!canReveal(chrome, frame)) return;
                // The visual callback guarantees the *next* draw contains the
                // committed DOM. Keep FLAG_SECURE through that draw as well.
                chrome.getViewTreeObserver().addOnDrawListener(new ViewTreeObserver.OnDrawListener() {
                    private boolean posted;
                    @Override public void onDraw() {
                        if (posted) return;
                        posted = true;
                        main.post(() -> {
                            ViewTreeObserver observer = chrome.getViewTreeObserver();
                            if (observer.isAlive()) observer.removeOnDrawListener(this);
                            if (!canReveal(chrome, frame)) return;
                            chrome.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_AUTO);
                            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
                            viewportState.protectedWindow = false;
                            changed();
                        });
                    }
                });
                chrome.invalidate();
            }
        });
    }
    private Tab lastNormalOr(Tab fallback) {
        for (Tab tab : tabs) if (!tab.isPrivate && tab.id.equals(lastNormalId)) return tab;
        return fallback;
    }
    private void closeTab(String id) {
        Tab tab = tabById(id); int index = tabs.indexOf(tab);
        workspace.remember(tab,index); tabs.remove(tab); disposePage(tab);
        boolean ended = tab.isPrivate && !hasPrivateTabs();
        if (ended) retirePrivateSession();
        if (tabs.isEmpty()) newTab(false);
        else if (id.equals(activeId)) {
            Tab adjacent = tabs.get(Math.max(0,index - 1));
            switchTab((ended ? lastNormalOr(adjacent) : adjacent).id);
        } else { positionPages(); saveSession(); changed(); }
    }
    private void closePrivateTabs() {
        if (!hasPrivateTabs()) return;
        for (Tab tab : new ArrayList<>(tabs)) if (tab.isPrivate) { tabs.remove(tab); disposePage(tab); }
        retirePrivateSession();
        if (tabs.isEmpty()) newTab(false);
        else if (active() == null) switchTab(lastNormalOr(tabs.get(0)).id);
        else { positionPages(); saveSession(); changed(); }
    }
    private void viewport(JsonObject payload) {
        double ratio = number(payload, "dpr", getResources().getDisplayMetrics().density); if (!Double.isFinite(ratio) || ratio < 0.5 || ratio > 6) ratio = getResources().getDisplayMetrics().density;
        viewportX = (int) Math.max(0, Math.min(20000, number(payload,"x",0) * ratio)); viewportY = (int) Math.max(0, Math.min(20000, number(payload,"y",0) * ratio)); viewportWidth = (int) Math.max(0, Math.min(20000, number(payload,"width",0) * ratio)); viewportHeight = (int) Math.max(0, Math.min(20000, number(payload,"height",0) * ratio));
        chromeOverlay = hasBoolean(payload,"overlay") && payload.get("overlay").getAsBoolean();
        chromeFinding = hasBoolean(payload,"finding") && payload.get("finding").getAsBoolean();
        viewportVisible = !chromeOverlay && hasBoolean(payload,"visible") && payload.get("visible").getAsBoolean();
        if (!viewportVisible || chromeFinding) revealBars(active());
        positionPages();
    }
    private void positionPages() {
        if (root == null || ui == null || destroyed) return;
        Tab current = active(); int width = Math.min(viewportWidth,Math.max(0,root.getWidth()-viewportX)), height = Math.min(viewportHeight,Math.max(0,root.getHeight()-viewportY));
        boolean promote = false;
        for (Tab tab : tabs) if (tab.view != null) {
            boolean show = !proxy.blocked() && foreground && tab == current && viewportVisible && !HOME.equals(tab.url) && tab.error.isEmpty() && width > 0 && height > 0;
            if (show) {
                FrameLayout.LayoutParams old = (FrameLayout.LayoutParams)tab.view.getLayoutParams();
                if (old.width != width || old.height != height || old.leftMargin != viewportX || old.topMargin != viewportY) { FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(width,height); params.leftMargin = viewportX; params.topMargin = viewportY; tab.view.setLayoutParams(params); }
                if (tab.view.getVisibility() != View.VISIBLE) tab.view.setVisibility(View.VISIBLE);
                promote = true;
            } else if (tab.view.getVisibility() != View.GONE) tab.view.setVisibility(View.GONE);
        }
        // Never reorder on every layout: bringToFront requests a layout itself and can otherwise form an endless loop.
        if (promote && current != null && current.view != null && root.getChildAt(root.getChildCount()-1) != current.view) { ui.bringToFront(); current.view.bringToFront(); }
        else if (!promote && root.getChildAt(root.getChildCount()-1) != ui) ui.bringToFront();
    }
    void pauseDownloads() { if (downloads != null) downloads.pauseAll(); }
    private void blockWorkers(boolean block) {
        android.webkit.ServiceWorkerController.getInstance().getServiceWorkerWebSettings().setBlockNetworkLoads(block);
        privateSession.blockWorkers(block);
    }
    void pauseNetworkPages() throws InterruptedException {
        java.util.concurrent.CountDownLatch stopped = new java.util.concurrent.CountDownLatch(1);
        runOnUiThread(() -> {
            if (!destroyed && proxy.blocked()) hideWebPages();
            stopped.countDown();
        });
        if (!stopped.await(4,java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("网页连接无法安全暂停");
    }
    void hideWebPages() {
        blockWorkers(true); viewportVisible = false;
        // Stop live page scripts and sockets, preserving only the tab metadata.
        for (Tab tab : tabs) {
            if (tab.view != null) {
                tab.view.getSettings().setBlockNetworkLoads(true);
                disposePage(tab);
            } else if (!tab.loading) continue;
            if (!HOME.equals(tab.url)) {
                tab.error = NetworkGuard.BLOCKED;
                tab.loading = false; tab.loaded = false; tab.titleReady = false;
            }
        }
        positionPages();
    }
    private void reload(Tab tab) {
        if (proxy.blocked()) { tab.loading = false; tab.error = NetworkGuard.BLOCKED; changed(); positionPages(); return; }
        if (!tab.loaded || tab.view == null) { loadExisting(tab); changed(); positionPages(); return; }
        leavePage(tab); clearFind(tab); tab.error = ""; tab.loading = true; tab.view.reload(); changed(); positionPages();
    }
    void reloadNetworkPages() {
        main.post(() -> {
            if (destroyed || proxy.blocked()) return;
            boolean startup = startupRoutePending;
            startupRoutePending = false;
            blockWorkers(false);
            Tab current = active();
            for (Tab tab : tabs) {
                if (tab.view != null) tab.view.getSettings().setBlockNetworkLoads(false);
                if (HOME.equals(tab.url) || proxy.blocked()) continue;
                if (tab.loaded && tab.view != null) reload(tab);
                else if ((startup && tab.loading) || NetworkGuard.BLOCKED.equals(tab.error)) {
                    tab.loading = false;
                    if (tab == current) loadExisting(tab);
                }
            }
            changed(); positionPages();
        });
    }
    Proxy proxyForDownloads() { return proxy.downloadProxy(); }
    int downloadConnections() { return connectionCount; }
    void changed() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(this::changed); return; }
        if (destroyed || changeQueued) return; changeQueued = true;
        main.postDelayed(() -> { changeQueued = false; if (!destroyed) send(Map.of("type","snapshot","data",snapshot())); }, 50);
    }
    // 下载进度、暂停与完成等只影响下载列表：合并到同一 50ms 节奏，只发下载增量，不重发整份快照。
    void downloadsChanged() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(this::downloadsChanged); return; }
        if (destroyed || !ready || downloads == null) return;
        if (downloadsQueued) { return; }
        downloadsQueued = true;
        long now = android.os.SystemClock.elapsedRealtime();
        long delay = Math.max(0L, 50L - (now - lastDownloadsSent));
        main.postDelayed(() -> {
            downloadsQueued = false;
            lastDownloadsSent = android.os.SystemClock.elapsedRealtime();
            if (!destroyed && ready && downloads != null) send(Map.of("type","downloads","data",downloads.snapshot()));
        }, delay);
    }
    private void send(Object message) {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post(() -> send(message)); return; }
        if (destroyed || ui == null || !ready) return;
        try {
            sender.execute(() -> {
                final String call;
                try {
                    // 保持既有桥接格式：参数是一个 JSON 字符串，界面侧用 JSON.parse 读取（比内联对象字面量解析快得多）。
                    call = "window.micaReceive&&window.micaReceive(" + SafeHttp.JSON.toJson(SafeHttp.JSON.toJson(message)) + ")";
                } catch (Throwable failure) { return; }
                main.post(() -> {
                    if (destroyed || ui == null || !ready) return;
                    ui.evaluateJavascript(call, null);
                });
            });
        } catch (RuntimeException stopped) { /* Activity 正在销毁 */ }
    }
    void toast(String message) { send(Map.of("type","toast","message",message == null ? "操作未完成" : message)); }
    // 推送快照只在对应修订号变化时才携带大数组；界面按修订号保留上一份（invoke("snapshot") 始终返回完整快照）。
    private long sentBookmarkRevision = -1, sentHistoryRevision = -1, sentSearchQueryRevision = -1;
    private long sentCredentialRevision = -1;
    private boolean sentCredentialLocked;
    private Map<String,Object> buildIdentity;
    private Map<String,Object> runtimeIdentity = Map.of();
    private Map<String,Object> snapshot() { return buildSnapshot(false); }
    private Map<String,Object> buildSnapshot(boolean full) {
        requireLocalState();
        Map<String,Object> result = new LinkedHashMap<>(); result.put("platform","android"); result.put("version",BuildConfig.VERSION_NAME);
        result.put("build",buildIdentity); result.put("runtime",runtimeIdentity);
        result.put("downloadCapabilities",Map.of("maxItems",200,"maxBatch",100,"commands",List.of("pause","resume","retry","removeCompleted")));
        result.put("privateAvailable", privateSession.available()); result.put("adBlock",adFilter.snapshot());
        result.put("siteClearAvailable",siteClearAvailable());
        result.put("viewportRevision", viewportState.revision);
        result.put("canReopen", workspace.canReopen(active()));
        result.put("privateExitPending", viewportState.protectedWindow && !hasPrivateTabs());
        List<Map<String,Object>> values = new ArrayList<>();
        for (Tab tab : tabs) {
            Map<String,Object> value = new LinkedHashMap<>();
            value.put("isPrivate",tab.isPrivate); value.put("pausedHost",tab.pausedHost); value.put("blockedCount",tab.blockedCount.get());
            value.put("pinned",tab.pinned); value.put("sleeping",tab.sleeping && !tab.isPrivate && !HOME.equals(tab.url)); value.put("zoom",tab.zoom); value.put("desktopMode",tab.desktopMode); value.put("documentRevision",tab.documentRevision);
            value.put("scriptCommands", scriptCommandsList(tab));
            value.put("id",tab.id); value.put("title",tab.title); value.put("url",tab.url); value.put("loading",tab.loading);
            value.put("canGoBack",tab.view != null && tab.view.canGoBack()); value.put("canGoForward",tab.view != null && tab.view.canGoForward());
            if (!tab.error.isEmpty()) value.put("error",tab.error);
            values.add(value);
        }
        result.put("bookmarkRevision",bookmarkRevision); result.put("historyRevision",historyRevision); result.put("searchQueryRevision",searchQueryRevision); result.put("credentialRevision",credentialRevision); result.put("credentialsLocked",credentialsLocked);
        if (full || sentCredentialRevision != credentialRevision || sentCredentialLocked != credentialsLocked) {
            result.put("credentials",credentialSummaries.snapshot(credentials,credentialRevision,credentialsLocked));
            sentCredentialRevision = credentialRevision; sentCredentialLocked = credentialsLocked;
        }
        result.put("tabs",values); result.put("activeId",activeId == null ? "" : activeId);
        if (full || sentBookmarkRevision != bookmarkRevision) { result.put("bookmarks", new ArrayList<>(bookmarks)); sentBookmarkRevision = bookmarkRevision; }
        if (full || sentHistoryRevision != historyRevision) { result.put("history", new ArrayList<>(history)); sentHistoryRevision = historyRevision; }
        if (full || sentSearchQueryRevision != searchQueryRevision) { result.put("searchQueries", new ArrayList<>(searchQueries)); sentSearchQueryRevision = searchQueryRevision; }
        result.put("downloads", downloads == null ? List.of() : downloads.snapshot()); result.put("scripts",userScripts == null ? List.of() : userScripts.snapshot());
        List<Map<String,Object>> summaries = new ArrayList<>(); for (MicaProxy.Profile profile : profiles) summaries.add(profile.summary()); result.put("profiles",summaries); result.put("proxy",proxy == null ? Map.of("enabled",false,"status","未连接","coreAvailable",false) : proxy.snapshot()); result.put("settings",new LinkedHashMap<>(settings)); return result;
    }
    private final class AndroidBridge {
        @JavascriptInterface public void postMessage(String raw) {
            if (raw == null || raw.length() > 3 * 1024 * 1024 || destroyed) return;
            main.post(() -> {
                String requestId = null;
                try {
                    if (ui == null || !UI_URL.equals(ui.getUrl())) throw new IllegalStateException("请求来源无效");
                    ready = true;
                    JsonObject message = SafeHttp.JSON.fromJson(raw, JsonObject.class); requestId = string(message,"requestId",""); String action = string(message,"action","");
                    if (!requestId.matches("r[0-9]{1,12}") || action.length() > 40) throw new IllegalArgumentException("请求格式无效");
                    JsonObject payload = message.has("payload") && message.get("payload").isJsonObject() ? message.getAsJsonObject("payload") : new JsonObject(); final String id = requestId;
                    requireLocalState();
                    if ((action.equals("viewport") || action.equals("normalFrameReady")) && !viewportState.matches(payload, activeId)) {
                        reply(id,null,null); return; // Drop late layout messages without a user-visible error.
                    } else if (action.equals("stopFind")) {
                        String token = PageFind.token(payload);
                        Tab tab = active();
                        if (matchesPage(tab,payload) && tab.find != null && tab.find.matches(token)) clearFind(tab);
                        reply(id,null,null); return; // Late cleanups cannot stop a newer query or a different page.
                    }
                    if (payload.has("tabId") && !activeId.equals(string(payload,"tabId",""))) throw new ActionErrors.Failure(ActionErrors.Code.STALE_DOCUMENT,"标签页已切换，请重新操作");
                    if (active().isPrivate && List.of("bookmark","removeBookmark","removeBookmarks","moveBookmarks","editBookmark","pickBookmarkFile","importBookmarks","exportBookmarks","removeHistory","clearHistory","removeSearchQuery","removeSearchQueries","clearSearchQueries","saveCredential","removeCredential","importCredentialCsv","exportBackup","pickBackupFile","previewBackup","applyBackup","cancelBackup","download","setAdBlock").contains(action))
                        throw new IllegalStateException("请切换到普通标签页后再管理收藏、历史、下载或过滤规则");
                    if (action.equals("settings") && viewportState.protectedWindow && hasBoolean(payload,"webDebugging") && payload.get("webDebugging").getAsBoolean())
                        throw new IllegalStateException("请等待无痕页完全关闭后再启用 WebView 调试");
                    if (action.equals("readArticle")) {
                        readArticle(payload,id);
                    } else if (action.equals("translatePage")) {
                        translatePage(payload,id);
                    } else if (action.equals("translationSettings")) {
                        translationSettings(payload,id);
                    } else if (action.equals("showMoreMenu")) {
                        showMoreMenu(payload,id);
                    } else if (action.equals("credentialSubmission")) {
                        credentialSubmission(payload,id);
                    } else if (action.equals("clearSiteData")) {
                        clearSiteData(payload,id);
                    } else if (action.equals("videoControl")) {
                        videoControl(payload,id);
                    } else if (action.equals("savePage")) {
                        savePage(payload,id);
                    } else if (action.equals("sleepTab")) {
                        sleepTab(payload,id);
                    } else if (action.equals("searchSelection")) {
                        searchSelection(payload,id);
                    } else if (action.equals("credentialHint")) {
                        credentialHintAsync(payload,id);
                    } else if (action.equals("fillCredential")) {
                        fillCredentialAsync(payload,id);
                    } else if (action.equals("captureCredential")) {
                        captureCredentialAsync(payload,id);
                    } else if (action.equals("importCredentialCsv")) {
                        chooseCredentialCsv(payload,id);
                    } else if (action.equals("exportBackup")) {
                        exportBackupAsync(payload,id);
                    } else if (action.equals("pickBackupFile")) {
                        pickBackupFileAsync(payload,id);
                    } else if (action.equals("previewBackup")) {
                        previewBackupAsync(payload,id);
                    } else if (action.equals("applyBackup")) {
                        applyBackupAsync(payload,id);
                    } else if (action.equals("runUserScriptCommand")) {
                        runUserScriptCommand(payload,id);
                    } else if (action.equals("pickWallpaper")) {
                        chooseWallpaper(payload,id);
                    } else if (action.equals("pickBookmarkFile") || action.equals("exportBookmarks")) {
                        BrowserLibrary.checkRevision(payload,bookmarkRevision);
                        chooseBookmarkFile(action.equals("exportBookmarks"),id);
                    } else if (action.equals("installUserScript")) {
                        confirmUserScriptInstall(string(payload,"source",""),id);
                    } else if (action.equals("settings") && payload.has("dns") && !(hasBoolean(payload,"webDebugging") && payload.get("webDebugging").getAsBoolean())) {
                        JsonObject rest = payload.deepCopy(); rest.remove("dns");
                        if (rest.size() > 0) updateSettings(rest);
                        if (!payload.get("dns").isJsonPrimitive() || !payload.get("dns").getAsJsonPrimitive().isString())
                            throw new IllegalArgumentException("自定义 DNS 地址无效");
                        final String targetDns = String.join(",",SafeHttp.dnsServers(payload.get("dns").getAsString().trim()));
                        applyDnsAsync(targetDns,id);
                    } else if (action.equals("settings") && hasBoolean(payload,"webDebugging") && payload.get("webDebugging").getAsBoolean()) {
                        updateSettings(payload); confirmWebDebugging(id);
                    } else if (action.equals("cancelProxyConnection")) {
                        if (!proxy.cancelPendingConnection()) reply(id,null,null);
                        else operations.execute(() -> { try { proxy.finishCancelledConnection(); reply(id,null,null); } catch (Throwable error) { replyFailure(id,error); } });
                    } else if (List.of("download","importProfile","removeProfile","connectProxy","disconnectProxy","selectNode","checkUpdate","checkNetworkPrivacy").contains(action)) {
                        if (action.equals("download")) requestNotifications();
                        if (action.equals("disconnectProxy")) proxy.cancelConnection();
                        // Capture before queueing: a later disconnect invalidates even work that hasn't started.
                        long generation = proxy.connectionGeneration();
                        boolean connection = action.equals("connectProxy") || action.equals("selectNode");
                        if (connection) proxy.queueConnection();
                        try {
                            operations.execute(() -> { try { Object value = asyncDispatch(action,payload,generation); reply(id,value,null); } catch (Throwable error) { replyFailure(id,error); } finally { if (connection) proxy.finishConnection(); } });
                        } catch (RuntimeException error) { if (connection) proxy.finishConnection(); throw error; }
                    } else reply(requestId, dispatch(action,payload), null);
                } catch (Throwable error) { if (requestId != null) replyFailure(requestId,error); }
            });
        }
    }
    private void reply(String id, Object result, String error) { Map<String,Object> response = new LinkedHashMap<>(); response.put("requestId",id); if (error == null) response.put("result",result); else response.put("error",ActionErrors.encode(error)); send(response); }
    private void replyFailure(String id, Throwable error) { send(Map.of("requestId",id,"error",ActionErrors.encode(error))); }
    // Management document pickers are separate from page uploads. Web pages
    // receive only the files explicitly selected for their own live document.
    private static final int BOOKMARK_DOCUMENT = 6104, WALLPAPER_DOCUMENT = 6105, BACKUP_DOCUMENT = 6108, CREDENTIAL_DOCUMENT = 6109;
    private int pickerCode;
    private String pickerRequest, pickerTab;
    private boolean documentPickerBusy() { return pickerRequest != null || pageSave.busy() || webUploads.busy(); }
    private long pickerRevision, pickerStarted;
    private long bookmarkPickerDocument;
    private String bookmarkPickerUrl = "";
    private boolean bookmarksWriteBlocked;
    private long credentialPickerDocument;
    private String credentialPickerUrl;
    private boolean pickerExport, pickerBackupEncrypted;
    private String pickerBackupPassphrase = "", pickerBackupStartSettings = "", pickerBackupCategories = "";
    private final BackupStore.Selection backupSelection = new BackupStore.Selection();
    private void chooseCredentialCsv(JsonObject payload, String request) {
        BrowserLibrary.checkRevision(payload,credentialRevision);
        if (credentialsLocked || vaultKey == null) throw new ActionErrors.Failure(ActionErrors.Code.VAULT_LOCKED,"密码本已锁定，未导入任何记录");
        if (documentPickerBusy() || credentialImportBusy || !foreground) throw new IllegalStateException("请先完成文件选择或密码导入");
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*").putExtra(Intent.EXTRA_LOCAL_ONLY,true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        pickerRequest = request; pickerCode = CREDENTIAL_DOCUMENT; pickerTab = activeId;
        pickerRevision = credentialRevision; pickerStarted = android.os.SystemClock.elapsedRealtime();
        credentialPickerDocument = active().documentRevision;
        credentialPickerUrl = active().url;
        credentialImportBusy = true;
        try { startActivityForResult(intent,CREDENTIAL_DOCUMENT); }
        catch (RuntimeException unavailable) { pickerRequest = null; credentialImportBusy = false; throw new ActionErrors.Failure(ActionErrors.Code.BRIDGE_UNAVAILABLE,"无法打开系统文件选择器",unavailable); }
    }
    private boolean credentialImportCurrent(String tab, long revision, long started) {
        return !destroyed && foreground && active() != null && !active().isPrivate && tab.equals(activeId)
            && active().documentRevision == credentialPickerDocument && active().url.equals(credentialPickerUrl)
            && !credentialsLocked && vaultKey != null && credentialRevision == revision
            && android.os.SystemClock.elapsedRealtime() - started < 300000L;
    }
    private void readCredentialCsv(String request, Uri target) {
        final String tab = pickerTab;
        final long revision = pickerRevision, started = pickerStarted;
        if (!credentialImportCurrent(tab,revision,started)) {
            credentialImportBusy = false; replyFailure(request,new ActionErrors.Failure(ActionErrors.Code.STALE_DOCUMENT,"标签页或密码本已变化，请重新导入")); return;
        }
        final List<Map<String,Object>> current = new ArrayList<>(credentials);
        operations.execute(() -> {
            final CredentialCsv.Plan plan;
            try (InputStream input = getContentResolver().openInputStream(target)) {
                if (input == null) throw new IOException();
                plan = CredentialCsv.plan(SafeHttp.limited(input,CredentialCsv.MAX_BYTES),current,System.currentTimeMillis());
            } catch (Exception invalid) {
                main.post(() -> { credentialImportBusy = false;
                    ActionErrors.Code code = ActionErrors.classify(invalid);
                    replyFailure(request,new ActionErrors.Failure(code == ActionErrors.Code.OPERATION_FAILED ? ActionErrors.Code.INVALID_INPUT : code,
                        "无法读取密码 CSV，请重新选择本机 UTF-8 文件",invalid)); });
                return;
            }
            main.post(() -> {
                if (!credentialImportCurrent(tab,revision,started)) {
                    credentialImportBusy = false; plan.rows.clear(); replyFailure(request,new ActionErrors.Failure(ActionErrors.Code.STALE_DOCUMENT,"标签页或密码本已变化，请重新导入")); return;
                }
                final boolean[] replied = { false };
                AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("导入密码")
                    .setMessage(plan.summary() + "\n\n同一网站来源、同一用户名的已有记录不会覆盖；冲突密码保留本机值。确认后使用系统加密保存。CSV 本身是明文，请在导入后妥善删除或保管。")
                    .setNegativeButton(plan.counts.get("added") > 0 ? "取消" : "关闭",(d,w) -> {
                        replied[0] = true; reply(request,plan.counts.get("added") == 0 ? plan.counts : null,null);
                    });
                if (plan.counts.get("added") > 0) builder.setPositiveButton("导入并加密保存",(d,w) -> {
                    replied[0] = true;
                    try {
                        if (!credentialImportCurrent(tab,revision,started)) throw new ActionErrors.Failure(ActionErrors.Code.STALE_DOCUMENT,"标签页或密码本已变化，请重新导入");
                        persistCredentials(plan.rows);
                        credentials.clear(); credentials.addAll(plan.rows); credentialRevision++; changed();
                        reply(request,plan.counts,null);
                    } catch (Exception failed) { replyFailure(request,failed); }
                });
                AlertDialog dialog = builder.create(); credentialImportDialog = dialog;
                dialog.setOnDismissListener(d -> {
                    if (credentialImportDialog == dialog) credentialImportDialog = null;
                    credentialImportBusy = false; plan.rows.clear();
                    if (!replied[0]) reply(request,null,null);
                });
                dialog.show();
            });
        });
    }
    private void chooseWallpaper(JsonObject payload, String request) {
        Tab tab = active();
        if (tab == null || !PageTools.wallpaperHome(tab,string(payload,"tabId",""),tab.documentRevision))
            throw new IllegalStateException("请在当前普通首页选择壁纸");
        if (documentPickerBusy() || !foreground) throw new IllegalStateException("请先完成文件选择");
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("image/*").putExtra(Intent.EXTRA_LOCAL_ONLY,true).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        pickerRequest = request; pickerCode = WALLPAPER_DOCUMENT; pickerTab = tab.id;
        pickerRevision = tab.documentRevision; pickerStarted = android.os.SystemClock.elapsedRealtime();
        try { startActivityForResult(intent,WALLPAPER_DOCUMENT); }
        catch (RuntimeException unavailable) { pickerRequest = null; throw new IllegalStateException("无法打开系统图片选择器"); }
    }
    private void decodeWallpaper(String request, Uri target) {
        String tabId = pickerTab;
        long document = pickerRevision, started = pickerStarted, frame = viewportState.revision;
        operations.execute(() -> {
            String encoded;
            try (InputStream input = getContentResolver().openInputStream(target)) {
                encoded = PageImages.wallpaper(input);
            } catch (Exception | OutOfMemoryError invalid) {
                reply(request,null,"请选择 12 MiB、6400 万像素以内的本机静态图片（JPEG、PNG、WebP 等）"); return;
            }
            main.post(() -> {
                if (destroyed) return;
                if (frame != viewportState.revision || !PageTools.wallpaperHome(active(),tabId,document)
                        || android.os.SystemClock.elapsedRealtime() - started >= 300000L) {
                    reply(request,null,"首页已变化或选择已超时，请重新选择"); return;
                }
                reply(request,encoded,null);
            });
        });
    }
    private static boolean knownBackupCategory(JsonArray categories) {
        for (JsonElement el : categories)
            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString() && BackupStore.CATEGORIES.contains(el.getAsString())) return true;
        return false;
    }
    private void exportBackupAsync(JsonObject payload, String request) {
        boolean encrypted = payload.has("encrypted") && payload.get("encrypted").isJsonPrimitive() && payload.get("encrypted").getAsBoolean();
        String pass = encrypted ? BackupStore.checkPassphrase(string(payload,"passphrase","")) : "";
        if (encrypted && credentialsLocked) throw new IllegalStateException("密码本已锁定，无法导出完整备份；可先导出不含密码的普通备份");
        JsonArray exportCategories = payload.has("categories") && payload.get("categories").isJsonArray() ? payload.getAsJsonArray("categories") : null;
        if (exportCategories != null && !knownBackupCategory(exportCategories)) throw new IllegalStateException("请至少选择一类要导出的数据");
        if (documentPickerBusy() || !foreground) throw new IllegalStateException("请先完成文件选择");
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE,BackupStore.filename(encrypted));
        pickerCode = BACKUP_DOCUMENT; pickerRequest = request; pickerTab = activeId; pickerRevision = bookmarkRevision;
        pickerStarted = android.os.SystemClock.elapsedRealtime(); pickerExport = true;
        pickerBackupEncrypted = encrypted; pickerBackupPassphrase = pass;
        pickerBackupStartSettings = payload.has("startSettings") && payload.get("startSettings").isJsonObject()
            ? payload.getAsJsonObject("startSettings").toString() : "";
        pickerBackupCategories = exportCategories == null ? "" : exportCategories.toString();
        try { startActivityForResult(intent, BACKUP_DOCUMENT); }
        catch (RuntimeException ex) { pickerRequest = null; pickerBackupPassphrase = ""; pickerBackupCategories = ""; throw new IllegalStateException("无法打开系统文件选择器"); }
    }
    private void pickBackupFileAsync(JsonObject payload, String request) {
        if (documentPickerBusy() || !foreground) throw new IllegalStateException("请先完成文件选择");
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        pickerCode = BACKUP_DOCUMENT; pickerRequest = request; pickerTab = activeId; pickerRevision = bookmarkRevision;
        pickerStarted = android.os.SystemClock.elapsedRealtime(); pickerExport = false; pickerBackupEncrypted = false;
        pickerBackupPassphrase = ""; pickerBackupStartSettings = ""; pickerBackupCategories = "";
        try { startActivityForResult(intent, BACKUP_DOCUMENT); }
        catch (RuntimeException ex) { pickerRequest = null; throw new IllegalStateException("无法打开系统文件选择器"); }
    }
    // 0.8.1：备份导出、预览与恢复先在主线程截取内存副本，重活（JSON 树、读取脚本文件、口令派生、
    // 合并、编码与文件写入）全部放在 operations 线程；主线程只在成功后替换内存并给出回执。
    private static final class BackupSnapshot {
        final String version;
        final List<Map<String,Object>> bookmarks, history, searchQueries, credentials, scripts;
        final Map<String,Object> settings;
        BackupSnapshot(String version, List<Map<String,Object>> bookmarks, List<Map<String,Object>> history,
                       List<Map<String,Object>> searchQueries, List<Map<String,Object>> credentials,
                       List<Map<String,Object>> scripts, Map<String,Object> settings) {
            this.version = version; this.bookmarks = bookmarks; this.history = history; this.searchQueries = searchQueries;
            this.credentials = credentials; this.scripts = scripts; this.settings = settings;
        }
    }
    private BackupSnapshot captureBackupSnapshot() {
        return new BackupSnapshot(BuildConfig.VERSION_NAME, new ArrayList<>(bookmarks), new ArrayList<>(history),
            new ArrayList<>(searchQueries), new ArrayList<>(credentials),
            userScripts == null ? new ArrayList<>() : userScripts.snapshot(), new LinkedHashMap<>(settings));
    }
    private JsonObject backupDocument(BackupSnapshot snapshot, String startJson, boolean encrypted, String categoriesJson) {
        JsonArray categories = null;
        if (categoriesJson != null && !categoriesJson.isEmpty()) {
            try { categories = SafeHttp.JSON.fromJson(categoriesJson, JsonArray.class); } catch (Exception ignored) {}
        }
        JsonObject doc = new JsonObject();
        doc.addProperty("version", snapshot.version);
        doc.addProperty("exported", System.currentTimeMillis());
        doc.add("bookmarks", BackupStore.pickedForExport(categories,"bookmarks") ? SafeHttp.JSON.toJsonTree(snapshot.bookmarks) : new JsonArray());
        doc.add("history", BackupStore.pickedForExport(categories,"history") ? SafeHttp.JSON.toJsonTree(snapshot.history) : new JsonArray());
        doc.add("searchQueries", BackupStore.pickedForExport(categories,"searchQueries") ? SafeHttp.JSON.toJsonTree(snapshot.searchQueries) : new JsonArray());
        doc.add("credentials", encrypted && !credentialsLocked && BackupStore.pickedForExport(categories,"credentials")
            ? SafeHttp.JSON.toJsonTree(snapshot.credentials) : new JsonArray());
        JsonArray scripts = new JsonArray();
        if (BackupStore.pickedForExport(categories,"scripts")) {
            File file = new File(getFilesDir(),"userscripts.json");
            if (file.isFile() && file.length() <= UserScripts.STORAGE_LIMIT) {
                try (java.io.Reader reader = new java.io.FileReader(file,StandardCharsets.UTF_8)) {
                    JsonArray stored = SafeHttp.JSON.fromJson(reader,JsonArray.class);
                    if (stored != null) scripts = stored;
                } catch (Exception ignored) {}
            }
        }
        doc.add("scripts",scripts);
        doc.add("settings",BackupStore.pickedForExport(categories,"settings") ? SafeHttp.JSON.toJsonTree(snapshot.settings) : new JsonObject());
        if (BackupStore.pickedForExport(categories,"startSettings") && startJson != null && !startJson.isEmpty()) {
            try { doc.add("startSettings",SafeHttp.JSON.fromJson(startJson,JsonObject.class)); } catch (Exception ignored) {}
        }
        return doc;
    }
    private JsonObject currentBackupDoc(BackupSnapshot snapshot) {
        JsonObject current = new JsonObject();
        current.add("bookmarks",SafeHttp.JSON.toJsonTree(snapshot.bookmarks));
        current.add("history",SafeHttp.JSON.toJsonTree(snapshot.history));
        current.add("searchQueries",SafeHttp.JSON.toJsonTree(snapshot.searchQueries));
        current.add("credentials",SafeHttp.JSON.toJsonTree(snapshot.credentials));
        current.add("scripts",SafeHttp.JSON.toJsonTree(snapshot.scripts));
        return current;
    }
    private void previewBackupAsync(JsonObject payload, String request) {
        String token = string(payload,"token",""), pass = string(payload,"passphrase","");
        final BackupSnapshot snapshot = captureBackupSnapshot();
        operations.execute(() -> {
            try {
                String raw;
                synchronized (backupSelection) { raw = backupSelection.take(token,false,System.currentTimeMillis()); }
                JsonObject preview = BackupStore.parseBackup(raw,pass.isEmpty() ? null : pass);
                JsonObject data = preview.getAsJsonObject("data");
                JsonObject current = currentBackupDoc(snapshot);
                JsonObject out = new JsonObject();
                out.addProperty("token",token); out.addProperty("encrypted",preview.get("encrypted").getAsBoolean());
                out.addProperty("exported",preview.get("exported").getAsLong());
                out.addProperty("version", data.has("version") && data.get("version").isJsonPrimitive() ? data.get("version").getAsString() : "");
                out.add("counts",preview.getAsJsonObject("counts"));
                out.add("diff", BackupStore.previewDiff(current, data));
                reply(request,out,null);
            } catch (Throwable failure) { replyFailure(request,failure); }
        });
    }
    private void applyBackupAsync(JsonObject payload, String request) {
        if (bookmarksWriteBlocked) throw new ActionErrors.Failure(ActionErrors.Code.ROLLBACK_FAILED,"请先核对收藏存储");
        String token = string(payload,"token",""), pass = string(payload,"passphrase","");
        JsonArray categories = payload.has("categories") && payload.get("categories").isJsonArray() ? payload.getAsJsonArray("categories") : null;
        final BackupSnapshot snapshot = captureBackupSnapshot();
        final long expectBookmarks = bookmarkRevision, expectHistory = historyRevision, expectQueries = searchQueryRevision, expectCredentials = credentialRevision;
        operations.execute(() -> {
            JsonObject data;
            try {
                String raw;
                synchronized (backupSelection) { raw = backupSelection.take(token,true,System.currentTimeMillis()); }
                data = BackupStore.parseBackup(raw,pass.isEmpty() ? null : pass).getAsJsonObject("data");
            } catch (Throwable failure) { replyFailure(request,failure); return; }
            try {
                JsonObject merged = BackupStore.mergeBackup(currentBackupDoc(snapshot),data,categories);
                applyBackupPlanned(request,merged,categories,expectBookmarks,expectHistory,expectQueries,expectCredentials);
            } catch (Throwable failure) { replyFailure(request,failure); }
        });
    }
    private void failPlanned(JsonObject added, JsonObject skipped, JsonObject errors, String key, ActionErrors.Code code) {
        int planned = added.get(key).getAsInt();
        if (planned <= 0) return;
        skipped.addProperty(key,skipped.get(key).getAsInt() + planned);
        added.addProperty(key,0);
        errors.add(key,SafeHttp.JSON.toJsonTree(ActionErrors.encode(new ActionErrors.Failure(code,"backup"))));
    }
    private BackupCommit.Sink backupSink() {
        final File scriptsFile = new File(getFilesDir(),"userscripts.json");
        return new BackupCommit.Sink() {
            @Override public byte[] readScripts() throws Exception { return BackupCommit.readFile(scriptsFile); }
            @Override public void writeScripts(byte[] bytes) throws Exception { BackupCommit.writeAtomic(scriptsFile,bytes); }
            @Override public void restoreScripts(byte[] previous) throws Exception { BackupCommit.restoreFile(scriptsFile,previous); }
            @Override public boolean writePrefs(Map<String,String> values) {
                SharedPreferences.Editor editor = preferences.edit();
                for (Map.Entry<String,String> entry : values.entrySet()) editor.putString(entry.getKey(),entry.getValue());
                return editor.commit();
            }
        };
    }
    private void applyBackupPlanned(String request, JsonObject merged, JsonArray categories,
                                    long expectBookmarks, long expectHistory, long expectQueries, long expectCredentials) {
        List<String> picked = new ArrayList<>();
        if (categories == null) picked.addAll(BackupStore.CATEGORIES);
        else for (JsonElement el : categories) if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) picked.add(el.getAsString());
        JsonObject added = merged.getAsJsonObject("added"), skipped = merged.getAsJsonObject("skipped");
        JsonObject duplicates = merged.getAsJsonObject("duplicates"), capacity = merged.getAsJsonObject("capacity");
        JsonObject errors = new JsonObject();
        for (String kind : List.of("bookmarks","history","searchQueries")) if (picked.contains(kind) && merged.has(kind))
            for (JsonElement el : merged.getAsJsonArray(kind)) if (!el.isJsonObject()) throw new IllegalArgumentException("备份记录格式无效");

        List<Map<String,Object>> nextBookmarks = null, nextHistory = null, nextQueries = null, nextCredentials = null;
        String encodedVault = null;
        UserScripts.ImportPlan scriptPlan = null;
        Map<String,String> prefsNext = new LinkedHashMap<>();
        List<String> planned = new ArrayList<>();

        if (picked.contains("bookmarks") && added.get("bookmarks").getAsInt() > 0) {
            List<Map<String,Object>> next = new ArrayList<>();
            for (JsonElement el : merged.getAsJsonArray("bookmarks")) {
                JsonObject row = el.getAsJsonObject();
                next.add(BrowserLibrary.record(row.get("url").getAsString(),row.get("title").getAsString(),
                    row.get("time").getAsLong(),row.has("folder") ? row.get("folder").getAsString() : ""));
            }
            nextBookmarks = next; prefsNext.put("bookmarks",SafeHttp.JSON.toJson(next)); planned.add("bookmarks");
        }
        if (picked.contains("history") && added.get("history").getAsInt() > 0) {
            List<Map<String,Object>> next = new ArrayList<>();
            for (JsonElement el : merged.getAsJsonArray("history")) {
                JsonObject row = el.getAsJsonObject();
                Map<String,Object> item = BrowserLibrary.record(row.get("url").getAsString(),row.get("title").getAsString(),row.get("time").getAsLong(),"");
                item.put("visits",row.has("visits") ? row.get("visits").getAsLong() : 1L);
                next.add(item);
            }
            next.sort((a,b) -> Long.compare(((Number)b.get("time")).longValue(),((Number)a.get("time")).longValue()));
            nextHistory = next; prefsNext.put("history",SafeHttp.JSON.toJson(next)); planned.add("history");
        }
        if (picked.contains("searchQueries") && added.get("searchQueries").getAsInt() > 0) {
            List<Map<String,Object>> next = new ArrayList<>();
            for (JsonElement el : merged.getAsJsonArray("searchQueries")) {
                JsonObject row = el.getAsJsonObject();
                next.add(Map.of("text",row.get("text").getAsString(),"time",row.get("time").getAsLong()));
            }
            next.sort((a,b) -> Long.compare(((Number)b.get("time")).longValue(),((Number)a.get("time")).longValue()));
            nextQueries = next; prefsNext.put("searchQueries",SafeHttp.JSON.toJson(next)); planned.add("searchQueries");
        }
        if (picked.contains("credentials") && added.get("credentials").getAsInt() > 0) {
            try {
                if (credentialsLocked || vaultKey == null) throw new ActionErrors.Failure(ActionErrors.Code.VAULT_LOCKED,"backup");
                List<Map<String,Object>> next = CredentialVault.parse(merged.getAsJsonArray("credentials"));
                String encoded = CredentialVault.encrypt(SafeHttp.JSON.toJson(next).getBytes(StandardCharsets.UTF_8),vaultKey);
                nextCredentials = next; encodedVault = encoded;
                prefsNext.put("credentialVault",encoded); planned.add("credentials");
            } catch (Throwable failure) {
                failPlanned(added,skipped,errors,"credentials",BackupCommit.writeFailure(failure));
            }
        }
        if (picked.contains("scripts") && merged.has("scripts") && added.get("scripts").getAsInt() > 0) {
            try {
                scriptPlan = userScripts.planImportBackup(merged.getAsJsonArray("scripts"));
                int wanted = added.get("scripts").getAsInt();
                if (scriptPlan.added != wanted) {
                    skipped.addProperty("scripts",skipped.get("scripts").getAsInt() + Math.max(0,wanted - scriptPlan.added));
                    errors.add("scripts",SafeHttp.JSON.toJsonTree(ActionErrors.encode(new ActionErrors.Failure(ActionErrors.Code.INVALID_INPUT,"backup"))));
                }
                added.addProperty("scripts",scriptPlan.added);
                if (scriptPlan.added > 0) planned.add("scripts");
            } catch (Throwable failure) {
                failPlanned(added,skipped,errors,"scripts",BackupCommit.writeFailure(failure));
            }
        }

        boolean rollbackFailed = false;
        if (!prefsNext.isEmpty() || (scriptPlan != null && scriptPlan.added > 0)) {
            // The plan is built off the main thread; verify nothing changed on the main thread since
            // the snapshot before committing files, so a concurrent edit is never overwritten.
            final boolean[] allowed = new boolean[1];
            final java.util.concurrent.CountDownLatch checked = new java.util.concurrent.CountDownLatch(1);
            main.post(() -> {
                allowed[0] = !destroyed && bookmarkRevision == expectBookmarks && historyRevision == expectHistory
                    && searchQueryRevision == expectQueries && credentialRevision == expectCredentials;
                checked.countDown();
            });
            boolean proceed;
            try { proceed = checked.await(5,java.util.concurrent.TimeUnit.SECONDS) && allowed[0]; }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); proceed = false; }
            if (!proceed) { reply(request,null,"资料已变化，请重新导入"); return; }
            BackupCommit.Result result = BackupCommit.commit(backupSink(),prefsNext,
                scriptPlan != null && scriptPlan.added > 0 ? scriptPlan.bytes : null);
            if (!result.ok) {
                rollbackFailed = result.rollbackFailed;
                for (String key : planned) failPlanned(added,skipped,errors,key,result.code);
                // 提交失败时没有任何资料写入成功：内存与其他类别都保持导入前的状态。
                nextBookmarks = null; nextHistory = null; nextQueries = null; nextCredentials = null; scriptPlan = null;
            }
        }

        final List<Map<String,Object>> finalBookmarks = nextBookmarks, finalHistory = nextHistory,
            finalQueries = nextQueries, finalCredentials = nextCredentials;
        final UserScripts.ImportPlan finalScripts = scriptPlan;
        final boolean needsReview = rollbackFailed;
        main.post(() -> {
            if (destroyed) return;
            try {
                if (finalBookmarks != null) { bookmarks.clear(); bookmarks.addAll(finalBookmarks); bookmarkRevision++; }
                if (finalHistory != null) { history.clear(); history.addAll(finalHistory); historyRevision++; }
                if (finalQueries != null) { searchQueries.clear(); searchQueries.addAll(finalQueries); searchQueryRevision++; }
                if (finalCredentials != null) { credentials.clear(); credentials.addAll(finalCredentials); credentialRevision++; }
                if (finalScripts != null && finalScripts.added > 0) { userScripts.applyImport(finalScripts); scriptsChanged(); }
                JsonObject settingsError = null;
                boolean settingsRestored = merged.get("settingsRestored").getAsBoolean();
                if (settingsRestored) {
                    if (needsReview) settingsError = SafeHttp.JSON.toJsonTree(ActionErrors.encode(
                        new ActionErrors.Failure(ActionErrors.Code.ROLLBACK_FAILED,"backup"))).getAsJsonObject();
                    else try { updateSettings(SafeHttp.JSON.fromJson(SafeHttp.JSON.toJson(merged.getAsJsonObject("settings")),JsonObject.class)); }
                    catch (Exception failure) { settingsError = SafeHttp.JSON.toJsonTree(ActionErrors.encode(
                        new ActionErrors.Failure(BackupCommit.writeFailure(failure),"backup"))).getAsJsonObject(); }
                }
                changed();
                JsonObject out = new JsonObject();
                out.add("added",added); out.add("skipped",skipped); out.add("duplicates",duplicates); out.add("capacity",capacity);
                out.add("errors",errors);
                out.addProperty("settingsRestored",settingsRestored && settingsError == null);
                out.add("settingsError",settingsError);
                if (merged.has("startSettings")) {
                    if (needsReview) errors.add("startSettings",SafeHttp.JSON.toJsonTree(ActionErrors.encode(
                        new ActionErrors.Failure(ActionErrors.Code.ROLLBACK_FAILED,"backup"))));
                    else out.add("startSettings",merged.getAsJsonObject("startSettings"));
                }
                reply(request,out,null);
            } catch (Throwable failure) { replyFailure(request,failure); }
        });
    }
    private void chooseBookmarkFile(boolean exporting, String requestId) {
        if (documentPickerBusy() || !foreground) throw new IllegalStateException("请先完成文件选择");
        Intent intent = new Intent(exporting ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(exporting ? "application/json" : "*/*");
        if (exporting) intent.putExtra(Intent.EXTRA_TITLE,"Mica-bookmarks.json");
        pickerCode = BOOKMARK_DOCUMENT; pickerRequest = requestId; pickerTab = activeId; pickerRevision = bookmarkRevision;
        bookmarkPickerDocument = active().documentRevision; bookmarkPickerUrl = active().url;
        pickerStarted = android.os.SystemClock.elapsedRealtime(); pickerExport = exporting;
        try { startActivityForResult(intent, BOOKMARK_DOCUMENT); }
        catch (RuntimeException ex) { pickerRequest = null; throw new IllegalStateException("无法打开系统文件选择器"); }
    }
    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (WebFileChooser.handles(code)) {
            if (webUploads != null) webUploads.complete(code,result,data);
            return;
        }
        if (code == PageSave.CODE) {
            if (pageSave != null) pageSave.complete(result, data);
            return;
        }
        if (code != pickerCode || pickerRequest == null || destroyed) return;
        if (code == CREDENTIAL_DOCUMENT && !foreground) {
            Uri selected = data == null ? null : data.getData();
            credentialPickerCompletion = () -> completeDocumentPicker(code,result,selected);
            return;
        }
        if (code == BACKUP_DOCUMENT) {
            Uri selected = data == null ? null : data.getData();
            synchronized (backupSelection) {
                backupSelection.defer(() -> {
                    try { completeDocumentPicker(code, result, selected); }
                    catch (RuntimeException failure) {
                        String pending = pickerRequest; pickerRequest = null;
                        pickerBackupPassphrase = ""; pickerBackupStartSettings = ""; pickerBackupCategories = "";
                        if (pending != null) replyFailure(pending,failure);
                    }
                });
                backupSelection.resume(foreground && !destroyed);
            }
            return;
        }
        completeDocumentPicker(code,result,data == null ? null : data.getData());
    }
    // DocumentsUI may rename duplicate files. Missing provider metadata must not fail a completed write.
    private String savedBackupName(Uri target) {
        try (Cursor cursor = getContentResolver().query(target, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) return BackupStore.displayName(cursor.getString(column));
            }
        } catch (RuntimeException ignored) { /* Some providers only grant write access. */ }
        return "";
    }
    private void completeDocumentPicker(int code, int result, Uri target) {
        String request = pickerRequest; pickerRequest = null;
        // Capture the picker fields before clearing them: the backup branch still needs them.
        final boolean exporting = pickerExport, encrypted = pickerBackupEncrypted;
        final String pass = pickerBackupPassphrase, startJson = pickerBackupStartSettings, categoriesJson = pickerBackupCategories;
        pickerBackupPassphrase = ""; pickerBackupStartSettings = ""; pickerBackupCategories = "";
        if (result == RESULT_CANCELED) { if (code == CREDENTIAL_DOCUMENT) credentialImportBusy = false; reply(request,null,null); return; }
        if (result != RESULT_OK || target == null || !"content".equals(target.getScheme())
                || target.getAuthority() == null || target.getAuthority().isBlank() || target.getUserInfo() != null
                || (getPackageName()+".files").equals(target.getAuthority())) {
            if (code == CREDENTIAL_DOCUMENT) credentialImportBusy = false;
            reply(request,null,"请使用系统文件选择器选择文档"); return;
        }
        if (code == CREDENTIAL_DOCUMENT) { readCredentialCsv(request,target); return; }
        if (code == WALLPAPER_DOCUMENT) {
            if (target.getAuthority() == null || target.getAuthority().isBlank() || target.getUserInfo() != null
                    || !PageTools.wallpaperHome(active(),pickerTab,pickerRevision)
                    || android.os.SystemClock.elapsedRealtime() - pickerStarted >= 300000L) {
                reply(request,null,"首页或图片已变化，请重新选择"); return;
            }
            decodeWallpaper(request,target); return;
        }
        if (code == BACKUP_DOCUMENT) {
            if (!foreground || active() == null || active().isPrivate || !pickerTab.equals(activeId)
                    || pickerRevision != bookmarkRevision || android.os.SystemClock.elapsedRealtime() - pickerStarted >= 300000L) {
                synchronized (backupSelection) { backupSelection.clear(); }
                reply(request,null,"列表已变化或操作已过期，请重新选择"); return;
            }
            final BackupSnapshot snapshot = captureBackupSnapshot();
            operations.execute(() -> {
                try {
                    if (exporting) {
                        JsonObject doc = backupDocument(snapshot,startJson,encrypted,categoriesJson);
                        JsonObject payloadData = BackupStore.buildBackup(doc,encrypted);
                        String text = encrypted ? BackupCrypto.encrypt(SafeHttp.JSON.toJson(payloadData),pass) : SafeHttp.JSON.toJson(payloadData);
                        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
                        try (java.io.OutputStream out = getContentResolver().openOutputStream(target,"wt")) {
                            if (out == null) throw new IOException();
                            out.write(bytes);
                        }
                        JsonObject counts = new JsonObject();
                        for (String key : BackupStore.CATEGORIES) {
                            if ("settings".equals(key)) counts.addProperty(key,payloadData.getAsJsonObject("settings").size());
                            else if ("startSettings".equals(key)) counts.addProperty(key,payloadData.has("startSettings") ? 1 : 0);
                            else counts.addProperty(key,payloadData.getAsJsonArray(key).size());
                        }
                        JsonObject out = new JsonObject();
                        out.addProperty("file",savedBackupName(target));
                        out.addProperty("bytes",bytes.length); out.addProperty("encrypted",encrypted); out.add("counts",counts);
                        reply(request,out,null);
                    } else {
                        String text;
                        try (InputStream in = getContentResolver().openInputStream(target)) {
                            if (in == null) throw new IOException();
                            byte[] bytes = SafeHttp.limited(in,BackupStore.MAX_BACKUP_BYTES);
                            text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                        }
                        String token;
                        synchronized (backupSelection) { token = backupSelection.stash(text,System.currentTimeMillis()); }
                        JsonObject head;
                        try { head = SafeHttp.JSON.fromJson(text,JsonObject.class); }
                        catch (RuntimeException bad) { synchronized (backupSelection) { backupSelection.clear(); } throw new IllegalArgumentException("备份文件不是有效的 JSON"); }
                        JsonObject out = new JsonObject(); out.addProperty("token",token);
                        if (head != null && BackupCrypto.FORMAT.equals(head.has("format") && head.get("format").isJsonPrimitive() ? head.get("format").getAsString() : "")) {
                            out.addProperty("encrypted",true); out.addProperty("needsPassphrase",true);
                        } else {
                            JsonObject preview = BackupStore.parseBackup(text,null);
                            JsonObject previewData = preview.getAsJsonObject("data");
                            out.addProperty("encrypted",false); out.addProperty("needsPassphrase",false);
                            out.addProperty("exported",preview.get("exported").getAsLong());
                            out.addProperty("version", previewData.has("version") && previewData.get("version").isJsonPrimitive() ? previewData.get("version").getAsString() : "");
                            out.add("counts",preview.getAsJsonObject("counts"));
                            out.add("diff", BackupStore.previewDiff(currentBackupDoc(snapshot), previewData));
                        }
                        reply(request,out,null);
                    }
                } catch (Throwable failure) { if (!exporting) synchronized (backupSelection) { backupSelection.clear(); } replyFailure(request,failure); }
            });
            return;
        }
        if (active() == null || active().isPrivate || !pickerTab.equals(activeId) || pickerRevision != bookmarkRevision
                || active().documentRevision != bookmarkPickerDocument || !active().url.equals(bookmarkPickerUrl)
                || android.os.SystemClock.elapsedRealtime() - pickerStarted >= 300000L) {
            replyFailure(request,new ActionErrors.Failure(ActionErrors.Code.STALE_DOCUMENT,"列表已变化或操作已过期，请重新选择")); return;
        }
        final List<Map<String,Object>> export = pickerExport ? new ArrayList<>(bookmarks) : null;
        final String sourceTab = pickerTab, sourceUrl = bookmarkPickerUrl;
        final long sourceDocument = bookmarkPickerDocument, sourceRevision = pickerRevision;
        operations.execute(() -> {
            try {
                if (export != null) {
                    byte[] bytes = BrowserLibrary.backup(export);
                    try (java.io.OutputStream out = getContentResolver().openOutputStream(target,"wt")) {
                        if (out == null) throw new IOException();
                        out.write(bytes);
                    }
                    reply(request,export.size(),null);
                } else {
                    try (InputStream in = getContentResolver().openInputStream(target)) {
                        byte[] bytes = SafeHttp.limited(in,BrowserLibrary.FILE_LIMIT);
                        String text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                        main.post(() -> {
                            Tab current = active();
                            if (destroyed || current == null || current.isPrivate || !sourceTab.equals(activeId) || !sourceUrl.equals(current.url)
                                    || sourceDocument != current.documentRevision || sourceRevision != bookmarkRevision)
                                replyFailure(request,new ActionErrors.Failure(ActionErrors.Code.STALE_DOCUMENT,"列表或页面已变化"));
                            else reply(request,text,null);
                        });
                    }
                }
            } catch (Exception e) { replyFailure(request,e instanceof java.nio.charset.CharacterCodingException
                ? ActionErrors.invalid(ActionErrors.Code.INVALID_INPUT,"请选择 UTF-8 收藏文件") : e); }
        });
    }
    private Object dispatch(String action, JsonObject payload) throws Exception {
        switch (action) {
            case "snapshot": return buildSnapshot(true);
            case "viewport": viewport(payload); return null;
            case "normalFrameReady": normalFrameReady(); return null;
            case "newTab":
                if (payload.has("isPrivate") && !hasBoolean(payload,"isPrivate")) throw new IllegalArgumentException("无痕标记无效");
                return newTab(payload.has("isPrivate") ? payload.get("isPrivate").getAsBoolean() : active().isPrivate).id;
            case "closePrivateTabs": closePrivateTabs(); return null;
            case "setAdBlock": {
                AdBlock next = adFilter.updated(payload);
                preferences.edit().putString("adBlock",SafeHttp.JSON.toJson(next.snapshot())).apply();
                adFilter = next; changed(); return next.snapshot();
            }
            case "pausePrivateSite": {
                Tab tab = active();
                if (!tab.isPrivate || tab.topHost.isEmpty() || !tab.topHost.equals(string(payload,"host","")) || !hasBoolean(payload,"paused"))
                    throw new IllegalStateException("当前网站已变化，请重新操作");
                tab.pausedHost = payload.get("paused").getAsBoolean() ? tab.topHost : ""; changed(); return null;
            }
            case "switchTab": {
                String targetId = string(payload,"id","");
                if (payload.has("expectedUrl")) {
                    Tab tab = tabById(targetId);
                    if (active().isPrivate || tab.isPrivate || !tab.url.equals(string(payload,"expectedUrl",""))) throw new IllegalStateException("目标标签页已变化，请重试");
                }
                switchTab(targetId); return null;
            }
            case "closeTab": closeTab(string(payload,"id","")); return null;
            case "closeTabs": {
                if (active().isPrivate) throw new IllegalStateException("无痕页不支持批量关闭");
                String mode = string(payload,"mode","");
                if (!List.of("others","right","sleeping").contains(mode)) throw new IllegalArgumentException("不支持的批量关闭操作");
                Tab target = mode.equals("sleeping") ? null : tabById(string(payload,"id",""));
                if (target != null && target.isPrivate) throw new IllegalStateException("无痕页不支持批量关闭");
                List<String> ids = new ArrayList<>();
                if (mode.equals("sleeping")) {
                    for (Tab tab : tabs) if (!tab.isPrivate && tab.sleeping) ids.add(tab.id);
                } else if (mode.equals("others")) {
                    for (Tab tab : tabs) if (tab != target && !tab.isPrivate) ids.add(tab.id);
                } else {
                    int index = tabs.indexOf(target);
                    for (int i = index + 1; i < tabs.size(); i++) if (!tabs.get(i).isPrivate) ids.add(tabs.get(i).id);
                }
                for (String id : ids) closeTab(id);
                return ids.size();
            }
            case "copyTabLink": {
                Tab tab = tabById(string(payload,"id",""));
                if (tab.isPrivate) throw new IllegalStateException("无痕页不支持复制链接");
                ClipboardManager clipboard = getSystemService(ClipboardManager.class);
                clipboard.setPrimaryClip(ClipData.newPlainText("Mica 标签链接", tab.url));
                toast("已复制标签链接");
                return null;
            }
            case "reopenTab": return reopenTab(payload);
            case "setTabPinned":
                if (!hasBoolean(payload,"pinned")) throw new IllegalArgumentException("固定标记必须为布尔值");
                workspace.setPinned(tabById(string(payload,"id","")),payload.get("pinned").getAsBoolean());
                saveSession(); changed(); return null;
            case "moveTab":
                workspace.move(tabById(string(payload,"id","")),tabById(string(payload,"targetId","")));
                saveSession(); changed(); return null;
            case "immersive": {
                if (payload.has("enabled") && !hasBoolean(payload,"enabled")) throw new IllegalArgumentException("全屏开关必须为布尔值");
                boolean enabled = !payload.has("enabled") || payload.get("enabled").getAsBoolean();
                Tab tab = regularPage(payload);
                setImmersive(tab,enabled); return enabled;
            }
            case "findInPage": findInPage(currentPage(payload),payload); return null;
            case "setSiteZoom": setSiteZoom(currentPage(payload),payload); return null;
            case "setDesktopMode": {
                Tab tab = currentPage(payload);
                if (!hasBoolean(payload,"enabled")) throw new IllegalArgumentException("桌面模式开关必须为布尔值");
                boolean enabled = payload.get("enabled").getAsBoolean();
                if (enabled != tab.desktopMode) { clearFind(tab); applyDesktopMode(tab,enabled); reload(tab); }
                return null;
            }
            case "copyLink":
            case "shareLink": sendLink(currentPage(payload),action.equals("shareLink")); return null;
            case "navigate": navigate(active(),string(payload,"input","")); return null;
            case "back":
                if (immersive) setImmersive(active(),false); else historyStep(active(),PageMotion.BACK);
                return null;
            case "forward": historyStep(active(),PageMotion.FORWARD); return null;
            case "reload":
                if (hasBoolean(payload,"stop") && payload.get("stop").getAsBoolean()) {
                    Tab tab = active();
                    if (tab != null && tab.loading && tab.id.equals(string(payload,"tabId",""))
                            && (!payload.has("expectedUrl") || tab.url.equals(string(payload,"expectedUrl","")))) {
                        if (tab.view != null) tab.view.stopLoading();
                        tab.loading = false; changed(); positionPages();
                    }
                    return null;
                }
                if (!HOME.equals(active().url)) { if (active().view == null) navigate(active(),active().url); else reload(active()); } return null;
            case "bookmark": {
                if (bookmarksWriteBlocked) throw new ActionErrors.Failure(ActionErrors.Code.ROLLBACK_FAILED,"请先核对收藏存储");
                String url = string(payload,"url",active().url); if (!SafeHttp.webUrl(url)) throw new IllegalArgumentException("当前页面无法收藏");
                List<Map<String,Object>> next = new ArrayList<>(bookmarks);
                boolean removed = next.removeIf(entry -> url.equals(entry.get("url")));
                if (!removed) {
                    if (next.size() >= BrowserLibrary.MAX_BOOKMARKS) throw new IllegalStateException("收藏已满，请先清理");
                    next.add(0, BrowserLibrary.record(url, url.equals(active().url) ? active().title : cleanTitle(null,url), System.currentTimeMillis(), ""));
                }
                replaceBookmarks(next); return !removed;
            }
            case "removeBookmark": {
                if (payload.has("revision")) BrowserLibrary.checkRevision(payload,bookmarkRevision);
                String url = string(payload,"url",active().url);
                List<Map<String,Object>> next = new ArrayList<>(bookmarks);
                if (!next.removeIf(entry -> url.equals(entry.get("url")))) return false;
                replaceBookmarks(next); return true;
            }
            case "removeBookmarks": {
                BrowserLibrary.checkRevision(payload,bookmarkRevision);
                List<Map<String,Object>> next = BrowserLibrary.removeByUrls(bookmarks,payload.get("urls"));
                replaceBookmarks(next); return next.size();
            }
            case "moveBookmarks": {
                BrowserLibrary.checkRevision(payload,bookmarkRevision);
                List<Map<String,Object>> next = BrowserLibrary.moveByUrls(bookmarks,payload.get("urls"),string(payload,"folder",""));
                replaceBookmarks(next); return next.size();
            }
            case "editBookmark":
            case "importBookmarks": {
                BrowserLibrary.checkRevision(payload,bookmarkRevision);
                List<Map<String,Object>> next = action.equals("editBookmark")
                    ? BrowserLibrary.edit(bookmarks,payload) : BrowserLibrary.merge(bookmarks,payload.get("records"));
                replaceBookmarks(next); return null;
            }
            case "removeHistory":
            case "clearHistory": {
                BrowserLibrary.checkRevision(payload,historyRevision);
                // Indices refer to this exact native snapshot, never a filtered/sorted row number.
                boolean all = action.equals("clearHistory");
                List<Map<String,Object>> next = all ? List.of() : BrowserLibrary.removeRows(history,payload.get("indices"));
                // Forget only after validation succeeded, while the original row numbers are still valid.
                if (all) workspace.clear();
                else for (JsonElement index : payload.getAsJsonArray("indices")) workspace.forget((String)history.get(index.getAsInt()).get("url"));
                history.clear(); history.addAll(next);
                historyRevision++; saveLocal(); changed(); return null;
            }
            case "removeSearchQuery":
            case "removeSearchQueries":
            case "clearSearchQueries": {
                BrowserLibrary.checkRevision(payload,searchQueryRevision);
                List<Map<String,Object>> next = action.equals("clearSearchQueries") ? List.of()
                    : action.equals("removeSearchQueries") ? BrowserLibrary.removeQueries(searchQueries,payload.get("indices"))
                    : BrowserLibrary.removeQuery(searchQueries,payload.get("index"));
                searchQueries.clear(); searchQueries.addAll(next);
                searchQueryRevision++; saveLocal(); changed(); return null;
            }
            case "saveCredential": {
                BrowserLibrary.checkRevision(payload,credentialRevision);
                if (!payload.has("credential") || !payload.get("credential").isJsonObject()) throw new IllegalArgumentException("密码记录格式无效");
                JsonObject draft = payload.getAsJsonObject("credential");
                String recordId = string(draft,"id","");
                if (focusedCredential(payload)) {
                    Tab tab = regularPage(payload);
                    checkCredentialPage(tab,true,string(draft,"url",""));
                    if (!recordId.isEmpty()) for (Map<String,Object> row : credentials) if (recordId.equals(row.get("id"))) {
                        if (!string(draft,"username","").equals(row.get("username"))) throw new IllegalStateException("账号已变化，请重试");
                        checkCredentialPage(tab,true,String.valueOf(row.get("url")));
                    }
                }
                List<Map<String,Object>> next = CredentialVault.upsert(credentials,draft,System.currentTimeMillis());
                persistCredentials(next);
                String savedId = recordId.isEmpty() ? String.valueOf(next.get(0).get("id")) : recordId;
                credentials.clear(); credentials.addAll(next);
                credentialRevision++; saveLocal(); changed();
                return Map.of("id",savedId);
            }
            case "removeCredential": {
                BrowserLibrary.checkRevision(payload,credentialRevision);
                List<Map<String,Object>> next = CredentialVault.removeById(credentials,string(payload,"id",""));
                persistCredentials(next);
                credentials.clear(); credentials.addAll(next);
                credentialRevision++; saveLocal(); changed(); return null;
            }
            case "copyDiagnostics": {
                ClipboardManager clipboard = getSystemService(ClipboardManager.class);
                if (clipboard == null) throw new IllegalStateException("系统剪贴板不可用");
                clipboard.setPrimaryClip(ClipData.newPlainText("Mica diagnostics",
                    BuildIdentity.diagnostics(BuildConfig.VERSION_NAME,buildIdentity,runtimeIdentity)));
                return Map.of("copied",true);
            }
            case "copyCredential": {
                if (active().isPrivate) throw new IllegalStateException("无痕浏览不提供此项操作");
                String wanted = string(payload,"id","");
                for (Map<String,Object> row : credentials) if (wanted.equals(row.get("id")) && !credentialsLocked) {
                    ClipboardManager clipboard = getSystemService(ClipboardManager.class);
                    if (clipboard == null) throw new IllegalStateException("系统剪贴板不可用");
                    clipboard.setPrimaryClip(ClipData.newPlainText("Mica 密码",String.valueOf(row.get("password"))));
                    return Map.of("label",String.valueOf(row.get("label")));
                }
                throw new IllegalArgumentException("密码记录不可用");
            }
            case "cancelBackup": synchronized (backupSelection) { backupSelection.clear(); } return null;
            case "settings": updateSettings(payload); return null;
            case "previewUserScript": return UserScripts.parse(string(payload,"source","")).metadata();
            case "setUserScriptEnabled": {
                if (!hasBoolean(payload,"enabled")) throw new IllegalArgumentException("用户脚本启用状态必须为布尔值");
                userScripts.setEnabled(string(payload,"id",""),payload.get("enabled").getAsBoolean()); scriptsChanged(); return null;
            }
            case "removeUserScript": userScripts.remove(string(payload,"id","")); scriptsChanged(); return null;
            case "openDevTools":
                if (!Boolean.TRUE.equals(settings.get("developerMode"))) throw new IllegalStateException("请先在设置中开启开发者模式");
                throw new IllegalStateException("Android 不提供内嵌开发者工具。仅在信任的电脑上开启 Android USB 调试，并在此处临时开启 WebView 调试后，使用桌面 Chrome 的 chrome://inspect 检查。调试对所有 WebView（含浏览器界面）生效；离开应用即关闭。");
            case "downloadAction": downloads.action(string(payload,"id",""),string(payload,"command",string(payload,"action",""))); return null;
            case "downloadBatch": {
                if (!payload.has("ids") || !payload.get("ids").isJsonArray()) throw new IllegalArgumentException("请选择 1 至 100 个不同的下载任务");
                List<String> ids = new ArrayList<>();
                for (JsonElement entry : payload.getAsJsonArray("ids")) {
                    if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("请选择 1 至 100 个不同的下载任务");
                    ids.add(entry.getAsString());
                }
                return downloads.batch(ids,string(payload,"command",""));
            }
            case "openDownload": openDownload(string(payload,"id","")); return null;
            case "openFolder": {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("content://com.android.externalstorage.documents/root/primary")).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                try { startActivity(intent); } catch (ActivityNotFoundException e) { toast("文件位于应用专属 Downloads；请在已完成任务中打开或分享"); } return null;
            }
            case "openRelease": openOfficialRelease(string(payload,"url",RELEASE_PAGE)); return null;
            case "openExternal": {
                String url = SafeHttp.url(string(payload,"url",""),true).toString();
                if (!(url.equals("https://github.com/smcloudcat/mica") || url.startsWith("https://github.com/smcloudcat/mica/"))) throw new IllegalArgumentException("只允许显式打开 Mica 官方项目页面");
                confirmExternal(url); return null;
            }
            case "window": return null;
            default: throw new IllegalArgumentException("不支持的原生操作");
        }
    }
    private void scriptsChanged() { refreshAllUserScripts(); changed(); toast("脚本设置已保存；当前页面中的既有效果可能需刷新后才会移除或更新"); }
    private void confirmUserScriptInstall(String source, String requestId) {
        if (!foreground || destroyed || !UI_URL.equals(ui.getUrl())) throw new IllegalStateException("请在浏览器前台确认安装");
        if (pendingInstall != null || pendingDebugging != null || pendingSiteClear != null || scriptInstallBusy) throw new IllegalStateException("请先处理当前原生确认框");
        UserScripts.Parsed parsed = UserScripts.parse(source); userScripts.checkInstall();
        StringBuilder details = new StringBuilder("名称：").append(parsed.name).append("\n版本：").append(parsed.version);
        if (!parsed.description.isEmpty()) details.append("\n说明：").append(parsed.description);
        details.append("\n\n匹配规则（原文）：\n");
        for (String pattern : parsed.matches) details.append(pattern).append('\n');
        if (!parsed.excludeMatches.isEmpty()) { details.append("\n排除规则（原文）：\n"); for (String pattern : parsed.excludeMatches) details.append(pattern).append('\n'); }
        details.append("\nGM 能力：").append(parsed.grants.isEmpty() ? "未声明（仅普通网页权限）" : String.join("、", parsed.grants)).append('\n');
        details.append("执行时机：@run-at ").append(parsed.runAt).append(parsed.runAt.equals("document-start") ? "（取决于系统 WebView 支持，不支持时回退到页面加载后）" : "").append('\n');
        if (!parsed.requires.isEmpty()) {
            details.append("\n依赖脚本（确认后立即从 HTTPS 公网地址下载并保存；最多 6 个，单个 128 KiB、总计 256 KiB；之后运行不再联网下载）：\n");
            for (String url : parsed.requires) details.append(url).append('\n');
        }
        details.append("\n风险：脚本可读取、更改并通过网页自身网络权限发送匹配网站的数据；脚本与网页处于同一执行环境，不与网站隔离。Mica 不提供原生桥、文件或特权联网权限；仅提供上述声明的有限 GM_* 接口，脚本数据只保存在本机（每脚本最多 256 KiB），删除脚本会清除其存储。仅安装你审查并信任的源码。\n\n安装后默认禁用，需另行启用并刷新网页；取消不会安装。");
        final boolean[] replied = {false};
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("安装用户脚本？").setMessage(details.toString())
            .setNegativeButton("取消",(d,w) -> {})
            .setPositiveButton("安装（默认禁用）",(d,w) -> {
                if (replied[0]) return; replied[0] = true;
                if (!foreground || destroyed || !UI_URL.equals(ui.getUrl())) { reply(requestId,null,null); return; }
                if (parsed.requires.isEmpty()) {
                    try {
                        Object installed = userScripts.install(parsed); scriptsChanged(); reply(requestId,installed,null);
                    } catch (Exception error) { replyFailure(requestId,error); }
                    return;
                }
                scriptInstallBusy = true;
                operations.execute(() -> {
                    try {
                        List<UserScripts.Require> fetched = new ArrayList<>();
                        int total = 0;
                        for (String url : parsed.requires) {
                            byte[] bytes = SafeHttp.fetchPublic(url, UserScripts.REQUIRE_BYTES, "application/javascript, text/javascript, text/plain, */*", "Mica/" + BuildConfig.VERSION_NAME + " userscript");
                            String body = UserScripts.decodeRequire(bytes);
                            total += UserScripts.utf8Size(body);
                            if (total > UserScripts.REQUIRES_TOTAL) throw new IllegalArgumentException("依赖脚本总大小超过 256 KiB 上限");
                            fetched.add(new UserScripts.Require(url, UserScripts.sha256(body), body));
                        }
                        main.post(() -> {
                            scriptInstallBusy = false;
                            try {
                                if (!foreground || destroyed || ui == null || !UI_URL.equals(ui.getUrl())) { reply(requestId,null,"请在浏览器前台确认安装"); return; }
                                Object installed = userScripts.install(parsed, fetched); scriptsChanged(); reply(requestId,installed,null);
                            } catch (Exception error) { replyFailure(requestId,error); }
                        });
                    } catch (Exception error) {
                        main.post(() -> { scriptInstallBusy = false; replyFailure(requestId,error); });
                    }
                });
            }).create();
        pendingInstall = dialog;
        dialog.setOnDismissListener(d -> { pendingInstall = null; if (!replied[0]) { replied[0] = true; reply(requestId,null,null); } });
        dialog.show(); dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }
    private static boolean hasBoolean(JsonObject payload, String key) {
        return payload.has(key) && payload.get(key).isJsonPrimitive() && payload.get(key).getAsJsonPrimitive().isBoolean();
    }
    private void updateSettings(JsonObject payload) {
        for (String key : List.of("edgeSwipe","autoHide")) if (payload.has(key) && !hasBoolean(payload,key)) throw new IllegalArgumentException("网页手势设置必须为布尔值");
        for (String key : List.of("developerMode","webDebugging")) if (payload.has(key) && !hasBoolean(payload,key)) throw new IllegalArgumentException("开发者设置必须为布尔值");
        boolean developer = hasBoolean(payload,"developerMode") ? payload.get("developerMode").getAsBoolean() : Boolean.TRUE.equals(settings.get("developerMode"));
        if (hasBoolean(payload,"webDebugging") && payload.get("webDebugging").getAsBoolean() && !developer) throw new IllegalStateException("请先开启开发者模式，再临时开启 WebView 调试");
        Boolean nextAutoSleep = null;
        if (payload.has("autoSleep")) {
            if (!hasBoolean(payload,"autoSleep")) throw new IllegalArgumentException("自动休眠设置必须为布尔值");
            nextAutoSleep = payload.get("autoSleep").getAsBoolean();
        }
        Integer nextAutoMinutes = null;
        if (payload.has("autoSleepMinutes")) {
            if (!payload.get("autoSleepMinutes").isJsonPrimitive() || !payload.get("autoSleepMinutes").getAsJsonPrimitive().isNumber())
                throw new IllegalArgumentException("无效的自动休眠时间");
            double value = payload.get("autoSleepMinutes").getAsDouble();
            if (!Double.isFinite(value) || value != Math.rint(value) || !AutoSleep.MINUTES.contains((int) value))
                throw new IllegalArgumentException("无效的自动休眠时间");
            nextAutoMinutes = (int) value;
        }
        List<String> nextSleepAllow = null;
        if (payload.has("sleepAllow")) {
            if (!payload.get("sleepAllow").isJsonArray()) throw new IllegalArgumentException("不休眠网站必须为域名列表");
            List<String> values = new ArrayList<>();
            for (JsonElement entry : payload.getAsJsonArray("sleepAllow")) {
                if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString())
                    throw new IllegalArgumentException("不休眠网站必须为域名列表");
                values.add(entry.getAsString());
            }
            nextSleepAllow = AutoSleep.allowList(values);
        }
        String theme = string(payload,"theme","");
        String nextTheme = List.of("light","dark","system").contains(theme) ? theme : null;
        int nextConnections = (int) number(payload,"connections",connectionCount);
        if (!List.of(2,4,8,16).contains(nextConnections)) nextConnections = -1;
        String nextTemplate = String.valueOf(settings.getOrDefault("searchTemplate",""));
        if (payload.has("searchTemplate")) {
            if (!payload.get("searchTemplate").isJsonPrimitive() || !payload.get("searchTemplate").getAsJsonPrimitive().isString())
                throw new IllegalArgumentException("搜索模板必须为文本");
            String template = payload.get("searchTemplate").getAsString().trim();
            nextTemplate = template.isEmpty() ? "" : SafeHttp.searchTemplate(template);
        }
        String nextEngine = String.valueOf(settings.getOrDefault("searchEngine","bing"));
        String engine = string(payload,"searchEngine","");
        if (engine.equals("custom")) {
            if (nextTemplate.isEmpty()) throw new IllegalStateException("请先填写自定义搜索模板");
            nextEngine = "custom";
        } else if (List.of("bing","duckduckgo").contains(engine)) nextEngine = engine;
        if ("custom".equals(nextEngine) && nextTemplate.isEmpty())
            throw new IllegalStateException("自定义搜索需要有效的搜索模板");
        Integer nextLimit = null;
        if (payload.has("downloadLimit")) {
            if (!payload.get("downloadLimit").isJsonPrimitive() || !payload.get("downloadLimit").getAsJsonPrimitive().isNumber())
                throw new IllegalArgumentException("无效的下载限速");
            double value = payload.get("downloadLimit").getAsDouble();
            if (!Double.isFinite(value) || value != Math.rint(value) || value < 0 || value > 16384 || !DownloadGate.RATES.contains((int) value))
                throw new IllegalArgumentException("无效的下载限速");
            nextLimit = (int) value;
        }
        String nextDns = null;
        if (payload.has("dns")) {
            if (!payload.get("dns").isJsonPrimitive() || !payload.get("dns").getAsJsonPrimitive().isString())
                throw new IllegalArgumentException("自定义 DNS 地址无效");
            nextDns = String.join(",",SafeHttp.dnsServers(payload.get("dns").getAsString().trim()));
        }
        if (payload.has("proxyKillSwitch") || payload.has("proxyDnsProtection")) {
            for (String key : List.of("proxyKillSwitch", "proxyDnsProtection"))
                if (payload.has(key) && !hasBoolean(payload, key)) throw new IllegalArgumentException("网络保护开关无效");
            boolean lock = payload.has("proxyKillSwitch") ? payload.get("proxyKillSwitch").getAsBoolean() : Boolean.TRUE.equals(settings.get("proxyKillSwitch"));
            boolean dns = payload.has("proxyDnsProtection") ? payload.get("proxyDnsProtection").getAsBoolean() : Boolean.TRUE.equals(settings.get("proxyDnsProtection"));
            proxy.configure(lock, dns);
            settings.put("proxyKillSwitch", lock); settings.put("proxyDnsProtection", dns);
        }
        if (nextTheme != null) settings.put("theme",nextTheme);
        if (nextConnections > 0) { connectionCount = nextConnections; settings.put("connections",nextConnections); }
        settings.put("searchTemplate",nextTemplate);
        settings.put("searchEngine",nextEngine);
        if (nextDns != null) applyDnsAsync(nextDns,null);
        if (nextLimit != null) { settings.put("downloadLimit",nextLimit); downloads.setRateLimit(nextLimit); }
        if (nextAutoSleep != null) settings.put("autoSleep",nextAutoSleep);
        if (nextAutoMinutes != null) settings.put("autoSleepMinutes",nextAutoMinutes);
        if (nextSleepAllow != null) settings.put("sleepAllow",nextSleepAllow);
        for (String key : List.of("restoreSession","edgeSwipe","autoHide","credentialHints","bookmarkBar")) if (hasBoolean(payload,key)) settings.put(key,payload.get(key).getAsBoolean());
        if (payload.has("credentialHints")) {
            credentialSubmissions.clear(null);
            for (Tab tab : tabs) if (tab.view != null && !tab.isPrivate) refreshCredentialMonitor(tab);
        }
        if (!Boolean.TRUE.equals(settings.get("autoHide"))) revealBars(active());
        if (!Boolean.TRUE.equals(settings.get("edgeSwipe"))) motion.cancel();
        settings.put("developerMode",developer);
        if (!developer || hasBoolean(payload,"webDebugging") && !payload.get("webDebugging").getAsBoolean()) {
            setWebDebugging(false); if (pendingDebugging != null) pendingDebugging.cancel();
        }
        applyNativeTheme(); saveLocal(); saveSession(); changed();
    }
    private void applyDnsAsync(String targetDns, String replyId) {
        if (proxy.blocked()) throw new IllegalStateException(NetworkGuard.BLOCKED);
        if (targetDns.equals(proxy.currentDns())) {
            settings.put("dns",targetDns); saveLocal(); changed();
            if (replyId != null) reply(replyId,true,null);
            return;
        }
        long generation = proxy.connectionGeneration();
        operations.execute(() -> {
            try {
                proxy.setDns(targetDns, generation);
                final String applied = proxy.currentDns();
                runOnUiThread(() -> {
                    if (destroyed) return;
                    settings.put("dns",applied); saveLocal(); changed();
                    if (replyId != null) reply(replyId,true,null);
                });
            } catch (Throwable failure) {
                final String applied = proxy.currentDns();
                runOnUiThread(() -> {
                    if (destroyed) return;
                    settings.put("dns",applied); saveLocal(); changed();
                    if (replyId != null) replyFailure(replyId,failure);
                    else toast("自定义 DNS 未启用，已保持原网络：" + SafeHttp.error(failure));
                });
            }
        });
    }
    void onDnsCoreStopped() {
        runOnUiThread(() -> {
            if (destroyed || !proxy.currentDns().isEmpty()) return;
            settings.put("dns",""); saveLocal();
            reloadNetworkPages(); changed();
            toast(proxy.blocked() ? "自定义 DNS 未能恢复" : "自定义 DNS 内核已停止，已自动恢复系统 DNS");
        });
    }
    private void setWebDebugging(boolean enabled) {
        boolean allowed = enabled && !viewportState.protectedWindow && foreground && Boolean.TRUE.equals(settings.get("developerMode"));
        settings.put("webDebugging",allowed); webDebuggingEnabled = allowed;
        WebView.setWebContentsDebuggingEnabled(allowed);
    }
    private void confirmWebDebugging(String requestId) {
        if (!foreground || destroyed || !UI_URL.equals(ui.getUrl())) throw new IllegalStateException("请在浏览器前台确认调试");
        if (!Boolean.TRUE.equals(settings.get("developerMode"))) throw new IllegalStateException("请先开启开发者模式");
        if (viewportState.protectedWindow) throw new IllegalStateException("请等待无痕页完全关闭后再启用 WebView 调试");
        if (webDebuggingEnabled) { reply(requestId,null,null); return; }
        if (pendingDebugging != null || pendingInstall != null || pendingSiteClear != null) throw new IllegalStateException("请先处理当前原生确认框");
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("临时开启全部 WebView 调试？")
            .setMessage("警告：Android 的此开关对本进程的所有 WebView 生效，包括浏览器可信界面、已打开网站及其中的数据，不仅是当前标签。调试电脑可读取或修改内容并操作可信界面。仅连接你信任的 USB 调试电脑，切勿在共享或不可信电脑上开启。\n\nMica 不启用网络调试端口；请使用 Android 系统 USB 调试并在桌面 Chrome 打开 chrome://inspect。离开应用、关闭开发者模式或重启应用后，本开关自动关闭。")
            .setNegativeButton("取消",(d,w) -> {})
            .setPositiveButton("仅本次开启",(d,w) -> { if (foreground && !destroyed && ui != null && UI_URL.equals(ui.getUrl())) setWebDebugging(true); })
            .create();
        pendingDebugging = dialog;
        dialog.setOnDismissListener(d -> { pendingDebugging = null; saveLocal(); changed(); reply(requestId,null,null); });
        dialog.show(); dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
    }
    private boolean effectiveDarkTheme() {
        String selected = String.valueOf(settings.getOrDefault("theme","system"));
        return selected.equals("dark") || selected.equals("system") && (Resources.getSystem().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }
    @SuppressWarnings("deprecation") private void applyNativeTheme() {
        boolean dark = effectiveDarkTheme(); String selected = String.valueOf(settings.getOrDefault("theme","system"));
        setTheme(dark ? android.R.style.Theme_Material_NoActionBar : android.R.style.Theme_Material_Light_NoActionBar);
        int night = dark ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
        Configuration config = new Configuration(getResources().getConfiguration());
        config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | night;
        if ((getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) != night) getResources().updateConfiguration(config,getResources().getDisplayMetrics());
        if (Build.VERSION.SDK_INT >= 31) {
            UiModeManager manager = getSystemService(UiModeManager.class);
            int requested = selected.equals("dark") ? UiModeManager.MODE_NIGHT_YES : selected.equals("light") ? UiModeManager.MODE_NIGHT_NO
                : manager == null ? (dark ? UiModeManager.MODE_NIGHT_YES : UiModeManager.MODE_NIGHT_NO) : manager.getNightMode();
            if (requestedNightMode != requested) { requestedNightMode = requested; if (manager != null) manager.setApplicationNightMode(requested); }
        }
        int background = dark ? Color.rgb(24,28,35) : Color.rgb(243,244,247);
        getWindow().setStatusBarColor(background); getWindow().setNavigationBarColor(background);
        if (Build.VERSION.SDK_INT >= 29) { getWindow().setStatusBarContrastEnforced(false); getWindow().setNavigationBarContrastEnforced(false); }
        int flags = getWindow().getDecorView().getSystemUiVisibility();
        int lightFlags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(dark ? flags & ~lightFlags : flags | lightFlags);
        boolean changed = appliedNightMode == null || appliedNightMode != dark; appliedNightMode = dark;
        if (root != null) { root.setBackgroundColor(background); if (changed) root.dispatchConfigurationChanged(config); }
        if (ui != null) applyWebViewTheme(ui,dark);
        for (Tab tab : tabs) if (tab.view != null) applyWebViewTheme(tab.view,dark);
    }
    @SuppressWarnings("deprecation") private static void applyWebViewTheme(WebView view, boolean dark) {
        view.setBackgroundColor(dark ? Color.rgb(24,28,35) : Color.rgb(243,244,247));
        // WebView derives prefers-color-scheme from its themed Android Context. Never invert site content.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) WebSettingsCompat.setAlgorithmicDarkeningAllowed(view.getSettings(),false);
        if (Build.VERSION.SDK_INT <= 32 && WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) WebSettingsCompat.setForceDark(view.getSettings(),WebSettingsCompat.FORCE_DARK_OFF);
    }
    @Override public void onConfigurationChanged(Configuration config) { super.onConfigurationChanged(config); applyNativeTheme(); changed(); positionPages(); }
    private Object asyncDispatch(String action, JsonObject payload, long generation) throws Exception {
        switch (action) {
            case "download": if (payload.has("headers")) throw new IllegalArgumentException("不接受自定义下载请求头"); return downloads.add(string(payload,"url",""));
            case "importProfile": {
                if (profiles.size() >= 50) throw new IllegalStateException("订阅最多 50 个，请先清理旧项目");
                String url = string(payload,"url",""), pasted = string(payload,"yaml","");
                if (!url.isBlank() && proxy.protectedImport()) throw new IllegalStateException("代理保护期间请粘贴订阅内容或先断开代理");
                if (!url.isBlank() && !pasted.isBlank()) throw new IllegalArgumentException("请只填写订阅地址或粘贴内容中的一项");
                byte[] body = url.isBlank() ? pasted.getBytes(StandardCharsets.UTF_8) :
                    SafeHttp.fetchPublic(url, SafeHttp.PROFILE_LIMIT,"application/yaml, application/x-yaml, text/yaml, text/plain, */*", "clash-verge/v2");
                File decoder = new File(getApplicationInfo().nativeLibraryDir, "libsubscription.so");
                String text = SubscriptionDecoder.decode(decoder, body, string(payload,"format","auto"), string(payload,"password",""));
                MicaProxy.Profile profile = MicaProxy.parseImport(text,string(payload,"name","我的订阅")); saveProfile(profile); profiles.add(profile); changed(); return profile.summary();
            }
            case "removeProfile": {
                MicaProxy.Profile profile = profileById(string(payload,"id",string(payload,"profileId","")));
                if (proxy.protectedProfile(profile.id)) throw new IllegalStateException("请先明确断开代理再删除当前订阅");
                if (profile.id.equals(proxy.snapshot().get("profileId"))) proxy.disconnect();
                profiles.remove(profile); new File(new File(getFilesDir(),"profiles"),profile.id + ".json").delete(); changed(); return null;
            }
            case "connectProxy": { MicaProxy.Profile profile = profileById(string(payload,"id",string(payload,"profileId",""))); proxy.connect(profile,string(payload,"node",profile.selected),generation); saveProfile(profile); return null; }
            case "disconnectProxy": proxy.disconnect(); return null;
            case "selectNode": {
                proxy.requireGeneration(generation);
                String profileId = string(payload,"profileId",string(payload,"id",String.valueOf(proxy.snapshot().get("profileId"))));
                MicaProxy.Profile profile = profileById(profileId);
                String name = string(payload,"node",string(payload,"name",""));
                if (profile.nodes.stream().noneMatch(node -> name.equals(node.get("name")))) throw new IllegalArgumentException("节点不存在");
                if (proxy.enabled()) proxy.connect(profile,name,generation); else profile.selected = name;
                saveProfile(profile); changed(); return null;
            }
            case "checkUpdate": return checkUpdate();
            case "checkNetworkPrivacy": return proxy.checkNetworkPrivacy();
            default: throw new IllegalArgumentException("不支持的异步操作");
        }
    }
    private MicaProxy.Profile profileById(String id) { for (MicaProxy.Profile profile : profiles) if (profile.id.equals(id)) return profile; throw new IllegalArgumentException("订阅不存在"); }
    MicaProxy.Profile activeProfile() { String id = String.valueOf(proxy.snapshot().getOrDefault("profileId","")); return id.isEmpty() ? null : profileById(id); }
    private void saveProfile(MicaProxy.Profile profile) throws Exception {
        File directory = new File(getFilesDir(),"profiles"); if (!directory.isDirectory() && !directory.mkdirs()) throw new IllegalStateException("无法建立私有订阅目录");
        File file = new File(directory,profile.id + ".json"), temp = new File(directory,profile.id + ".tmp");
        try (FileOutputStream output = new FileOutputStream(temp)) { output.write(SafeHttp.JSON.toJson(profile).getBytes(StandardCharsets.UTF_8)); output.getFD().sync(); }
        if (!temp.renameTo(file)) throw new IllegalStateException("订阅无法保存");
    }
    private void loadProfiles() {
        File[] files = new File(getFilesDir(),"profiles").listFiles(); if (files == null) return;
        for (File file : files) { if (profiles.size() >= 50) break; if (!file.getName().matches("[a-f0-9-]{36}\\.json")) continue;
            try (InputStream in = new FileInputStream(file)) {
                MicaProxy.Profile stored = SafeHttp.JSON.fromJson(SafeHttp.text(SafeHttp.limited(in,SafeHttp.PROFILE_LIMIT + 1024 * 1024)), MicaProxy.Profile.class);
                if (stored == null || !ProxyResume.validId(stored.id) || !file.getName().equals(stored.id + ".json")) continue;
                MicaProxy.Profile checked = MicaProxy.parse(SafeHttp.JSON.toJson(Map.of("proxies",stored.nodes)),stored.name);
                checked.id = stored.id; checked.updated = stored.updated; checked.excludedUnsafeTls = Math.max(0,Math.min(3000,stored.excludedUnsafeTls));
                // Do not turn a missing saved selection into an automatic first-node fallback.
                checked.selected = null;
                if (stored.selected != null) for (Map<String,Object> node : checked.nodes)
                    if (stored.selected.equals(node.get("name"))) checked.selected = stored.selected;
                profiles.add(checked);
            } catch (Exception ignored) { }
        } changed();
    }
    private void loadSettings() {
        settings.put("theme","system"); settings.put("connections",8); settings.put("searchEngine","bing"); settings.put("searchTemplate",""); settings.put("downloadLimit",0); settings.put("dns",""); settings.put("restoreSession",true); settings.put("developerMode",false); settings.put("webDebugging",false);
        settings.put("edgeSwipe",false); settings.put("autoHide",true);
        settings.put("credentialHints",true);
        settings.put("bookmarkBar",true);
        settings.put("proxyKillSwitch", true); settings.put("proxyDnsProtection", true);
        settings.put("autoSleep",false); settings.put("autoSleepMinutes",AutoSleep.DEFAULT_MINUTES); settings.put("sleepAllow",List.of());
        try {
            JsonObject saved = SafeHttp.JSON.fromJson(preferences.getString("settings","{}"),JsonObject.class);
            if (saved != null) {
                String theme = string(saved,"theme","system"), engine = string(saved,"searchEngine","bing"), template = string(saved,"searchTemplate","");
                if (List.of("light","dark","system").contains(theme)) settings.put("theme",theme);
                try { template = template.isEmpty() ? "" : SafeHttp.searchTemplate(template); }
                catch (IllegalArgumentException invalid) { template = ""; }
                settings.put("searchTemplate", template);
                if (engine.equals("custom") && !template.isEmpty()) settings.put("searchEngine","custom");
                else if (List.of("bing","duckduckgo").contains(engine)) settings.put("searchEngine",engine);
                double limit = number(saved,"downloadLimit",0);
                if (Double.isFinite(limit) && limit == Math.rint(limit) && DownloadGate.RATES.contains((int) limit))
                    settings.put("downloadLimit",(int) limit);
                int count = (int) number(saved,"connections",8);
                if (List.of(2,4,8,16).contains(count)) connectionCount = count;
                settings.put("connections",connectionCount);
                try { settings.put("dns",String.join(",",SafeHttp.dnsServers(string(saved,"dns","")))); }
                catch (IllegalArgumentException ignored) { }
                for (String key : List.of("restoreSession","developerMode","edgeSwipe","autoHide","proxyKillSwitch","proxyDnsProtection","credentialHints","bookmarkBar"))
                    if (hasBoolean(saved,key)) settings.put(key,saved.get(key).getAsBoolean());
                if (hasBoolean(saved,"autoSleep")) settings.put("autoSleep",saved.get("autoSleep").getAsBoolean());
                double minutes = number(saved,"autoSleepMinutes",AutoSleep.DEFAULT_MINUTES);
                if (Double.isFinite(minutes) && minutes == Math.rint(minutes) && AutoSleep.MINUTES.contains((int) minutes))
                    settings.put("autoSleepMinutes",(int) minutes);
                if (saved.has("sleepAllow") && saved.get("sleepAllow").isJsonArray()) {
                    List<String> values = new ArrayList<>();
                    for (JsonElement entry : saved.getAsJsonArray("sleepAllow"))
                        if (entry.isJsonPrimitive() && entry.getAsJsonPrimitive().isString()) values.add(entry.getAsString());
                    try { settings.put("sleepAllow", AutoSleep.allowList(values)); }
                    catch (IllegalArgumentException ignored) { }
                }
            }
        } catch (Exception ignored) {}
        // Remote inspection is strictly opt-in for this foreground session, even in debug APKs.
        settings.put("webDebugging",false);
        try { siteZoom.restore(preferences.getString("siteZoom","{}")); } catch (ClassCastException ignored) { }
    }
    private void loadState() {
        localStateReady = false;
        loadSettings();
        applyLocalState(LocalState.read(preferences, CredentialVault::openKey));
    }
    private void applyLocalState(LocalState state) {
        if (destroyed || Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("启动资料归属已失效");
        bookmarks.clear(); bookmarks.addAll(state.bookmarks);
        history.clear(); history.addAll(state.history);
        searchQueries.clear(); searchQueries.addAll(state.searchQueries);
        credentials.clear(); credentials.addAll(state.credentials);
        vaultKey = state.vaultKey; credentialsLocked = state.credentialsLocked;
        translationConfig = state.translationConfig; translationConfigLocked = state.translationConfigLocked;
        localStateReady = true;
    }
    private void requireLocalState() {
        if (!localStateReady || destroyed)
            throw new ActionErrors.Failure(ActionErrors.Code.BRIDGE_UNAVAILABLE,"启动资料未就绪，未开放资料操作");
    }
    private void readRecords(String key, List<Map<String,Object>> target, int limit) {
        try { LocalState.readRecords(key,preferences.getString(key,"[]"),target,limit); }
        catch (ClassCastException ignored) { }
    }
    private void restoreTabs() {
        restoringSession = true;
        try {
            SessionState.State saved = SessionState.decode(Boolean.TRUE.equals(settings.get("restoreSession")) ? preferences.getString("session","[]") : "[]");
            for (SessionState.Entry entry : saved.tabs) {
                if (!HOME.equals(entry.url) && !SafeHttp.webUrl(entry.url)) continue;
                Tab tab = new Tab(); tab.id = entry.id; tab.url = entry.url; tab.title = entry.title; tab.pinned = entry.pinned;
                tab.lastActiveAt = System.currentTimeMillis();
                applyZoom(tab); tabs.add(tab);
            }
            activeId = saved.activeId;
            if (tabs.isEmpty()) { Tab tab = new Tab(); tab.lastActiveAt = System.currentTimeMillis(); tabs.add(tab); activeId = tab.id; }
            else if (active() == null) activeId = tabs.get(0).id;
            lastNormalId = activeId;
            // The full ordered session and active identity exist before a WebView can emit callbacks.
            loadExisting(active());
        } finally { restoringSession = false; }
    }
    private void replaceBookmarks(List<Map<String,Object>> next) {
        requireLocalState();
        if (bookmarksWriteBlocked) throw new ActionErrors.Failure(ActionErrors.Code.ROLLBACK_FAILED,"请先核对收藏存储");
        try { BrowserLibrary.persist(SafeHttp.JSON.toJson(bookmarks),SafeHttp.JSON.toJson(next),
            value -> preferences.edit().putString("bookmarks",value).commit()); }
        catch (ActionErrors.Failure failure) { if (failure.code == ActionErrors.Code.ROLLBACK_FAILED) bookmarksWriteBlocked = true; throw failure; }
        bookmarks.clear(); bookmarks.addAll(next); bookmarkRevision++; changed();
    }
    private void saveLocal() {
        if (!localStateReady || destroyed) return;
        android.content.SharedPreferences.Editor editor = preferences.edit().putString("settings",SafeHttp.JSON.toJson(settings))
            .putString("history",SafeHttp.JSON.toJson(history)).putString("searchQueries",SafeHttp.JSON.toJson(searchQueries));
        if (!bookmarksWriteBlocked) editor.putString("bookmarks",SafeHttp.JSON.toJson(bookmarks));
        editor.apply();
    }
    private void saveSession() {
        if (!localStateReady || destroyed) return;
        if (active() != null && !active().isPrivate) lastNormalId = activeId;
        if (restoringSession || !Boolean.TRUE.equals(settings.get("restoreSession"))) return;
        List<SessionState.Entry> saved = new ArrayList<>();
        for (Tab tab : tabs) if (!tab.isPrivate) saved.add(new SessionState.Entry(tab.id,tab.url,tab.title,tab.isPrivate,tab.pinned));
        preferences.edit().putString("session",SessionState.encode(saved,lastNormalId)).apply();
    }
    private void recordHistory(Tab tab) {
        if (tab.isPrivate || !tabs.contains(tab) || !SafeHttp.webUrl(tab.url) || !tab.error.isEmpty() || tab.scriptBlocked || !tab.titleReady) return;
        tab.lastVisit = BrowserLibrary.visit(history,tab.url,tab.title,System.currentTimeMillis());
        historyRevision++; saveLocal();
    }
    private void recordSearchQuery(String input, boolean isPrivate) {
        if (isPrivate) return;
        List<Map<String,Object>> next = BrowserLibrary.recordQuery(searchQueries,input,System.currentTimeMillis());
        if (next == null) return;
        searchQueries.clear(); searchQueries.addAll(next);
        searchQueryRevision++; saveLocal();
    }
    private void persistCredentials(List<Map<String,Object>> next) {
        requireLocalState();
        if (credentialsLocked || vaultKey == null) throw new ActionErrors.Failure(ActionErrors.Code.VAULT_LOCKED,"密码本已锁定或本机密钥不可用，未修改任何记录");
        try {
            String encoded = CredentialVault.encrypt(SafeHttp.JSON.toJson(next).getBytes(java.nio.charset.StandardCharsets.UTF_8), vaultKey);
            if (encoded.length() > CredentialVault.MAX_ENCRYPTED_BYTES) throw new ActionErrors.Failure(ActionErrors.Code.CAPACITY_EXCEEDED,"密码本数据过大，未修改记录");
            if (!preferences.edit().putString("credentialVault",encoded).commit())
                throw new ActionErrors.Failure(ActionErrors.Code.SAVE_FAILED,"密码本写入本机存储失败，未修改记录");
        } catch (ActionErrors.Failure failure) { throw failure; }
        catch (Exception e) { throw new ActionErrors.Failure(ActionErrors.Code.SAVE_FAILED,"密码本加密保存失败，未修改记录",e); }
    }
    private String credentialProgram() {
        if (credentialFormProgram == null) {
            try (InputStream input = getAssets().open("credential-form.js")) {
                credentialFormProgram = SafeHttp.text(SafeHttp.limited(input,64 * 1024));
            } catch (IOException unavailable) { throw new IllegalStateException("未能加载表单填充组件"); }
        }
        return credentialFormProgram;
    }
    private void refreshCredentialMonitor(Tab tab) {
        if (tab.isPrivate || tab.view == null || destroyed) return;
        WebView web = tab.view;
        if (tab.credentialHandler != null) { tab.credentialHandler.remove(); tab.credentialHandler = null; }
        web.evaluateJavascript("window.__micaCredentialEnabled=false",null);
        if (Boolean.FALSE.equals(settings.get("credentialHints")) || credentialsLocked ||
                !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) || !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return;
        if (!tab.credentialBridge) {
            // Write-only, bounded submission candidates. No reply proxy, passwords, vault access or general native RPC.
            WebViewCompat.addWebMessageListener(web,"__micaCredentialSubmit",java.util.Set.of("*"),(source,message,sourceOrigin,isMainFrame,replyProxy) -> {
                if (!isMainFrame || message.getType() != WebMessageCompat.TYPE_STRING || destroyed || !foreground || !hasWindowFocus() ||
                        tab != active() || web != tab.view || tab.isPrivate || !viewportVisible || !web.isShown() || credentialsLocked ||
                        Boolean.FALSE.equals(settings.get("credentialHints"))) return;
                long now = android.os.SystemClock.elapsedRealtime();
                if (now - tab.credentialMessageAt < 700) return;
                tab.credentialMessageAt = now;
                String raw = message.getData();
                if (raw == null || raw.length() > 8192) return;
                try {
                    JsonObject data = SafeHttp.JSON.fromJson(raw,JsonObject.class);
                    String url = string(data,"url","");
                    if (!url.equals(web.getUrl()) || !CredentialSubmissions.origin(url).equals(CredentialSubmissions.origin(sourceOrigin.toString()))) return;
                    if (credentialSubmissions.receive(tab,data)) main.postDelayed(() -> credentialSubmissions.has(tab),90000);
                } catch (RuntimeException invalid) { }
            });
            tab.credentialBridge = true;
        }
        if (credentialMonitorProgram == null) {
            try (InputStream input = getAssets().open("credential-monitor.js")) { credentialMonitorProgram = SafeHttp.text(SafeHttp.limited(input,64 * 1024)); }
            catch (IOException unavailable) { return; }
        }
        String program = "(()=>{if(window!==window.top||!(location.protocol==='https:'||location.protocol==='http:'&&['localhost','127.0.0.1','[::1]'].includes(location.hostname)))return;window.__micaCredentialEnabled=true;if(window.__micaCredentialWatchInstalled)return;window.__micaCredentialWatchInstalled=true;("
            + credentialMonitorProgram + ")(value=>window.__micaCredentialSubmit.postMessage(JSON.stringify(value))," + credentialProgram() + ",()=>window.__micaCredentialEnabled===true);})()";
        tab.credentialHandler = WebViewCompat.addDocumentStartJavaScript(web,program,java.util.Set.of("*"));
        if (!HOME.equals(tab.url)) web.evaluateJavascript(program,null);
    }
    private void credentialSubmission(JsonObject payload, String request) {
        Tab tab = regularPage(payload);
        if (credentialsLocked || Boolean.FALSE.equals(settings.get("credentialHints"))) { credentialSubmissions.clear(tab.id); reply(request,null,null); return; }
        String operation = string(payload,"operation","");
        if (operation.equals("dismiss")) { credentialSubmissions.clear(tab.id); reply(request,null,null); return; }
        if (operation.equals("confirm")) {
            BrowserLibrary.checkRevision(payload,credentialRevision);
            JsonObject draft = credentialSubmissions.confirm(tab,string(payload,"id",""),credentials);
            List<Map<String,Object>> next = CredentialVault.upsert(credentials,draft,System.currentTimeMillis());
            persistCredentials(next); credentials.clear(); credentials.addAll(next); credentialRevision++;
            credentialSubmissions.clear(tab.id); changed(); reply(request,Map.of("saved",true),null); return;
        }
        if (!operation.equals("status")) throw new IllegalArgumentException("密码提示操作无效");
        if (!credentialSubmissions.has(tab)) { reply(request,null,null); return; }
        checkCredentialPage(tab,true,null);
        String code = "({form:!!(" + formCall(tab,"hint",false,null) + "),failed:Array.from(document.querySelectorAll('[role=\"alert\"],[aria-invalid=\"true\"],.error,.invalid-feedback')).slice(0,100).some(el=>el.getBoundingClientRect().width>0&&getComputedStyle(el).visibility==='visible'&&(el.getAttribute('aria-invalid')==='true'||!!el.textContent.trim()))})";
        runCredentialScript(tab,payload,request,code,value -> reply(request,value == null ? null : credentialSubmissions.status(tab,credentials,
            value.has("form") && value.get("form").getAsBoolean(),value.has("failed") && value.get("failed").getAsBoolean()),null));
    }
    private static boolean focusedCredential(JsonObject payload) {
        return hasBoolean(payload,"focused") && payload.get("focused").getAsBoolean();
    }
    private void checkCredentialPage(Tab tab, boolean focused, String recordUrl) {
        if (credentialsLocked) throw new IllegalStateException("密码本已锁定");
        String origin = CredentialSubmissions.origin(tab.url);
        if (origin.isEmpty() || recordUrl != null && !origin.equals(CredentialSubmissions.origin(recordUrl)))
            throw new IllegalStateException("只能在完全匹配的 HTTPS 网站或 HTTP 本机回环地址使用密码本");
        if (focused && (!hasWindowFocus() || !viewportVisible || !tab.view.isShown()))
            throw new IllegalStateException("请先切换到当前网页");
    }
    private String formCall(Tab tab, String action, boolean focused, Map<String,Object> data) {
        return credentialProgram() + "(" + SafeHttp.JSON.toJson(action) + "," + SafeHttp.JSON.toJson(tab.url)
            + "," + focused + "," + SafeHttp.JSON.toJson(data) + ")";
    }
    private void credentialHintAsync(JsonObject payload, String request) {
        Tab tab = regularPage(payload);
        checkCredentialPage(tab,true,null);
        WebView web = tab.view;
        if (credentialRequest != null) { reply(request,null,null); return; }
        web.evaluateJavascript(formCall(tab,"hint",true,null), raw -> {
            if (destroyed) return;
            String kind = "";
            if (foreground && hasWindowFocus() && tab == active() && web == tab.view && web.isShown() && matchesPage(tab,payload)) {
                try { kind = string(SafeHttp.JSON.fromJson(raw,JsonObject.class),"kind",""); } catch (RuntimeException ignored) {}
            }
            reply(request,kind.equals("login") || kind.equals("register") ? kind : null,null);
        });
    }
    private void runCredentialScript(Tab tab, JsonObject payload, String request, String program, java.util.function.Consumer<JsonObject> callback) {
        credentialRequest = request;
        WebView web = tab.view;
        try {
            web.evaluateJavascript(program, raw -> {
                if (destroyed || !request.equals(credentialRequest)) return;
                credentialRequest = null;
                if (tab != active() || web != tab.view || !foreground || !matchesPage(tab,payload)) {
                    reply(request,null,"网页已变化，请重试"); return;
                }
                JsonObject value = null;
                try { value = SafeHttp.JSON.fromJson(raw == null ? "null" : raw, JsonObject.class); } catch (RuntimeException ignored) {}
                try { callback.accept(value); }
                catch (RuntimeException invalid) { reply(request,null,"当前表单不可用"); }
            });
        } catch (RuntimeException failure) {
            credentialRequest = null;
            throw new IllegalStateException("未能执行网页表单操作");
        }
        main.postDelayed(() -> {
            if (request.equals(credentialRequest)) { credentialRequest = null; reply(request,null,"网页表单操作超时"); }
        }, 15000);
    }
    private void fillCredentialAsync(JsonObject payload, String request) {
        Tab tab = regularPage(payload);
        String id = string(payload,"id","");
        Map<String,Object> found = null;
        for (Map<String,Object> row : credentials) if (id.equals(row.get("id"))) { found = row; break; }
        if (found == null || credentialsLocked) throw new IllegalStateException("密码记录不可用");
        if (credentialRequest != null) throw new IllegalStateException("正在处理另一个表单操作");
        checkCredentialPage(tab,focusedCredential(payload),String.valueOf(found.get("url")));
        Map<String,Object> cred = new LinkedHashMap<>();
        cred.put("username",found.get("username")); cred.put("password",found.get("password"));
        final String rowLabel = String.valueOf(found.get("label"));
        runCredentialScript(tab, payload, request, formCall(tab,"fill",focusedCredential(payload),cred), value -> {
            if (value == null) { reply(request,null,"未能读取当前页面的输入框"); return; }
            Map<String,Object> out = new LinkedHashMap<>();
            out.put("filledUser",value.has("filledUser") && value.get("filledUser").getAsBoolean());
            out.put("filledPassword",value.has("filledPassword") && value.get("filledPassword").getAsBoolean());
            out.put("hasPasswordField",value.has("hasPasswordField") && value.get("hasPasswordField").getAsBoolean());
            out.put("label",rowLabel);
            reply(request,out,null);
        });
    }
    private void captureCredentialAsync(JsonObject payload, String request) {
        Tab tab = regularPage(payload);
        if (credentialRequest != null) throw new IllegalStateException("正在处理另一个表单操作");
        checkCredentialPage(tab,focusedCredential(payload),null);
        runCredentialScript(tab, payload, request, formCall(tab,"capture",focusedCredential(payload),null), value -> {
            if (value == null) { reply(request,null,"请在当前网站的登录或注册表单中操作"); return; }
            if (value.has("mismatch")) { reply(request,null,"两次输入的密码不一致"); return; }
            String username = string(value,"username",""), password = string(value,"password","");
            if (username.length() > 200 || password.length() > 512) { reply(request,null,"账号或密码过长，未读取"); return; }
            okhttp3.HttpUrl page = SafeHttp.url(tab.url,false);
            Map<String,Object> out = new LinkedHashMap<>();
            out.put("url",page.newBuilder().encodedPath("/").query(null).fragment(null).build().toString());
            out.put("label",page.host());
            out.put("username",username);
            out.put("password",password);
            reply(request,out,null);
        });
    }
    private static String cleanTitle(String title, String url) { return LocalState.cleanTitle(title,url); }
    private static String string(JsonObject object,String key,String fallback) { try { if (object != null && object.has(key) && object.get(key).isJsonPrimitive() && object.get(key).getAsJsonPrimitive().isString()) return object.get(key).getAsString(); } catch (Exception ignored) {} return fallback; }
    private static double number(JsonObject object,String key,double fallback) { try { if (object.has(key) && object.get(key).isJsonPrimitive() && object.get(key).getAsJsonPrimitive().isNumber()) { double value = object.get(key).getAsDouble(); return Double.isFinite(value) ? value : fallback; } } catch (Exception ignored) {} return fallback; }
    private void requestNotifications() { if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},71); }
    private void openDownload(String id) {
        File file = downloads.completed(id); Uri uri = FileProvider.getUriForFile(this,getPackageName() + ".files",file);
        String name = file.getName(); String extension = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT) : "";
        String type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension); if (type == null) type = "application/octet-stream";
        Intent intent = new Intent(Intent.ACTION_VIEW).setDataAndType(uri,type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(Intent.createChooser(intent,"打开已下载文件")); } catch (ActivityNotFoundException e) { toast("没有能打开该文件的应用"); }
    }
    private void openOfficialRelease(String raw) { String url = SafeHttp.url(raw,true).toString(); if (!(url.equals(RELEASE_PAGE) || url.equals(RELEASE_PAGE + "/") || url.startsWith(RELEASE_PAGE + "/tag/"))) throw new IllegalArgumentException("只允许打开 Mica 官方 GitHub Release 页面"); confirmExternal(url); }
    private void confirmExternal(String url) { new AlertDialog.Builder(this).setTitle("打开官方项目页面？").setMessage("将在系统浏览器打开 GitHub 上的 Mica 页面。更新不会静默下载或安装。").setNegativeButton("取消",null).setPositiveButton("打开",(dialog,which) -> { try { startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)); } catch (ActivityNotFoundException e) { toast("没有可打开链接的外部浏览器"); } }).show(); }
    private void confirmExternalScheme(String url, String sourcePage) {
        if (!foreground || destroyed || externalDialog != null) return;
        String safe = SafeHttp.externalSchemeUrl(url);
        if (safe == null) return;
        String scheme = safe.split(":")[0].toLowerCase(java.util.Locale.ROOT);
        String host = ""; try { host = Uri.parse(sourcePage).getHost(); } catch (RuntimeException ignored) {}
        String shown = safe.length() > 240 ? safe.substring(0,240) + "…" : safe;
        AlertDialog dialog = new AlertDialog.Builder(this)
            .setTitle("打开外部应用？")
            .setMessage("来源：" + (host == null || host.isEmpty() ? "浏览器页面" : host) + "\n协议：" + scheme + "\n\n" + shown + "\n\n外部程序可能读取链接中的参数（如订阅或配置密钥），请仅在你信任来源页面时继续。")
            .setNegativeButton("取消",null)
            .setPositiveButton("打开",(d,which) -> launchExternalScheme(safe))
            .setOnDismissListener(d -> externalDialog = null)
            .create();
        externalDialog = dialog;
        dialog.show();
    }
    private void launchExternalScheme(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException e) { toast("没有安装能打开此链接的应用"); }
        catch (SecurityException e) { toast("系统阻止打开该外部应用"); }
    }
    private Map<String,Object> checkUpdate() throws IOException {
        byte[] bytes;
        try { bytes = SafeHttp.fetchPublic(UPDATE_API,1024 * 1024,"application/vnd.github+json"); }
        catch (IOException error) { return updateFailure(error,BuildConfig.DEBUG); }
        return parseReleaseUpdate(SafeHttp.JSON.fromJson(SafeHttp.text(bytes),JsonObject.class),BuildConfig.VERSION_NAME,BuildConfig.DEBUG);
    }
    static Map<String,Object> updateFailure(IOException error,boolean development) throws IOException {
        if (!(error instanceof SafeHttp.HttpStatusException) || ((SafeHttp.HttpStatusException)error).status != 404) throw error;
        Map<String,Object> result = new LinkedHashMap<>(); result.put("available",false); result.put("channel","stable"); result.put("url",RELEASE_PAGE); result.put("notes","");
        result.put("message",updateMessage("暂无公开正式版本；目前仅检查 GitHub 稳定通道，草稿和预发布不参与更新。",development)); return result;
    }
    private static String updateMessage(String message,boolean development) {
        return development ? message + " 当前为 .dev 开发预览包；仅匹配开发 APK，需手动核验安装。同一调试签名无法保证，可能不能覆盖安装；生产包不会覆盖 .dev。" : message;
    }
    static Map<String,Object> parseReleaseUpdate(JsonObject release,String current,boolean development) {
        if (release == null) throw new IllegalArgumentException("GitHub Release 响应格式无效");
        String tag = string(release,"tag_name",""); Matcher version = parseVersion(tag);
        if (version.group(4) != null || !explicitFalse(release,"draft") || !explicitFalse(release,"prerelease")) throw new IllegalArgumentException("稳定更新通道只接受已公开的正式版本");
        String page = SafeHttp.url(RELEASE_PAGE,true).newBuilder().addPathSegment("tag").addPathSegment(tag).build().toString();
        if (!page.equals(string(release,"html_url",""))) throw new IllegalArgumentException("GitHub Release 不是 Mica 官方发布页");
        String base = tag.startsWith("v") ? tag.substring(1) : tag;
        String appVersion = base + (development ? "-dev" : ""), name = "Mica-" + appVersion + "-Android-arm64.apk";
        String download = SafeHttp.url(RELEASE_PAGE,true).newBuilder().addPathSegment("download").addPathSegment(tag).addPathSegment(name).build().toString();
        Map<String,Object> matched = null;
        if (release.has("assets") && release.get("assets").isJsonArray()) for (JsonElement item : release.getAsJsonArray("assets")) {
            if (!item.isJsonObject()) continue; JsonObject asset = item.getAsJsonObject(); long size = releaseAssetSize(asset);
            if (name.equals(string(asset,"name","")) && "uploaded".equals(string(asset,"state","")) && size > 0 && download.equals(string(asset,"browser_download_url",""))) {
                matched = Map.of("name",name,"size",size,"url",download); break;
            }
        }
        // A stable tag may contain a .dev artifact; compare that APK's version, not the stable tag.
        boolean newer = compareVersions(appVersion,current) > 0;
        String message = matched == null ? "正式版本 " + tag + " 暂未提供有效的 Android arm64 " + (development ? ".dev 开发" : "生产") + "安装包。"
            : !newer ? "当前已是最新" + (development ? "开发预览包（稳定通道）" : "正式版本") + "。"
            : "发现" + (development ? "匹配 .dev 的开发预览包 " + appVersion : "新正式版本 " + tag) + "；请在官方发布页核验后手动安装。";
        Map<String,Object> result = new LinkedHashMap<>(); result.put("available",newer && matched != null); result.put("version",tag); result.put("url",page); result.put("asset",matched); result.put("channel","stable"); result.put("message",updateMessage(message,development));
        String body = string(release,"body",""); result.put("notes",body.substring(0,Math.min(body.length(),8000))); return result;
    }
    private static boolean explicitFalse(JsonObject object,String key) {
        JsonElement value = object.get(key); return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() && !value.getAsBoolean();
    }
    private static long releaseAssetSize(JsonObject asset) {
        JsonElement value = asset.get("size");
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() || value.getAsString().length() > 32) return 0;
        try { long size = new BigDecimal(value.getAsString()).longValueExact(); return size > 0 && size <= 9007199254740991L ? size : 0; }
        catch (ArithmeticException | NumberFormatException ignored) { return 0; }
    }
    // Same bounded SemVer subset as shared/core.cjs: optional v, no build metadata, max 128 characters.
    private static final Pattern VERSION_PATTERN = Pattern.compile("^v?(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?$");
    private static Matcher parseVersion(String value) {
        if (value == null || value.length() > 128) throw new IllegalArgumentException("版本号格式无效（最多 128 字符，不支持 build metadata）");
        Matcher parsed = VERSION_PATTERN.matcher(value);
        if (!parsed.matches()) throw new IllegalArgumentException("版本号格式无效（不支持 build metadata）");
        if (parsed.group(4) != null) for (String identifier : parsed.group(4).split("\\.",-1)) if (identifier.matches("0[0-9]+")) throw new IllegalArgumentException("数字预发布标识符不得有前导零");
        return parsed;
    }
    static int compareVersions(String a,String b) {
        Matcher x = parseVersion(a), y = parseVersion(b);
        for (int i = 1; i <= 3; i++) { int compared = new BigInteger(x.group(i)).compareTo(new BigInteger(y.group(i))); if (compared != 0) return compared; }
        String left = x.group(4), right = y.group(4); if (java.util.Objects.equals(left,right)) return 0; if (left == null) return 1; if (right == null) return -1;
        String[] ls = left.split("\\.",-1), rs = right.split("\\.",-1); for (int i = 0; i < Math.max(ls.length,rs.length); i++) { if (i >= ls.length) return -1; if (i >= rs.length) return 1; if (ls[i].equals(rs[i])) continue; boolean ln = ls[i].matches("[0-9]+"), rn = rs[i].matches("[0-9]+"); if (ln && rn) return new BigInteger(ls[i]).compareTo(new BigInteger(rs[i])); if (ln != rn) return ln ? -1 : 1; return ls[i].compareTo(rs[i]); } return 0;
    }
    @Override public void onPictureInPictureModeChanged(boolean enabled,Configuration config) {
        super.onPictureInPictureModeChanged(enabled,config);
        if (videoRoom==null) return;
        videoRoom.pipChanged(enabled);
        pipCover=enabled && !videoRoom.active();
        if (ui!=null) ui.setVisibility(pipCover ? View.INVISIBLE : View.VISIBLE);
        positionPages();
    }
    @Override protected void onStop() {
        if (videoRoom!=null && videoRoom.active()) {
            finishVideo();
            for (Tab tab:tabs) if (tab.view!=null) tab.view.onPause();
        }
        super.onStop();
    }
    @Override protected void onResume() {
        super.onResume(); foreground = true; applyNativeTheme();
        if (!isInPictureInPictureMode()) { pipCover=false; if (ui!=null) ui.setVisibility(View.VISIBLE); }
        if (ui != null) ui.onResume();
        for (Tab tab : tabs) if (tab.view != null) tab.view.onResume();
        if (viewportState.protectedWindow && !hasPrivateTabs()) { invalidateViewport(); changed(); }
        positionPages();
        if (webUploads != null) webUploads.resume();
        synchronized (backupSelection) { backupSelection.resume(true); }
        if (credentialPickerCompletion != null) {
            Runnable complete = credentialPickerCompletion; credentialPickerCompletion = null; complete.run();
        }
    }
    @Override protected void onPause() {
        credentialSubmissions.clear(null);
        if (credentialImportDialog != null) credentialImportDialog.cancel();
        if (moreMenu != null) moreMenu.dismiss();
        boolean pip=videoRoom!=null && videoRoom.inPip();
        boolean uploadPicker = webUploads != null && webUploads.pause();
        if (!pip) { pollUserScripts(active(), false); leavePage(active(), uploadPicker); }
        foreground=false;
        if (viewportState.protectedWindow) invalidateViewport();
        setWebDebugging(false);
        if (pendingInstall!=null) pendingInstall.cancel();
        if (pendingDebugging!=null) pendingDebugging.cancel();
        if (downloads!=null) downloads.pauseAll();
        if (ui!=null) ui.onPause();
        for (Tab tab:tabs) if (tab.view!=null && !(pip && videoRoom.owns(tab.view))) tab.view.onPause();
        saveLocal(); saveSession(); changed(); positionPages(); super.onPause();
    }
    @Override public void onBackPressed() {
        if (videoRoom!=null && videoRoom.active()) { finishVideo(); return; }
        if (immersive && active() != null) { setImmersive(active(),false); return; }
        // Trusted chrome closes its top overlay before the non-occluding find bar.
        if (chromeOverlay || chromeFinding) { send(Map.of("type","ui","command","backOverlay")); return; }
        Tab tab = active();
        if (tab != null && !HOME.equals(tab.url) && (viewportVisible || !tab.error.isEmpty())) {
            if (tab.view != null && tab.view.canGoBack()) historyStep(tab,PageMotion.BACK);
            else navigate(tab,HOME);
        } else super.onBackPressed();
    }
    @Override protected void onDestroy() {
        if (webUploads != null) webUploads.close();
        credentialSubmissions.clear(null);
        credentialPickerCompletion = null;
        if (credentialImportDialog != null) credentialImportDialog.cancel();
        if (moreMenu != null) moreMenu.dismiss();
        if (translations != null) translations.close();
        synchronized (backupSelection) { backupSelection.clear(); }
        pickerRequest = null; pickerBackupPassphrase = ""; pickerBackupStartSettings = ""; pickerBackupCategories = "";
        setWebDebugging(false); if (pendingInstall != null) pendingInstall.cancel(); if (pendingDebugging != null) pendingDebugging.cancel(); if (externalDialog != null) externalDialog.dismiss();
        if (pageSave != null) pageSave.cancel();
        proxy.closing();
        destroyed = true; if (downloads != null) downloads.shutdown(); operations.execute(() -> proxy.shutdown()); operations.shutdown(); sender.shutdown();
        for (Tab tab : tabs) disposePage(tab);
        tabs.clear(); workspace.clear(); siteZoom.clearPrivate(); privateSession.end();
        if (ui != null) { ui.removeJavascriptInterface("MicaAndroid"); ui.stopLoading(); root.removeView(ui); ui.destroy(); ui = null; } main.removeCallbacksAndMessages(null); super.onDestroy();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        if (webUploads != null) state.putInt("webUploadCode", webUploads.nextCode());
        super.onSaveInstanceState(state);
    }
}
