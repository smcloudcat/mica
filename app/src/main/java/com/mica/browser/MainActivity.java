package com.mica.browser;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.Toast;

import com.mica.browser.app.AppExecutors;
import com.mica.browser.app.BackNavigation;
import com.mica.browser.app.IntentRouter;
import com.mica.browser.app.Logs;
import com.mica.browser.browser.BrowserTab;
import com.mica.browser.browser.Navigator;
import com.mica.browser.browser.TabManager;
import com.mica.browser.ui.ChromeController;
import com.mica.browser.ui.SheetHost;
import com.mica.browser.net.DnsCoordinator;
import com.mica.browser.net.TunCoordinator;
import com.mica.browser.ui.sheets.TunSheet;
import com.mica.browser.net.ProxyCoordinator;
import com.mica.browser.data.Prefs;
import com.mica.browser.i18n.I18n;
import com.mica.browser.plugin.PluginEngine;
import com.mica.browser.plugin.PluginStore;
import com.mica.browser.dns.DnsState;
import com.mica.browser.proxy.MihomoCore;
import com.mica.browser.proxy.ProxyEntry;
import com.mica.browser.proxy.ProxyManager;
import com.mica.browser.ui.Backdrop;
import com.mica.browser.ui.HomeView;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.sheets.ListSheet;
import com.mica.browser.ui.sheets.MenuSheet;
import com.mica.browser.ui.sheets.PromptSheet;
import com.mica.browser.ui.sheets.TabsOverlay;
import com.mica.browser.web.BrowserFactory;
import com.mica.browser.web.CleanLink;
import com.mica.browser.web.PageCallbacks;
import com.mica.browser.web.ReaderKeys;
import com.mica.browser.web.ReadMode;

import java.util.List;

