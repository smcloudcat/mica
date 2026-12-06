package com.mica.browser;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.mica.browser.app.AppExecutors;
import com.mica.browser.app.IntentRouter;
import com.mica.browser.app.Logs;
import com.mica.browser.browser.BrowserTab;
import com.mica.browser.browser.Navigator;
import com.mica.browser.browser.TabManager;
import com.mica.browser.ui.ChromeController;
import com.mica.browser.ui.SheetHost;
import com.mica.browser.net.DnsCoordinator;
import com.mica.browser.net.ProxyCoordinator;
import com.mica.browser.data.Db;
import com.mica.browser.data.Prefs;
import com.mica.browser.devtools.DevTools;
import com.mica.browser.plugin.PluginEngine;
import com.mica.browser.plugin.PluginStore;
import com.mica.browser.dns.DnsState;
import com.mica.browser.proxy.MihomoCore;
import com.mica.browser.proxy.ProxyBrain;
import com.mica.browser.proxy.ProxyEntry;
import com.mica.browser.proxy.ProxyManager;
import com.mica.browser.proxy.ProxyStore;
import com.mica.browser.search.SearchEngines;
import com.mica.browser.ui.Backdrop;
import com.mica.browser.ui.FrostView;
import com.mica.browser.ui.HomeView;
import com.mica.browser.ui.IconView;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;
import com.mica.browser.ui.sheets.DnsSheet;
import com.mica.browser.ui.sheets.ListSheet;
import com.mica.browser.ui.sheets.MenuSheet;
import com.mica.browser.ui.sheets.PromptSheet;
import com.mica.browser.ui.sheets.PluginsSheet;
import com.mica.browser.ui.sheets.ProxySheet;
import com.mica.browser.ui.sheets.DevSheet;
import com.mica.browser.ui.sheets.SettingsSheet;
import com.mica.browser.ui.sheets.TabsOverlay;
import com.mica.browser.web.BrowserFactory;
import com.mica.browser.web.BrowserHost;
import com.mica.browser.web.ReadMode;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity
        implements BrowserHost, HomeView.Listener,
        IntentRouter.Host, DnsCoordinator.Host, ProxyCoordinator.Host,
        TabManager.Host, Navigator.Host, SheetHost.Host, ChromeController.Host {

    private Theme theme;
    private boolean dark;

    private FrameLayout root;
    private FrameLayout contentHost;
    private FrameLayout fullscreenHost;
    private HomeView home;
    private com.mica.browser.ui.ErrorView errorView;

    private TabManager tabManager;
    private Navigator navigator;
    private ChromeController chrome;

    private SheetHost sheets;
    private TabsOverlay tabsOverlay;

    private ValueCallback<Uri[]> fileCallback;
    private static final int REQ_FILE = 0x11;

    private static final int REQ_PLUGIN = 0x44;
    private IntentRouter intentRouter;
    private DnsCoordinator dns;
    private ProxyCoordinator proxy;

    // ---------------------------------------------------------------- 生命周期

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Prefs.init(this);
        dark = resolveDark();
        theme = dark ? Theme.dark() : Theme.light();
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(theme.bg));
        if (Build.VERSION.SDK_INT >= 29) {
            w.setNavigationBarContrastEnforced(false);
            w.setStatusBarContrastEnforced(false);
        }
        applySystemUi();
        PluginStore.seedBuiltins(this);
        tabManager = new TabManager(this, this, this);
        navigator = new Navigator(this, this, this);
        sheets = new SheetHost(this, this);
        intentRouter = new IntentRouter(this, this);
        dns = new DnsCoordinator(this, this);
        proxy = new ProxyCoordinator(this, this);
        buildUi();
        // 优先恢复上次的标签；没有记录才开新标签页
        boolean restored = restoreTabs();
        if (!restored) newTab(false);
        maybeAskNotify();
        intentRouter.handle(getIntent(), restored);
        proxy.bindCoreWatcher();
        proxy.bindBrain();
        proxy.restore();
        proxy.autoUpdateSubs();
    }

    private boolean resolveDark() {
        int mode = Prefs.theme(this);
        if (mode == 2) return true;
        if (mode == 1) return false;
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private void applySystemUi() {
        Window win = getWindow();
        View decor = win.getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            win.setDecorFitsSystemWindows(false);
        }
        // 状态栏底色跟主题走：部分 ROM 对“透明”状态栏会退回纯黑，
        // 直接把这块涂成主题背景色，视觉上才连成一片
        win.setStatusBarColor(theme.bg);
        win.setNavigationBarColor(Color.TRANSPARENT);
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        if (!dark) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (!dark && Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        decor.setSystemUiVisibility(flags);
    }

    /** 网页内容顶部要避让的高度：状态栏 +（工具栏展开时的）工具栏高度。 */
    private int resDimen(String name, int fallbackDp) {
        int id = getResources().getIdentifier(name, "dimen", "android");
        if (id > 0) {
            int px = getResources().getDimensionPixelSize(id);
            if (px > 0) return px;
        }
        return Ui.dpi(this, fallbackDp);
    }

    // ---------------------------------------------------------------- UI 构建

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(theme.bg);
        setContentView(root);

        contentHost = new FrameLayout(this);
        contentHost.setLayoutParams(Ui.match());
        root.addView(contentHost);
        Backdrop.attachSource(contentHost);
        Backdrop.attachSheetSource(root);

        home = new HomeView(this, theme, this);
        home.setLayoutParams(Ui.match());
        root.addView(home);

        // 页面错误占位：加在工具栏之前，保证工具栏浮在它上面，
        // 自身用 padding 让开顶部地址栏 / 底部导航栏，内容不会被遮挡
        errorView = new com.mica.browser.ui.ErrorView(this, theme,
                new com.mica.browser.ui.ErrorView.Listener() {
                    @Override
                    public void onRetry() {
                        retryFailedPage();
                    }

                    @Override
                    public void onHome() {
                        showHome();
                    }

                    @Override
                    public void onCopy(String url) {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm == null) return;
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("url", url));
                        toast("链接已复制");
                    }
                });
        errorView.setVisibility(View.GONE);
        root.addView(errorView, Ui.match());

        chrome = new ChromeController(this, this);
        chrome.build();

        fullscreenHost = new FrameLayout(this);
        fullscreenHost.setVisibility(View.GONE);
        fullscreenHost.setBackgroundColor(0xFF000000);
        root.addView(fullscreenHost, Ui.match());

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top, bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets sb = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                top = sb.top;
                bottom = sb.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            chrome.setInsets(top > 0 ? top : resDimen("status_bar_height", 24),
                    bottom > 0 ? bottom : resDimen("navigation_bar_height", 24));
            return insets;
        });
        chrome.setInsets(resDimen("status_bar_height", 24),
                resDimen("navigation_bar_height", 24));
        root.requestApplyInsets();
        updateHomeStatus();
    }

    // ---------------------------------------------------------------- 标签管理（薄壳）

    public BrowserTab current() {
        return tabManager.current();
    }

    /** 给面板读当前页状态用。 */
    public BrowserTab currentTab() {
        return tabManager.current();
    }

    public List<BrowserTab> tabs() {
        return tabManager.all();
    }

    public int currentIndex() {
        return tabManager.currentIndex();
    }

    public Theme theme() {
        return theme;
    }

    public boolean isDark() {
        return dark;
    }

    public void newTab(boolean incognito) {
        tabManager.newTab(incognito);
    }

    public void selectTab(int index) {
        tabManager.select(index);
    }

    public void closeTab(int index) {
        tabManager.close(index);
    }

    public void closeAllTabs() {
        tabManager.closeAll();
    }

    public void reopenAsIncognito() {
        tabManager.reopenAsIncognito();
    }

    /** 从数据库恢复上次的标签；false 表示需要新建一个。 */
    private boolean restoreTabs() {
        return tabManager.restore();
    }

    /** 进程随时可能被回收，退到后台前先把标签快照落盘。 */
    private void saveTabs() {
        tabManager.save();
    }

    /** 让错误占位页与当前标签页的错误状态保持一致。 */
    private void syncErrorView() {
        if (errorView == null) return;
        BrowserTab t = current();
        if (t == null || t.isHome || !t.error) {
            errorView.hide();
        } else {
            errorView.show(t.errorUrl, t.errorCode, t.errorDesc);
        }
    }

    /** 错误页上的「重新加载」。 */
    private void retryFailedPage() {
        BrowserTab t = current();
        if (t == null || t.web == null) return;
        String url = t.errorUrl != null && !t.errorUrl.isEmpty() ? t.errorUrl : t.url;
        t.error = false;
        if (errorView != null) errorView.hide();
        if (url == null || url.isEmpty()) {
            reload();
            return;
        }
        t.url = url;
        t.web.loadUrl(url);
        updateAddressDisplay();
    }

    public void updateHomeStatus() {
        if (home == null) return;
        StringBuilder sb = new StringBuilder();
        if (DnsState.running && !"system".equals(DnsState.serverId)) {
            sb.append("DNS · ").append(DnsState.label);
        }
        ProxyEntry p = ProxyManager.active;
        if (p != null) {
            if (sb.length() > 0) sb.append("   ");
            String name = p.name;
            if (ProxyManager.viaCore && MihomoCore.isRunning()) {
                String t = MihomoCore.target();
                if (t != null && !t.isEmpty()) name = t;
                sb.append("代理 · ").append(name).append("（")
                        .append("global".equals(Prefs.routeMode(this)) ? "全局" : "规则分流").append("）");
            } else {
                sb.append("代理 · ").append(name);
            }
        }
        home.setStatus(sb.toString());
    }

    public void loadUrl(String url) {
        navigator.load(url);
    }

    public void loadUrlInNewTab(String url) {
        navigator.loadInNewTab(url);
    }

    public void reload() {
        navigator.reload();
    }

    public void goBack() {
        navigator.goBack();
    }

    public void goForward() {
        navigator.goForward();
    }

    public void goHome() {
        navigator.showHome();
    }

    /** 内部回首页入口，供错误页 / 返回键复用。 */
    private void showHome() {
        navigator.showHome();
    }

    // ---------------------------------------------------------------- 工具栏动画

    public void setBarsHidden(boolean hide) {
        chrome.setBarsHidden(hide);
    }

    private void updateChrome() {
        chrome.updateChrome();
    }

    private void updateAddressDisplay() {
        chrome.updateAddressDisplay();
    }

    public void focusAddress() {
        chrome.focusAddress();
    }

    // ---------------------------------------------------------------- 面板

    public void showSheet(Sheet s) {
        sheets.show(s);
    }

    public void dismissSheet() {
        sheets.dismiss();
    }

    public void openMenu() {
        sheets.openMenu();
    }

    /** 保留签名：菜单按钮从锚点弹出，具体定位由 MenuSheet 自己算。 */
    public void openMenuFrom(View anchor) {
        sheets.openMenu();
    }

    public void openTabs() {
        sheets.openTabs();
    }

    public void openSettings() {
        sheets.openSettings();
    }

    /** 广告拦截面板（白名单、规则更新、规则统计）。 */
    public void openAdBlock() {
        sheets.openAdBlock();
    }

    /** 网页夜间面板（模式、定时、反色兜底）。 */
    public void openNight() {
        sheets.openNight();
    }

    /** 阅读模式设置面板（字号、配色）。 */
    public void openRead() {
        sheets.openRead();
    }

    /**
     * 阅读模式开关：提取当前页正文铺成全屏阅读版，再按一次退出（退出即删覆盖层，
     * 原页面的滚动位置与状态原封不动）。
     */
    public void toggleRead() {
        BrowserTab t = current();
        if (t == null || t.web == null || t.isHome) {
            toast("请先打开一个网页");
            return;
        }
        if (t.error) {
            toast("页面没有加载成功");
            return;
        }
        ReadMode.toggle(this, t.web, r -> {
            if (!r.ok) {
                t.reading = false;
                if ("no-content".equals(r.reason) || "too-short".equals(r.reason)) {
                    toast("这个页面没提取到正文，试试菜单里的「桌面版」");
                } else {
                    toast("阅读模式没有打开：" + r.reason);
                }
                return;
            }
            t.reading = r.entered;
            if (r.entered) {
                String label = r.label();
                toast(label.isEmpty() ? "已进入阅读模式" : label);
            }
        });
    }

    /** 阅读版字号/配色改了：已经打开的阅读页实时跟随。 */
    public void applyReadStyle() {
        BrowserTab t = current();
        if (t != null && t.web != null && t.reading) {
            ReadMode.restyle(this, t.web);
        }
    }

    public void openDns() {
        sheets.openDns();
    }

    public void openCert() {
        sheets.openCert();
    }

    /** 打开崩溃日志面板。 */
    public void openCrash() {
        sheets.openCrash();
    }

    /** 检查更新：多源查询（直连 + 多个镜像），结果用 UpdateSheet 展示。 */
    public void checkUpdate() {
        sheets.checkUpdate();
    }

    public void openProxy() {
        sheets.openProxy();
    }

    /** 精简版说明与「下载完整版」入口。 */
    public void openLite() {
        sheets.openLite();
    }

    public void openPlugins() {
        sheets.openPlugins();
    }

    public void openDev() {
        sheets.openDev();
    }

    public void installPluginPackage() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_MIME_TYPES,
                    new String[]{"application/zip", "application/octet-stream",
                            "application/javascript", "text/javascript", "text/plain", "*/*"});
            startActivityForResult(i, REQ_PLUGIN);
        } catch (Throwable t) {
            toast("没有可用的文件选择器");
        }
    }

    private static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    /** 取文件选择器里的文件名（用来给脚本起名）。 */
    private String displayNameOf(Uri uri) {
        try (android.database.Cursor cur = getContentResolver().query(uri, null, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                int idx = cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = cur.getString(idx);
                    if (name != null) return name;
                }
            }
        } catch (Throwable e) {
            Logs.d("intent", "读取分享来源应用名失败", e);
        }
        String path = uri.getLastPathSegment();
        return path == null ? "script.user.js" : path;
    }

    private void installPlugin(final Uri uri) {
        toast("正在安装插件…");
        final String displayName = displayNameOf(uri);
        AppExecutors.run(() -> {
            PluginStore.Result r = null;
            try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                if (in != null) {
                    byte[] data = readAll(in);
                    boolean zip = data.length > 1 && data[0] == 'P' && data[1] == 'K';
                    if (zip) {
                        r = PluginStore.installZip(this,
                                new java.io.ByteArrayInputStream(data));
                    } else {
                        // 不是 zip 就当成油猴脚本（.user.js）安装
                        r = PluginStore.installUserscript(this, displayName,
                                new String(data, "UTF-8"));
                    }
                }
            } catch (Throwable t) {
                Logs.w("plugin", "读取插件包失败：" + displayName, t);
                r = null;
            }
            final PluginStore.Result res = r;
            runOnUiThread(() -> {
                if (res == null) {
                    toast("读取插件包失败");
                    return;
                }
                toast(res.message);
                if (res.ok) {
                    PluginEngine.clearCache();
                    openPlugins();
                }
            });
        });
    }

    public void openBookmarks() {
        sheets.openBookmarks();
    }

    public void openHistory() {
        sheets.openHistory();
    }

    public void openDownloads() {
        sheets.openDownloads();
    }

    public void promptUrl(String title, String hint, String initial, PromptSheet.Callback cb) {
        sheets.promptUrl(title, hint, initial, cb);
    }

    public void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    public void post(Runnable r) {
        getWindow().getDecorView().post(r);
    }

    public void postDelayed(Runnable r, long ms) {
        getWindow().getDecorView().postDelayed(r, ms);
    }

    public void applyWebSettings() {
        for (BrowserTab t : tabManager.all()) {
            if (t.web != null) BrowserFactory.applySettings(this, t.web);
        }
        updateHomeStatus();
    }

    public void toggleBookmark() {
        BrowserTab t = current();
        if (t == null || t.isHome || t.url == null || t.url.isEmpty()) {
            toast("请先打开一个网页");
            return;
        }
        Db db = Db.get(this);
        if (db.isBookmarked(t.url)) {
            db.removeBookmark(t.url);
            toast("已取消收藏");
        } else {
            db.addBookmark(t.url, t.displayTitle());
            toast("已收藏");
        }
        updateChrome();
    }

    public void shareCurrent() {
        BrowserTab t = current();
        if (t == null || t.isHome) return;
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, t.url);
        startActivity(Intent.createChooser(i, "分享链接"));
    }

    public void copyCurrentUrl() {
        BrowserTab t = current();
        if (t == null || t.url == null) return;
        android.content.ClipboardManager cm = (android.content.ClipboardManager)
                getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(android.content.ClipData.newPlainText("url", t.url));
        toast("链接已复制");
    }

    public void findInPage() {
        BrowserTab t = current();
        if (t == null || t.web == null || t.isHome) return;
        promptUrl("页内查找", "输入要查找的文字", "", (value, ok) -> {
            if (!ok || value.isEmpty()) {
                t.web.clearMatches();
                return;
            }
            t.web.findAllAsync(value);
            t.web.setFindListener((activeMatchOrdinal, numberOfMatches, isDoneCounting) -> {
                if (isDoneCounting) {
                    toast(numberOfMatches == 0 ? "未找到匹配" : "第 " + activeMatchOrdinal + " / " + numberOfMatches + " 个匹配");
                }
            });
        });
    }

    // ---------------------------------------------------------------- DNS

    public void startDnsService(String id, String mode, String ip, String doh, String label) {
        dns.start(id, mode, ip, doh, label);
    }

    public void stopDnsService() {
        dns.stop();
    }

    // ---------------------------------------------------------------- BrowserFactory.Host

    @Override
    public void onPageStarted(BrowserTab tab, String url) {
        // 换页/刷新后覆盖层随旧文档一起没了，状态要复位
        tab.reading = false;
        if (tab != current()) return;
        home.setVisibility(tab.isHome ? View.VISIBLE : View.GONE);
        if (errorView != null) errorView.hide();
        updateAddressDisplay();
        chrome.setRefreshIcon(Icons.CLOSE);
    }

    @Override
    public void onPageError(BrowserTab tab, String url, int code, String desc) {
        if (tab == null) return;
        // 别让标签页卡片显示内核的默认标题「网页无法打开」
        tab.title = "页面加载失败";
        if (tab != current()) return;
        if (errorView == null) return;
        home.setVisibility(View.GONE);
        errorView.show(url, code, desc);
        chrome.setRefreshIcon(Icons.REFRESH);
        Backdrop.requestRefresh();
    }

    @Override
    public void onPageFinished(BrowserTab tab, String url) {
        if (tab != current()) return;
        updateChrome();
        chrome.setRefreshIcon(Icons.REFRESH);
        Backdrop.requestRefresh();
    }

    @Override
    public void onProgress(BrowserTab tab, int progress) {
        if (tab != current()) return;
        chrome.onProgress(progress);
        if (progress >= 100) chrome.setRefreshIcon(Icons.REFRESH);
        if (progress > 5) Backdrop.requestRefresh();
    }

    @Override
    public void onTitle(BrowserTab tab, String title) {
        if (tab != null && tab.error) return; // 错误页的默认标题不采用
        if (tab != current()) return;
        updateAddressDisplay();
    }

    @Override
    public void onFavicon(BrowserTab tab, Bitmap icon) {
    }

    @Override
    public void onNewWindow(BrowserTab from, String url) {
    }

    @Override
    public WebView createWindowWebView(BrowserTab from) {
        BrowserTab nt = tabManager.createWindowTab(from);
        int idx = tabManager.all().size() - 1;
        new android.os.Handler(getMainLooper()).post(() -> tabManager.select(idx));
        return nt.web;
    }

    @Override
    public void onDownload(String url, String userAgent, String contentDisposition, String mime, long size) {
        try {
            String fileName = android.webkit.URLUtil.guessFileName(url, contentDisposition, mime);
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            req.setMimeType(mime);
            req.addRequestHeader("User-Agent", userAgent);
            req.setTitle(fileName);
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
            DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            if (dm != null) {
                dm.enqueue(req);
                toast("开始下载: " + fileName);
            }
        } catch (Exception e) {
            toast("下载失败: " + e.getMessage());
        }
    }

    @Override
    public void onScroll(BrowserTab tab, int dy) {
        if (tab != current()) return;
        chrome.onScroll(dy);
        // 滚动期间不做磨砂取样，避免软绘制 WebView 造成掉帧与闪烁
        Backdrop.onScroll();
    }

    @Override
    public void onShowFileChooser(BrowserTab tab, ValueCallback<Uri[]> cb, WebChromeClient.FileChooserParams params) {
        if (fileCallback != null) fileCallback.onReceiveValue(null);
        fileCallback = cb;
        try {
            Intent intent = params.createIntent();
            startActivityForResult(Intent.createChooser(intent, "选择文件"), REQ_FILE);
        } catch (ActivityNotFoundException e) {
            fileCallback = null;
            toast("没有可用的文件选择器");
        }
    }

    @Override
    public void onLongPress(BrowserTab tab, WebView.HitTestResult result) {
        String extra = result.getExtra();
        int type = result.getType();
        String[] items;
        final String[] action;
        if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
            items = new String[]{"在新标签打开", "复制链接", "下载链接"};
            action = new String[]{"newtab", "copy", "download"};
        } else if (type == WebView.HitTestResult.IMAGE_TYPE) {
            items = new String[]{"查看图片", "复制图片地址", "下载图片"};
            action = new String[]{"view", "copy", "download"};
        } else {
            return;
        }
        ListSheet.showActions(this, theme, items, index -> {
            String a = action[index];
            switch (a) {
                case "newtab":
                    loadUrlInNewTab(extra);
                    break;
                case "copy":
                    android.content.ClipboardManager cm = (android.content.ClipboardManager)
                            getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("url", extra));
                    toast("已复制");
                    break;
                case "view":
                    loadUrl(extra);
                    break;
                case "download":
                    onDownload(extra, "", "", null, 0);
                    break;
            }
        });
    }

    @Override
    public void onFullscreen(View view, WebChromeClient.CustomViewCallback callback) {
        if (fullscreenHost.getChildCount() > 0) {
            callback.onCustomViewHidden();
            return;
        }
        fullscreenHost.addView(view, Ui.match());
        fullscreenHost.setVisibility(View.VISIBLE);
        fullscreenHost.setTag(callback);
    }

    @Override
    public void onHideFullscreen() {
        Object tag = fullscreenHost.getTag();
        fullscreenHost.removeAllViews();
        fullscreenHost.setVisibility(View.GONE);
        fullscreenHost.setTag(null);
        if (tag instanceof WebChromeClient.CustomViewCallback) {
            ((WebChromeClient.CustomViewCallback) tag).onCustomViewHidden();
        }
    }

    @Override
    public void onExternalScheme(String url) {
        intentRouter.openExternal(url);
    }

    // ---------------------------------------------------------------- TabManager 回调

    @Override
    public ViewGroup contentHost() {
        return contentHost;
    }

    @Override
    public void onTabSelected(BrowserTab tab) {
        home.setVisibility(tab != null && tab.isHome ? View.VISIBLE : View.GONE);
        syncErrorView();
        updateChrome();
        Backdrop.requestRefresh();
    }

    @Override
    public void onTabCountChanged() {
        chrome.updateChrome();
    }

    // ---------------------------------------------------------------- ChromeController 回调

    @Override
    public boolean dark() {
        return dark;
    }

    @Override
    public FrameLayout root() {
        return root;
    }

    @Override
    public int tabCount() {
        return tabManager.all().size();
    }

    @Override
    public void stopLoading() {
        BrowserTab t = current();
        if (t != null && t.web != null) t.web.stopLoading();
    }

    @Override
    public void onInsetsChanged() {
        if (contentHost != null) {
            // 网页内容不钻到状态栏/工具栏底下：状态栏那截部分 ROM 会画成实色，
            // 工具栏则会压住页面自己的头部，都会让人以为页面被切了
            contentHost.setPadding(0, chrome.contentTopInset(), 0, 0);
        }
        if (errorView != null) {
            // 让开顶部地址栏和底部导航条，错误内容不会被挡住
            errorView.setPadding(Ui.dpi(this, 24),
                    chrome.statusBarHeight() + Ui.dpi(this, 54),
                    Ui.dpi(this, 24),
                    chrome.navBarHeight() + Ui.dpi(this, 78));
        }
    }

    // ---------------------------------------------------------------- Navigator / SheetHost 回调

    @Override
    public void onDocumentOpened(BrowserTab tab) {
        home.setVisibility(View.GONE);
        if (errorView != null) errorView.hide();
        updateAddressDisplay();
    }

    @Override
    public void onHomeShown() {
        if (errorView != null) errorView.hide();
        home.setVisibility(View.VISIBLE);
        updateChrome();
        updateHomeStatus();
    }

    @Override
    public boolean alive() {
        return !isFinishing() && !isDestroyed();
    }

    // ---------------------------------------------------------------- 协调器回调

    @Override
    public void openUrl(String url) {
        loadUrl(url);
    }

    @Override
    public void openUrlInNewTab(String url) {
        loadUrlInNewTab(url);
    }

    /**
     * 自动更新靠通知告知，Android 13+ 没授权就永远发不出去；
     * 这里只问一次，不反复骚扰。
     */
    private void maybeAskNotify() {
        if (Build.VERSION.SDK_INT < 33) return;
        if (!Prefs.autoUpdate(this)) return;
        if (Prefs.getBool(this, "notif_asked", false)) return;
        try {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) return;
            Prefs.setBool(this, "notif_asked", true);
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 0x92);
        } catch (Throwable e) {
            // 忽略：API 33 以下没有该权限常量，请求必然失败
            Logs.d("perm", "请求通知权限失败", e);
        }
    }

    /** 更新通知点进来：直接打开检查更新面板。 */
    @Override
    public void openUpdate() {
        sheets.checkUpdate();
    }

    /** 代理状态/分流变了：首页摘要 + 所有 WebView 的代理设置。 */
    @Override
    public void onProxyChanged() {
        updateHomeStatus();
        applyWebSettings();
    }

    @Override
    public void onDnsStateChanged() {
        updateHomeStatus();
    }

    @Override
    public void onRenderGone(BrowserTab tab) {
        tabManager.onRenderGone(tab);
    }

    // ---------------------------------------------------------------- HomeView.Listener

    @Override
    public void onSearchTap() {
        focusAddress();
    }

    @Override
    public void onOpen(String url) {
        loadUrl(url);
    }

    // ---------------------------------------------------------------- 返回与生命周期

    @Override
    public void onBackPressed() {
        if (fullscreenHost.getVisibility() == View.VISIBLE) {
            onHideFullscreen();
            return;
        }
        if (sheets.isShowing()) {
            sheets.dismiss();
            return;
        }
        if (TabsOverlay.isShowing()) {
            TabsOverlay.hide();
            return;
        }
        BrowserTab t = current();
        // 阅读模式下返回键先退阅读，不然会直接跳出网页
        if (t != null && t.reading) {
            toggleRead();
            return;
        }
        if (t != null && t.web != null && t.web.canGoBack()) {
            t.web.goBack();
            return;
        }
        if (t != null && !t.isHome) {
            showHome();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (dns.onActivityResult(requestCode, resultCode)) return;
        if (requestCode == REQ_PLUGIN) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                final Uri uri = data.getData();
                installPlugin(uri);
            }
            return;
        }
        if (requestCode == REQ_FILE) {
            if (fileCallback != null) {
                Uri[] results = null;
                if (resultCode == RESULT_OK && data != null) {
                    if (data.getClipData() != null) {
                        int n = data.getClipData().getItemCount();
                        results = new Uri[n];
                        for (int i = 0; i < n; i++) results[i] = data.getClipData().getItemAt(i).getUri();
                    } else if (data.getData() != null) {
                        results = new Uri[]{data.getData()};
                    }
                }
                fileCallback.onReceiveValue(results);
                fileCallback = null;
            }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        intentRouter.handle(intent, false);
    }


    @Override
    protected void onResume() {
        super.onResume();
        updateHomeStatus();
        for (BrowserTab t : tabManager.all()) if (t.web != null) t.web.onResume();
        sheets.dismiss();
    }

    @Override
    protected void onPause() {
        for (BrowserTab t : tabManager.all()) if (t.web != null) t.web.onPause();
        // 进程可能随时被回收，退到后台前先落盘标签快照
        saveTabs();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        for (BrowserTab t : tabManager.all()) if (t.web != null) t.web.destroy();
        tabManager.all().clear();
        super.onDestroy();
    }
}