public class MainActivity extends Activity
        implements HomeView.Listener, PageCallbacks.Host,
        IntentRouter.Host, DnsCoordinator.Host, ProxyCoordinator.Host,
        TabManager.Host, Navigator.Host, SheetHost.Host, ChromeController.Host {

    private Theme theme;
    private boolean dark;

    private FrameLayout root;
    private FrameLayout contentHost;
    private HomeView home;
    /** buildUi 时的 locale 标签；运行期发现变化就重绑自绘文案。 */
    private String boundLocaleTag = "";
    private com.mica.browser.ui.ErrorView errorView;

    private TabManager tabManager;
    private Navigator navigator;
    private ChromeController chrome;

    private SheetHost sheets;

    private PageCallbacks page;
    private static final int REQ_PLUGIN = 0x44;
    private IntentRouter intentRouter;
    private DnsCoordinator dns;
    private TunCoordinator tun;
    private ProxyCoordinator proxy;
    /** API 33+ 的注册清理动作；旧系统不加载 android.window 类型。 */
    private Runnable unregisterBackCallback;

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
        com.mica.browser.plugin.PluginEngine.seedBuiltins(this);
        // 内核回调先有个实体，TabManager/Navigator 建标签时要拿到它
        page = new PageCallbacks(this, this);
        tabManager = new TabManager(this, page, this);
        navigator = new Navigator(this, page, this);
        sheets = new SheetHost(this, this);
        intentRouter = new IntentRouter(this, this);
        dns = new DnsCoordinator(this, this);
        tun = new TunCoordinator(this, this::toast);
        proxy = new ProxyCoordinator(this, this);
        buildUi();
        boundLocaleTag = I18n.localeTag();
        // 个别 ROM 先把 en 塞给进程、几秒后才纠正成系统语言；自绘文案不会自己变，
        // 启动后按由近到远复查几次，发现 locale 变了就重绑（开销仅三个 TextView）。
        android.os.Handler localeH = new android.os.Handler(getMainLooper());
        for (long delay : new long[]{600L, 1800L, 4000L}) {
            localeH.postDelayed(this::syncLocaleTexts, delay);
        }
        // Database restore runs off-main; user interaction can supersede this startup request.
        restoreTabs();
        maybeAskNotify();
        proxy.bindCoreWatcher();
        proxy.bindBrain();
        proxy.startup();
        if (Build.VERSION.SDK_INT >= 33) {
            unregisterBackCallback = Api33Back.register(this);
        }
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
                        toast(I18n.s(R.string.toast_link_copied));
                    }
                });
        errorView.setVisibility(View.GONE);
        root.addView(errorView, Ui.match());

        chrome = new ChromeController(this, this);
        chrome.build();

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

    public List<com.mica.browser.browser.ClosedTabs.Entry> recentlyClosedTabs() {
        BrowserTab tab = current();
        return tabManager.recentlyClosed(tab != null && tab.incognito);
    }

    public boolean reopenRecentlyClosedTab(com.mica.browser.browser.ClosedTabs.Entry entry) {
        BrowserTab tab = current();
        if (tab != null && tab.incognito) return false;
        return tabManager.reopenRecentlyClosed(entry);
    }

    public void clearRecentlyClosedTabs() {
        tabManager.clearRecentlyClosed();
    }

    public void reopenAsIncognito() {
        tabManager.reopenAsIncognito();
    }

    /** Restore without opening SQLite on the UI thread; cancelled startup work cannot navigate. */
    private void restoreTabs() {
        tabManager.restoreAsync(restored -> {
            if (isFinishing() || isDestroyed()) return;
            if (!restored && tabManager.current() == null) newTab(false);
            intentRouter.handle(getIntent(), restored);
        });
    }

    /** 提交不可变标签快照；后台尽力持久化，不承诺进程立即被杀时最后一帧必落盘。 */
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
                sb.append(I18n.s(R.string.proxy_status_named, name,
                        I18n.s("global".equals(Prefs.routeMode(this))
                                ? R.string.route_global : R.string.route_rules)));
            } else {
                sb.append(I18n.s(R.string.proxy_status, name));
            }
        }
        home.setStatus(sb.toString());
    }

    public void loadUrl(String url) {
        tabManager.invalidatePendingRestore();
        if (current() == null) newTab(false);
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
        tabManager.invalidatePendingRestore();
        if (current() == null) newTab(false);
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
            toast(I18n.s(R.string.toast_need_page));
            return;
        }
        if (t.error) {
            toast(I18n.s(R.string.toast_page_failed));
            return;
        }
        android.webkit.WebView web = t.web;
        long generation = ++t.readerGeneration;
        ReadMode.toggle(this, web, r -> {
            if (!alive() || t.web != web || t.readerGeneration != generation) return;
            if (!r.ok) {
                t.reading = false;
                if (current() != t) return;
                if ("no-content".equals(r.reason) || "too-short".equals(r.reason)) {
                    toast(I18n.s(R.string.toast_reader_empty));
                } else {
                    toast(I18n.s(R.string.toast_reader_failed, r.reason));
                }
                return;
            }
            t.reading = r.entered;
            if (r.entered && current() == t) {
                String label = r.label();
                toast(label.isEmpty() ? I18n.s(R.string.toast_reader_on) : label);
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

    public void openTun() {
        TunSheet.show(this, theme, tun);
    }

    public void openDns() {
        if (TunCoordinator.isActive()) {
            toast(I18n.s(R.string.tun_dns_conflict));
            return;
        }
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
            toast(I18n.s(R.string.toast_no_file_picker));
        }
    }

    private static byte[] readAll(java.io.InputStream in,
            com.mica.browser.plugin.PluginImportBudget.Deadline deadline) throws java.io.IOException {
        return com.mica.browser.plugin.PluginImportBudget.readInput(in, deadline);
    }

    /** Worker-only metadata lookup; the caller supplies the application context. */
    static String displayNameOf(Context appContext, Uri uri) {
        try (android.database.Cursor cur = appContext.getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                int idx = cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = cur.getString(idx);
                    if (name != null) return name;
                }
            }
        } catch (Throwable e) {
            Logs.d("intent", "Failed to read plugin display name", e);
        }
        String path = uri.getLastPathSegment();
        return path == null ? "script.user.js" : path;
    }

    private final com.mica.browser.plugin.PluginImportSession<PluginStore.Result> pendingPluginInstalls =
            new com.mica.browser.plugin.PluginImportSession<>();

    /** Only enqueue here: cancel may recursively delete a large staged package. */
    private static void cleanupPluginStage(PluginStore.Result result) {
        if (result == null) return;
        try {
            AppExecutors.run(() -> {
                try {
                    PluginStore.cancelChecked(result);
                } catch (Throwable failure) {
                    Logs.w("plugin", "Failed to clean abandoned plugin stage", failure);
                }
            });
        } catch (RuntimeException rejected) {
            // Never fall back to deleting files on the caller (which may be the UI thread).
            Logs.w("plugin", "Failed to enqueue plugin stage cleanup", rejected);
        }
    }

    private void cancelPendingPlugin(PluginStore.Result result) {
        if (pendingPluginInstalls.take(result)) cleanupPluginStage(result);
    }

    private void installPlugin(final Uri uri) {
        if (isFinishing() || isDestroyed()) return;
        toast(I18n.s(R.string.toast_plugin_installing));
        final Context appContext = getApplicationContext();
        AppExecutors.run(() -> {
            final com.mica.browser.plugin.PluginImportBudget.Deadline deadline =
                    com.mica.browser.plugin.PluginImportBudget.deadline();
            final String displayName = displayNameOf(appContext, uri);
            PluginStore.Result r = null;
            try {
                deadline.check();
                try (java.io.InputStream in = appContext.getContentResolver().openInputStream(uri)) {
                    if (in != null) {
                        byte[] data = readAll(in, deadline);
                        boolean zip = data.length > 1 && data[0] == 'P' && data[1] == 'K';
                        if (zip) {
                            r = PluginStore.installZip(appContext,
                                    new java.io.ByteArrayInputStream(data), deadline);
                        } else {
                            // 不是 zip 就当成油猴脚本（.user.js）安装
                            r = PluginStore.installUserscript(appContext, displayName,
                                    com.mica.browser.plugin.PluginImportBudget.readText(
                                            new java.io.ByteArrayInputStream(data), deadline), deadline);
                        }
                    }
                }
            } catch (java.io.IOException e) {
                cleanupPluginStage(r);
                Logs.w("plugin", "Plugin input rejected: " + displayName, e);
                r = PluginStore.Result.fail(I18n.s(R.string.plugin_input_rejected));
            } catch (Throwable t) {
                cleanupPluginStage(r);
                Logs.w("plugin", "读取插件包失败：" + displayName, t);
                r = null;
            }
            final PluginStore.Result res = r;
            // Register before posting: onDestroy must also own results whose UI delivery is queued.
            if (res != null && res.ok && !pendingPluginInstalls.register(res)) {
                cleanupPluginStage(res);
                return;
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    cancelPendingPlugin(res);
                    return;
                }
                if (res == null) {
                    toast(I18n.s(R.string.toast_plugin_read_failed));
                    return;
                }
                if (!res.ok) {
                    toast(res.message);
                    return;
                }
                if (!pendingPluginInstalls.contains(res)) return;
                final com.mica.browser.plugin.Plugin p = res.preview();
                try {
                    com.mica.browser.ui.sheets.PluginConsentSheet.show(this, theme, p,
                        () -> {
                            if (!pendingPluginInstalls.take(res)) return;
                            if (isFinishing() || isDestroyed()) {
                                cleanupPluginStage(res);
                                return;
                            }
                            try {
                                AppExecutors.run(() -> {
                                    PluginStore.Result committed;
                                    try {
                                        committed = PluginStore.commit(appContext, res);
                                    } catch (Throwable failure) {
                                        cleanupPluginStage(res);
                                        Logs.w("plugin", "Failed to commit confirmed plugin", failure);
                                        committed = PluginStore.Result.fail(
                                                I18n.s(R.string.toast_plugin_read_failed));
                                    }
                                    final PluginStore.Result outcome = committed;
                                    runOnUiThread(() -> {
                                        if (isFinishing() || isDestroyed()) return;
                                        toast(outcome.message);
                                        if (outcome.ok) {
                                            reload();
                                            openPlugins();
                                        }
                                    });
                                });
                            } catch (RuntimeException rejected) {
                                cleanupPluginStage(res);
                                Logs.w("plugin", "Failed to enqueue confirmed plugin install", rejected);
                            }
                        },
                        () -> {
                            if (!pendingPluginInstalls.take(res)) return;
                            cleanupPluginStage(res);
                            if (isFinishing() || isDestroyed()) return;
                            toast(I18n.s(R.string.toast_plugin_cancelled));
                        });
                } catch (Throwable failure) {
                    cancelPendingPlugin(res);
                    Logs.w("plugin", "Failed to show plugin consent", failure);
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
            toast(I18n.s(R.string.toast_need_page));
            return;
        }
        if (chrome != null) chrome.toggleBookmark();
    }

    public void shareCurrent() {
        BrowserTab t = current();
        if (t == null || t.isHome || t.url == null || t.url.isEmpty()) return;
        String original = t.url;
        String clean = CleanLink.clean(original);
        if (original.equals(clean)) {
            shareLink(original);
            return;
        }
        showSheet(ListSheet.actions(this, theme, new String[]{I18n.s(R.string.link_share_clean),
                I18n.s(R.string.link_share_original), I18n.s(R.string.link_copy_clean),
                I18n.s(R.string.list_copy_link)}, index -> {
            if (!alive() || current() != t || !original.equals(t.url) || t.isHome) return;
            switch (index) {
                case 0: shareLink(clean); break;
                case 1: shareLink(original); break;
                case 2: copyLink(clean); break;
                case 3: copyLink(original); break;
            }
        }));
    }

    private void shareLink(String url) {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, url);
        startActivity(Intent.createChooser(i, I18n.s(R.string.share_link)));
    }

    public void copyCurrentUrl() {
        BrowserTab t = current();
        if (t != null && !t.isHome && t.url != null) copyLink(t.url);
    }

    private void copyLink(String url) {
        android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
        if (cm == null) return;
        cm.setPrimaryClip(android.content.ClipData.newPlainText("url", url));
        toast(I18n.s(R.string.toast_link_copied));
    }

    public void findInPage() {
        BrowserTab t = current();
        if (t == null || t.web == null || t.isHome) return;
        promptUrl(I18n.s(R.string.find_title), I18n.s(R.string.find_hint), "", (value, ok) -> {
            if (!ok || value.isEmpty()) {
                t.web.clearMatches();
                return;
            }
            t.web.findAllAsync(value);
            t.web.setFindListener((activeMatchOrdinal, numberOfMatches, isDoneCounting) -> {
                if (isDoneCounting) {
                    toast(numberOfMatches == 0 ? I18n.s(R.string.find_no_match)
                            : I18n.s(R.string.find_match, activeMatchOrdinal, numberOfMatches));
                }
            });
        });
    }

    // ---------------------------------------------------------------- DNS

    public void startDnsService(String id, String mode, String ip, String doh, String label) {
        if (TunCoordinator.isActive()) {
            toast(I18n.s(R.string.tun_dns_conflict));
            return;
        }
        dns.start(id, mode, ip, doh, label);
    }

    public void stopDnsService() {
        dns.stop();
    }

    // ---------------------------------------------------------------- PageCallbacks.Host
    // 内核那十几个回调搬去了 web/PageCallbacks，这边只留它需要的视图动作

    @Override
    public ChromeController chrome() {
        return chrome;
    }

    @Override
    public TabManager tabManager() {
        return tabManager;
    }

    /** 全屏视频的覆盖层挂根容器上，后加的自然在最上层。 */
    @Override
    public FrameLayout overlayHost() {
        return root;
    }

    @Override
    public void setHomeVisible(boolean visible) {
        if (home != null) home.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    @Override
    public void showErrorPage(String url, int code, String desc) {
        if (errorView == null) return;
        setHomeVisible(false);
        errorView.show(url, code, desc);
    }

    @Override
    public void hideErrorPage() {
        if (errorView == null) return;
        errorView.hide();
    }

    @Override
    public void openExternal(String url) {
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

    /** API 29–32 的返回入口；新系统由 OnBackInvokedDispatcher 分发。 */
    @Override
    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("GestureBackNavigation") // Legacy API 29–32 entry only.
    public void onBackPressed() {
        if (!handleBack()) super.onBackPressed();
    }

    /** 两种系统入口共用同一优先链，一次返回只消费一个层级。 */
    private boolean handleBack() {
        return BackNavigation.dispatch(new BackNavigation.Actions() {
            private BrowserTab tab;

            @Override public boolean tryConsume(BackNavigation.Stage stage) {
                switch (stage) {
                    case FULLSCREEN:
                        if (!page.isFullscreen()) return false;
                        page.hideFullscreen();
                        return true;
                    case SHEET:
                        if (!sheets.isShowing()) return false;
                        sheets.dismiss();
                        return true;
                    case TABS:
                        if (!TabsOverlay.isShowing()) return false;
                        TabsOverlay.hide();
                        return true;
                    case READING:
                        // Snapshot only after overlays decline, as before extraction.
                        tab = current();
                        if (tab == null || !tab.reading) return false;
                        toggleRead();
                        return true;
                    case WEB_HISTORY:
                        if (tab == null || tab.web == null || !tab.web.canGoBack()) return false;
                        tab.web.goBack();
                        return true;
                    case HOME:
                        if (tab == null || tab.isHome) return false;
                        showHome();
                        return true;
                    default:
                        throw new AssertionError(stage);
                }
            }
        });
    }

    /** 将新 API 隔离，确保 minSdk 29 的类加载不依赖 android.window。 */
    @android.annotation.TargetApi(33)
    private static final class Api33Back {
        static Runnable register(MainActivity activity) {
            android.window.OnBackInvokedDispatcher dispatcher = activity.getOnBackInvokedDispatcher();
            android.window.OnBackInvokedCallback callback = () -> {
                if (!activity.handleBack()) {
                    // 与 Android 12+ 的默认行为一致：根 Activity 退到后台，而非销毁会话。
                    // 不再回调弃用的 onBackPressed（target 36 不保证调用该入口）。
                    if (activity.isTaskRoot()) activity.moveTaskToBack(false);
                    else activity.finish();
                }
            };
            // DEFAULT 低于 IME 的系统优先级，让软键盘先响应返回。
            dispatcher.registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
            return () -> dispatcher.unregisterOnBackInvokedCallback(callback);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (tun.onActivityResult(requestCode, resultCode)) return;
        if (dns.onActivityResult(requestCode, resultCode)) return;
        if (requestCode == REQ_PLUGIN) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                final Uri uri = data.getData();
                installPlugin(uri);
            }
            return;
        }
        // 文件选择器的结果由回调实体自己回收
        page.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null && intent.getData() != null) tabManager.invalidatePendingRestore();
        intentRouter.handle(intent, false);
    }


    @Override
    protected void onResume() {
        super.onResume();
        syncLocaleTexts();
        updateHomeStatus();
        tabManager.onHostResume();
        sheets.dismiss();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        syncLocaleTexts();
    }

    /**
     * 若运行期 locale 变了（系统语言切换、或 ROM 启动后补发正确配置），
     * 把已写死的自绘文案重绑一遍；没有变化时什么也不做。
     */
    private void syncLocaleTexts() {
        String now = I18n.localeTag();
        if (now.equals(boundLocaleTag)) return;
        boundLocaleTag = now;
        I18n.init(this);
        if (home != null) home.refreshTexts();
        if (chrome != null) chrome.updateAddressDisplay();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (tabManager != null) tabManager.onTrimMemory(level);
    }

    private final ReaderKeys readerKeys = new ReaderKeys();

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.dispatchKeyEvent(event);
        }
        BrowserTab tab = tabManager == null ? null : current();
        boolean enabled = tab != null && tab.reading && !tab.isHome && !tab.error && tab.web != null
                && tab.web.isShown() && hasWindowFocus() && !page.isFullscreen() && !sheets.blocksPageKeys()
                && !(getCurrentFocus() instanceof android.widget.EditText) && Prefs.readVolumeKeys(this);
        ReaderKeys.Action action = readerKeys.handle(code, event.getAction(), event.getRepeatCount(), enabled);
        if (action == ReaderKeys.Action.SYSTEM) return super.dispatchKeyEvent(event);
        if (action == ReaderKeys.Action.CONSUME) return true;
        long generation = tab.readerGeneration;
        ReadMode.turnPage(tab.web, action == ReaderKeys.Action.NEXT, result -> {
            if (generation == tab.readerGeneration && !"true".equals(result)) tab.reading = false;
        });
        return true;
    }

    @Override
    protected void onPause() {
        readerKeys.reset();
        tabManager.onHostPause();
        // 提交后台快照；不阻塞主线程，也不承诺立即杀进程时最后一次提交已落盘。
        saveTabs();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (chrome != null) chrome.dispose();
        // Close before disposing sheets: their dismiss callbacks must not claim cleanup twice.
        for (PluginStore.Result pending : pendingPluginInstalls.close()) {
            cleanupPluginStage(pending);
        }
        if (unregisterBackCallback != null) {
            unregisterBackCallback.run();
            unregisterBackCallback = null;
        }
        if (sheets != null) sheets.dispose();
        if (page != null) page.dispose();
        if (proxy != null) proxy.dispose();
        if (tun != null) tun.destroy();
        if (dns != null) dns.destroy();
        if (tabManager != null) tabManager.dispose();
        super.onDestroy();
    }
}
