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

import com.mica.browser.browser.BrowserTab;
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

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity implements BrowserHost, HomeView.Listener {

    private Theme theme;
    private boolean dark;

    private FrameLayout root;
    private FrameLayout contentHost;
    private FrameLayout fullscreenHost;
    private HomeView home;
    private com.mica.browser.ui.ErrorView errorView;

    private FrameLayout topBar;
    private LinearLayout topRow;
    private FrameLayout bottomBar;
    private FrameLayout pill;
    private EditText address;
    private IconView securityIcon;
    private FrameLayout securityWrap;
    private IconView refreshIcon;
    private View progressLine;
    private FrameLayout tabBtn;
    private TextView tabCount;
    private IconView backIcon, forwardIcon, starIcon, tabBarIcon;

    private final List<BrowserTab> tabs = new ArrayList<>();
    private int currentIndex = -1;

    private int statusBarHeight;
    private int navBarHeight;

    private Sheet currentSheet;
    private TabsOverlay tabsOverlay;

    private boolean barsHidden;
    private int scrollAcc;
    private ValueCallback<Uri[]> fileCallback;
    private static final int REQ_FILE = 0x11;
    private static final int REQ_VPN = 0x22;
    private static final int REQ_PLUGIN = 0x44;
    private Runnable pendingVpnAction;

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
        statusBarHeight = resDimen("status_bar_height", 24);
        navBarHeight = resDimen("navigation_bar_height", 24);
        PluginStore.seedBuiltins(this);
        buildUi();
        // 优先恢复上次的标签；没有记录才开新标签页
        boolean restored = restoreTabs();
        if (!restored) newTab(false);
        handleIntent(getIntent(), restored);
        bindCoreWatcher();
        bindProxyBrain();
        restoreProxy();
        autoUpdateSubs();
    }

    /** 断流自动切换的提示与状态刷新。 */
    private void bindProxyBrain() {
        ProxyBrain.setListener(new ProxyBrain.Listener() {
            @Override
            public void onAutoSwitch(String from, String to, int ms) {
                updateHomeStatus();
                toast("「" + from + "」断流，已自动切换到 " + to + (ms > 0 ? " · " + ms + " ms" : ""));
            }

            @Override
            public void onAllDead(String reason) {
                toast("所有节点都不可用：" + reason);
            }
        });
        ProxyBrain.attach(this);
    }

    /** 启动时按需刷新过期订阅（12 小时一次，失败不打扰用户）。 */
    private void autoUpdateSubs() {
        if (!com.mica.browser.proxy.ProxyUpdater.hasDue(this)) return;
        com.mica.browser.proxy.ProxyUpdater.update(this, false, (n, changed, msg) -> {
            if (n > 0 && changed > 0) updateHomeStatus();
        });
    }

    /** 内核崩溃自动重启 / 彻底失败后回退直连。 */
    private void bindCoreWatcher() {
        MihomoCore.setWatcher(new MihomoCore.Watcher() {
            @Override
            public void onRestarting(int attempt, long delayMs) {
                toast("内核异常退出，正在第 " + attempt + " 次重试…");
            }

            @Override
            public void onRestarted(int newPort) {
                ProxyEntry e = MihomoCore.currentEntry();
                if (e == null) return;
                ProxyManager.applyLocal(MainActivity.this, newPort, e, (ok, msg) -> {
                    updateHomeStatus();
                    applyWebSettings();
                    toast(ok ? "内核已自动恢复 · " + e.name : ("恢复失败：" + msg));
                });
            }

            @Override
            public void onDead(String reason) {
                ProxyManager.clear(MainActivity.this, (ok, msg) -> {
                    updateHomeStatus();
                    applyWebSettings();
                    toast("代理已回退直连：" + reason);
                });
            }
        });
    }

    /** 冷启动时恢复上次选中的代理节点（进程重启后 WebView 的代理覆盖会丢失）。 */
    private void restoreProxy() {
        if (!ProxyManager.supported()) return;
        final String id = ProxyStore.selectedId(this);
        if (id == null || id.isEmpty()) return;
        ProxyEntry found = null;
        for (ProxyEntry x : ProxyStore.entries(this)) {
            if (id.equals(x.id())) {
                found = x;
                break;
            }
        }
        if (found == null) return;
        final ProxyEntry entry = found;
        if (entry.directlyUsable()) {
            ProxyManager.apply(this, entry, (ok, msg) -> {
                if (ok) {
                    updateHomeStatus();
                    applyWebSettings();
                }
            });
            return;
        }
        if (!MihomoCore.supported(this)) return;
        List<ProxyEntry> peers = new ArrayList<>();
        for (ProxyEntry x : ProxyStore.entries(this)) {
            boolean same = entry.subName == null || entry.subName.isEmpty()
                    ? (x.subName == null || x.subName.isEmpty())
                    : entry.subName.equals(x.subName);
            if (same) peers.add(x);
        }
        MihomoCore.start(this, entry, peers, (ok, msg) -> {
            if (!ok) return;
            ProxyManager.applyLocal(this, MihomoCore.port(), entry, (ok2, m2) -> {
                updateHomeStatus();
                applyWebSettings();
            });
        });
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
    private int contentTopInset() {
        int barH = Ui.dpi(this, 54);
        return statusBarHeight + (barsHidden ? 0 : barH);
    }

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

        buildTopBar();
        buildBottomBar();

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
            statusBarHeight = top > 0 ? top : resDimen("status_bar_height", 24);
            navBarHeight = bottom > 0 ? bottom : resDimen("navigation_bar_height", 24);
            applyInsets();
            return insets;
        });
        applyInsets();
        root.requestApplyInsets();
        updateHomeStatus();
    }

    private void applyInsets() {
        if (topBar != null) {
            ViewGroup.LayoutParams lp = topBar.getLayoutParams();
            lp.height = statusBarHeight + Ui.dpi(this, 54);
            topBar.setLayoutParams(lp);
            if (topRow != null) {
                FrameLayout.LayoutParams ilp = (FrameLayout.LayoutParams) topRow.getLayoutParams();
                ilp.topMargin = statusBarHeight + Ui.dpi(this, 5);
                topRow.setLayoutParams(ilp);
            }
        }
        if (bottomBar != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) bottomBar.getLayoutParams();
            lp.bottomMargin = navBarHeight + Ui.dpi(this, 10);
            bottomBar.setLayoutParams(lp);
        }
        if (home != null) {
            home.setPadding(0, 0, 0, 0);
        }
        if (contentHost != null) {
            // 网页内容不钻到状态栏/工具栏底下：状态栏那截部分 ROM 会画成实色，
            // 工具栏则会压住页面自己的头部，都会让人以为页面被切了
            contentHost.setPadding(0, contentTopInset(), 0, 0);
        }
        if (errorView != null) {
            // 让开顶部地址栏和底部导航条，错误内容不会被挡住
            errorView.setPadding(Ui.dpi(this, 24), statusBarHeight + Ui.dpi(this, 54),
                    Ui.dpi(this, 24), navBarHeight + Ui.dpi(this, 78));
        }
    }

    private void buildTopBar() {
        topBar = new FrameLayout(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(this, 54));
        lp.gravity = Gravity.TOP;
        root.addView(topBar, lp);

        FrostView frost = new FrostView(this);
        frost.tint(dark ? 0xB8121620 : 0xB8FFFFFF, dark ? 0xD00E1119 : 0xDCFBFCFE);
        topBar.addView(frost, Ui.match());

        View hair = new View(this);
        hair.setBackgroundColor(theme.divider);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dpi(this, 0.6f)));
        hlp.gravity = Gravity.BOTTOM;
        topBar.addView(hair, hlp);

        LinearLayout row = Ui.row(this);
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(this, 44));
        rlp.topMargin = Ui.dpi(this, 5);
        rlp.leftMargin = Ui.dpi(this, 8);
        rlp.rightMargin = Ui.dpi(this, 6);
        topBar.addView(row, rlp);
        topRow = row;

        // 地址胶囊
        pill = new FrameLayout(this);
        GradientDrawable pbg = Ui.roundStroke(
                dark ? 0x1FFFFFFF : 0xE6FFFFFF, Ui.dpi(this, 21),
                dark ? 0x1AFFFFFF : 0x66000000, Ui.dp(this, 0.6f));
        pill.setBackground(pbg);
        row.addView(pill, Ui.lp(0, Ui.dpi(this, 42), 1));

        LinearLayout prow = Ui.row(this);
        prow.setPadding(Ui.dpi(this, 14), 0, Ui.dpi(this, 6), 0);
        pill.addView(prow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        securityIcon = new IconView(this, Icons.SEARCH, theme.textTertiary);
        // 图标放大到 22dp，外面套一层 34dp 的点击区：手指好点，也方便看证书
        securityIcon.setLayoutParams(new FrameLayout.LayoutParams(
                Ui.dpi(this, 22), Ui.dpi(this, 22), Gravity.CENTER));
        securityWrap = new FrameLayout(this);
        securityWrap.addView(securityIcon);
        GradientDrawable swbg = new GradientDrawable();
        swbg.setShape(GradientDrawable.OVAL);
        swbg.setColor(0x00000000);
        Ui.addRipple(securityWrap, swbg, 0x22888888);
        securityWrap.setOnClickListener(v -> openCert());
        prow.addView(securityWrap, new LinearLayout.LayoutParams(
                Ui.dpi(this, 34), Ui.dpi(this, 34)));

        address = new EditText(this);
        address.setBackground(null);
        address.setSingleLine(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        address.setTextSize(14.5f);
        address.setTextColor(theme.textPrimary);
        address.setHintTextColor(theme.textTertiary);
        address.setHint("搜索或输入网址");
        address.setPadding(Ui.dpi(this, 10), 0, Ui.dpi(this, 6), 0);
        address.setIncludeFontPadding(false);
        address.setSelectAllOnFocus(true);
        address.setFocusable(false);
        address.setFocusableInTouchMode(false);
        prow.addView(address, Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));

        refreshIcon = new IconView(this, Icons.REFRESH, theme.textSecondary);
        FrameLayout refreshWrap = new FrameLayout(this);
        refreshWrap.setLayoutParams(new LinearLayout.LayoutParams(Ui.dpi(this, 34), Ui.dpi(this, 34)));
        refreshIcon.setLayoutParams(new FrameLayout.LayoutParams(
                Ui.dpi(this, 34), Ui.dpi(this, 34)));
        refreshWrap.addView(refreshIcon);
        GradientDrawable rbg = new GradientDrawable();
        rbg.setShape(GradientDrawable.OVAL);
        rbg.setColor(0x00000000);
        Ui.addRipple(refreshWrap, rbg, 0x22888888);
        refreshWrap.setOnClickListener(v -> {
            if (current() != null && current().web != null && current().web.getProgress() < 100
                    && current().progress > 0 && current().progress < 100) {
                current().web.stopLoading();
            } else {
                reload();
            }
        });
        prow.addView(refreshWrap);

        pill.setOnClickListener(v -> focusAddress());

        // 标签数按钮
        tabBtn = new FrameLayout(this);
        GradientDrawable tbg = new GradientDrawable();
        tbg.setShape(GradientDrawable.OVAL);
        tbg.setColor(dark ? 0x1FFFFFFF : 0x1A000000);
        Ui.addRipple(tabBtn, tbg, 0x33888888);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(Ui.dpi(this, 40), Ui.dpi(this, 40));
        tlp.leftMargin = Ui.dpi(this, 8);
        row.addView(tabBtn, tlp);
        tabCount = Ui.boldText(this, "1", 14f, theme.textPrimary);
        tabCount.setGravity(Gravity.CENTER);
        tabBtn.addView(tabCount, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        tabBtn.setOnClickListener(v -> openTabs());

        FrameLayout menuBtn = Widgets.iconButton(this, Icons.MORE_H, theme.textPrimary, 40, v -> openMenu());
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(Ui.dpi(this, 40), Ui.dpi(this, 40));
        mlp.leftMargin = Ui.dpi(this, 2);
        row.addView(menuBtn, mlp);

        progressLine = new View(this);
        progressLine.setBackgroundColor(theme.accent);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(0, Ui.dpi(this, 2));
        plp.gravity = Gravity.BOTTOM;
        topBar.addView(progressLine, plp);

        address.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                submitAddress();
                return true;
            }
            return false;
        });
        address.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) {
                address.setFocusable(false);
                address.setFocusableInTouchMode(false);
                updateAddressDisplay();
            }
        });
    }

    private void buildBottomBar() {
        bottomBar = new FrameLayout(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(this, 56));
        lp.gravity = Gravity.BOTTOM;
        lp.leftMargin = Ui.dpi(this, 12);
        lp.rightMargin = Ui.dpi(this, 12);
        lp.bottomMargin = Ui.dpi(this, 10);
        root.addView(bottomBar, lp);
        bottomBar.setElevation(Ui.dp(this, 12));
        bottomBar.setClipToOutline(true);
        bottomBar.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), Ui.dpi(MainActivity.this, 28));
            }
        });
        GradientDrawable bg = Ui.roundStroke(
                dark ? 0x40000000 : 0x40FFFFFF, Ui.dpi(this, 28),
                dark ? 0x1FFFFFFF : 0x66FFFFFF, Ui.dp(this, 0.7f));
        bottomBar.setBackground(bg);

        FrostView frost = new FrostView(this);
        frost.tint(dark ? 0xB0141922 : 0xA6FFFFFF, dark ? 0xCC0E1119 : 0xD2FAFBFE);
        bottomBar.addView(frost, Ui.match());

        LinearLayout row = Ui.row(this);
        row.setPadding(Ui.dpi(this, 4), 0, Ui.dpi(this, 4), 0);
        bottomBar.addView(row, Ui.match());

        backIcon = new IconView(this, Icons.BACK, theme.textPrimary);
        forwardIcon = new IconView(this, Icons.FORWARD, theme.textPrimary);
        starIcon = new IconView(this, Icons.BOOK, theme.textPrimary);
        tabBarIcon = new IconView(this, Icons.SEARCH, theme.textPrimary);

        row.addView(navItem(backIcon, v -> goBack()), Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        row.addView(navItem(forwardIcon, v -> goForward()), Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        row.addView(navItem(new IconView(this, Icons.HOME, theme.textPrimary), v -> goHome()),
                Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        row.addView(navItem(starIcon, v -> toggleBookmark()), Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        row.addView(navItem(new IconView(this, Icons.GRID, theme.textPrimary), v -> openMenu()),
                Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
    }

    private View navItem(IconView icon, View.OnClickListener l) {
        FrameLayout f = new FrameLayout(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dpi(this, 29), Ui.dpi(this, 29));
        lp.gravity = Gravity.CENTER;
        icon.setLayoutParams(lp);
        f.addView(icon);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x00000000);
        Ui.addRipple(f, bg, dark ? 0x33FFFFFF : 0x22888888);
        f.setOnClickListener(l);
        f.setClickable(true);
        return f;
    }

    // ---------------------------------------------------------------- 标签管理

    private BrowserTab current() {
        if (currentIndex < 0 || currentIndex >= tabs.size()) return null;
        return tabs.get(currentIndex);
    }

    /** 给面板读当前页状态用。 */
    public BrowserTab currentTab() {
        return current();
    }

    public List<BrowserTab> tabs() {
        return tabs;
    }

    public int currentIndex() {
        return currentIndex;
    }

    public Theme theme() {
        return theme;
    }

    public boolean isDark() {
        return dark;
    }

    public void newTab(boolean incognito) {
        BrowserTab tab = new BrowserTab(System.nanoTime(), incognito);
        tab.web = BrowserFactory.create(this, tab, this);
        tabs.add(tab);
        selectTab(tabs.size() - 1);
    }

    // ---------------------------------------------------------------- 标签持久化

    /**
     * 从数据库恢复上次的标签。无痕标签不进数据库，因此不会恢复。
     *
     * @return 是否恢复出了标签（false 表示需要新建一个）
     */
    private boolean restoreTabs() {
        java.util.List<Db.TabRow> rows;
        try {
            rows = Db.get(this).loadTabs();
        } catch (Exception e) {
            return false;
        }
        if (rows == null || rows.isEmpty()) return false;
        for (Db.TabRow r : rows) {
            BrowserTab tab = new BrowserTab(System.nanoTime(), false);
            String u = r.url == null ? "" : r.url;
            boolean home = u.isEmpty() || u.startsWith("mica://") || u.equals("about:home");
            tab.isHome = home;
            tab.url = home ? "" : u;
            tab.title = r.title == null ? "" : r.title;
            tabs.add(tab);
        }
        int idx = Prefs.getInt(this, "tab_cur", 0);
        if (idx < 0 || idx >= tabs.size()) idx = 0;
        selectTab(idx);
        BrowserTab t = current();
        if (t != null && !t.isHome && t.url != null && !t.url.isEmpty() && t.web != null) {
            t.web.loadUrl(t.url);
        }
        return true;
    }

    /** 把当前标签快照写进数据库（跳过无痕标签）。 */
    private void saveTabs() {
        if (tabs.isEmpty()) return;
        BrowserTab cur = current();
        java.util.List<Db.TabRow> rows = new ArrayList<>();
        int curSaved = -1;
        int lastSaved = 0;
        for (BrowserTab t : tabs) {
            if (t == null || t.incognito) continue;
            if (t == cur) curSaved = rows.size();
            String u = t.isHome ? "" : (t.url == null ? "" : t.url);
            rows.add(new Db.TabRow(u, t.title));
            lastSaved = rows.size() - 1;
        }
        Db.get(this).saveTabs(rows);
        // 当前是无痕标签时，回到无痕页之前的那个普通标签，而不是第 1 个
        Prefs.setInt(this, "tab_cur", curSaved >= 0 ? curSaved : lastSaved);
    }

    public void selectTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        BrowserTab prev = current();
        if (prev != null && prev.web != null && prev.web.getParent() != null) {
            ((ViewGroup) prev.web.getParent()).removeView(prev.web);
        }
        currentIndex = index;
        BrowserTab tab = tabs.get(index);
        if (tab.web == null) {
            tab.web = BrowserFactory.create(this, tab, this);
        }
        if (tab.web.getParent() == null) {
            contentHost.addView(tab.web);
        }
        DevTools.setCurrent(tab.web);
        DevTools.setMeta(tab.web, tab.url, tab.title);
        home.setVisibility(tab.isHome ? View.VISIBLE : View.GONE);
        syncErrorView();
        updateChrome();
        Backdrop.requestRefresh();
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

    public void closeTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        BrowserTab tab = tabs.remove(index);
        if (tab.web != null) {
            if (tab.web.getParent() != null) ((ViewGroup) tab.web.getParent()).removeView(tab.web);
            tab.web.stopLoading();
            tab.web.loadUrl("about:blank");
            tab.web.destroy();
        }
        if (tabs.isEmpty()) {
            currentIndex = -1;
            newTab(false);
            saveTabs();
            return;
        }
        if (currentIndex >= tabs.size()) currentIndex = tabs.size() - 1;
        if (currentIndex == index) {
            selectTab(Math.min(index, tabs.size() - 1));
        } else if (currentIndex > index) {
            currentIndex--;
            updateChrome();
        }
        updateChrome();
        saveTabs();
    }

    public void closeAllTabs() {
        for (BrowserTab t : new ArrayList<>(tabs)) {
            if (t.web != null) {
                if (t.web.getParent() != null) ((ViewGroup) t.web.getParent()).removeView(t.web);
                t.web.destroy();
            }
        }
        tabs.clear();
        currentIndex = -1;
        newTab(false);
        saveTabs();
    }

    public void reopenAsIncognito() {
        BrowserTab t = current();
        if (t == null) return;
        String url = t.url;
        newTab(true);
        if (url != null && !url.isEmpty()) loadUrl(url);
    }

    private void updateChrome() {
        BrowserTab tab = current();
        updateAddressDisplay();
        if (tabBtn != null) tabCount.setText(String.valueOf(tabs.size()));
        boolean isHome = tab == null || tab.isHome;
        if (backIcon != null) {
            backIcon.setIconColor(tab != null && tab.canGoBack() ? theme.textPrimary : theme.textTertiary);
            forwardIcon.setIconColor(tab != null && tab.canGoForward() ? theme.textPrimary : theme.textTertiary);
        }
        if (starIcon != null && tab != null && !tab.isHome) {
            boolean marked = Db.get(this).isBookmarked(tab.url);
            starIcon.setType(marked ? Icons.STAR : Icons.BOOK);
        }
        if (home != null) home.setVisibility(isHome ? View.VISIBLE : View.GONE);
        if (progressLine != null) {
            progressLine.setLayoutParams(new FrameLayout.LayoutParams(0, Ui.dpi(this, 2)));
        }
        setBarsHidden(false);
        updateHomeStatus();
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

    private void updateAddressDisplay() {
        BrowserTab tab = current();
        if (address == null || address.hasFocus()) return;
        if (tab == null || tab.isHome) {
            address.setText("");
            address.setHint("搜索或输入网址");
            securityIcon.setType(Icons.SEARCH);
            securityIcon.setIconColor(theme.textTertiary);
        } else {
            address.setText(SearchEngines.pretty(tab.url));
            securityIcon.setType(tab.url != null && tab.url.startsWith("https") ? Icons.LOCK : Icons.GLOBE);
            securityIcon.setIconColor(tab.url != null && tab.url.startsWith("https") ? theme.accent3 : theme.textTertiary);
        }
    }

    private void focusAddress() {
        BrowserTab tab = current();
        address.setFocusableInTouchMode(true);
        address.setFocusable(true);
        address.requestFocus();
        if (tab != null && !tab.isHome) {
            address.setText(tab.url);
        }
        address.setSelection(address.getText().length());
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(address, InputMethodManager.SHOW_IMPLICIT);
        setBarsHidden(false);
    }

    private void submitAddress() {
        String text = address.getText().toString().trim();
        if (text.isEmpty()) return;
        address.clearFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(address.getWindowToken(), 0);
        loadUrl(SearchEngines.toUrl(text, Prefs.searchEngine(this)));
    }

    public void loadUrl(String url) {
        // 首页伪地址（mica://home 等）不能交给 WebView，否则会变成「地址不太对」
        if (url == null || url.isEmpty()
                || url.startsWith("mica://") || url.equals("about:home")) {
            showHome();
            return;
        }
        BrowserTab tab = current();
        if (tab == null) {
            newTab(false);
            tab = current();
        }
        if (tab.web == null) tab.web = BrowserFactory.create(this, tab, this);
        if (tab.web.getParent() == null) contentHost.addView(tab.web);
        tab.isHome = false;
        tab.error = false;
        home.setVisibility(View.GONE);
        if (errorView != null) errorView.hide();
        tab.url = url;
        tab.web.loadUrl(url);
        updateAddressDisplay();
    }

    public void loadUrlInNewTab(String url) {
        newTab(false);
        loadUrl(url);
    }

    public void reload() {
        BrowserTab t = current();
        if (t == null) return;
        if (t.isHome) {
            // 首页没有可刷新的文档，只刷新状态（代理/DNS 摘要）
            updateHomeStatus();
            return;
        }
        if (t.web != null) t.web.reload();
    }

    public void goBack() {
        BrowserTab t = current();
        if (t == null) return;
        if (t.web != null && t.web.canGoBack()) {
            t.web.goBack();
        } else if (!t.isHome) {
            showHome();
        }
    }

    public void goForward() {
        BrowserTab t = current();
        if (t != null && t.web != null && t.web.canGoForward()) t.web.goForward();
    }

    public void goHome() {
        showHome();
    }

    private void showHome() {
        BrowserTab t = current();
        if (t != null) {
            t.isHome = true;
            t.error = false;
            if (t.web != null) t.web.loadUrl("about:blank");
            t.title = "";
            t.url = "";
        }
        if (errorView != null) errorView.hide();
        home.setVisibility(View.VISIBLE);
        updateChrome();
        updateHomeStatus();
    }

    // ---------------------------------------------------------------- 工具栏动画

    public void setBarsHidden(boolean hide) {
        if (barsHidden == hide) return;
        if (!Prefs.gestureHide(this) && hide) return;
        barsHidden = hide;
        // 网页可视区随工具栏一起伸缩：工具栏收起时页面顶部补到状态栏下方，
        // 工具栏展开时让出 54dp，页面自己的头图/搜索框不会被压住
        if (contentHost != null) {
            contentHost.setPadding(0, contentTopInset(), 0, 0);
        }
        float topOffset = -(statusBarHeight + Ui.dpi(this, 54));
        topBar.animate().translationY(hide ? topOffset * 0.92f : 0f).setDuration(220)
                .setInterpolator(new DecelerateInterpolator()).start();
        float bOffset = navBarHeight + Ui.dpi(this, 80);
        bottomBar.animate().translationY(hide ? bOffset : 0f).setDuration(220)
                .setInterpolator(new DecelerateInterpolator()).start();
        bottomBar.animate().alpha(hide ? 0f : 1f).setDuration(hide ? 160 : 220).start();
    }

    // ---------------------------------------------------------------- 外部 Sheet

    public void showSheet(Sheet s) {
        if (currentSheet != null) currentSheet.dismiss();
        currentSheet = s;
        s.show();
    }

    public void dismissSheet() {
        if (currentSheet != null) {
            currentSheet.dismiss();
            currentSheet = null;
        }
    }

    public void openMenu() {
        openMenuFrom(null);
    }

    public void openMenuFrom(View anchor) {
        MenuSheet.show(this, theme);
    }

    public void openTabs() {
        TabsOverlay.show(this, theme);
    }

    public void openSettings() {
        SettingsSheet.show(this, theme);
    }

    public void openDns() {
        DnsSheet.show(this, theme);
    }

    /** 打开当前站点的证书详情。 */
    public void openCert() {
        BrowserTab t = current();
        if (t == null || t.isHome || t.url == null || t.url.isEmpty()) {
            toast("先打开一个网站");
            return;
        }
        if (!t.url.startsWith("https://")) {
            toast("当前页面不是 HTTPS，没有证书信息");
            return;
        }
        com.mica.browser.ui.sheets.CertSheet.show(this, theme, t.url);
    }

    /** 打开崩溃日志面板。 */
    public void openCrash() {
        com.mica.browser.ui.sheets.CrashSheet.show(this, theme);
    }

    /** 检查更新：多源查询（直连 + 多个镜像），结果用 UpdateSheet 展示。 */
    public void checkUpdate() {
        toast("正在检查更新…");
        com.mica.browser.update.UpdateChecker.check(this, r -> {
            if (isFinishing() || isDestroyed()) return;
            if (!r.ok) toast("所有查询源都失败");
            com.mica.browser.ui.sheets.UpdateSheet.show(this, theme, r);
        });
    }

    public void openProxy() {
        ProxySheet.show(this, theme);
    }

    public void openPlugins() {
        PluginsSheet.show(this, theme);
    }

    public void openDev() {
        DevSheet.show(this, theme);
    }

    /** 让用户挑一个 .zip 插件包（manifest.json + js/css）。 */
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
        } catch (Throwable ignored) {
        }
        String path = uri.getLastPathSegment();
        return path == null ? "script.user.js" : path;
    }

    private void installPlugin(final Uri uri) {
        toast("正在安装插件…");
        final String displayName = displayNameOf(uri);
        new Thread(() -> {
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
        }, "mica-plugin-install").start();
    }

    public void openBookmarks() {
        ListSheet.showBookmarks(this, theme);
    }

    public void openHistory() {
        ListSheet.showHistory(this, theme);
    }

    public void openDownloads() {
        ListSheet.showDownloads(this, theme);
    }

    public void promptUrl(String title, String hint, String initial, PromptSheet.Callback cb) {
        PromptSheet.show(this, theme, title, hint, initial, cb);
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
        for (BrowserTab t : tabs) {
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
        Intent prep = android.net.VpnService.prepare(this);
        if (prep != null) {
            pendingVpnAction = () -> com.mica.browser.dns.DnsVpnService.start(this, id, mode, ip, doh, label);
            startActivityForResult(prep, REQ_VPN);
        } else {
            com.mica.browser.dns.DnsVpnService.start(this, id, mode, ip, doh, label);
            toast("正在启动 DNS 代理…");
        }
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 0x33);
            } catch (Throwable ignored) {
            }
        }
    }

    public void stopDnsService() {
        com.mica.browser.dns.DnsVpnService.stop(this);
        DnsState.running = false;
        toast("DNS 代理已停止");
        updateHomeStatus();
    }

    // ---------------------------------------------------------------- BrowserFactory.Host

    @Override
    public void onPageStarted(BrowserTab tab, String url) {
        if (tab != current()) return;
        home.setVisibility(tab.isHome ? View.VISIBLE : View.GONE);
        if (errorView != null) errorView.hide();
        updateAddressDisplay();
        if (refreshIcon != null) refreshIcon.setType(Icons.CLOSE);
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
        if (refreshIcon != null) refreshIcon.setType(Icons.REFRESH);
        Backdrop.requestRefresh();
    }

    @Override
    public void onPageFinished(BrowserTab tab, String url) {
        if (tab != current()) return;
        updateChrome();
        if (refreshIcon != null) refreshIcon.setType(Icons.REFRESH);
        Backdrop.requestRefresh();
    }

    @Override
    public void onProgress(BrowserTab tab, int progress) {
        if (tab != current()) return;
        int w = topBar.getWidth();
        int px = (int) (w * progress / 100f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px, Ui.dpi(this, 2));
        lp.gravity = Gravity.BOTTOM;
        progressLine.setLayoutParams(lp);
        progressLine.setAlpha(progress >= 100 ? 0f : 1f);
        if (progress >= 100 && refreshIcon != null) refreshIcon.setType(Icons.REFRESH);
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
        BrowserTab nt = new BrowserTab(System.nanoTime(), from != null && from.incognito);
        nt.web = BrowserFactory.create(this, nt, this);
        nt.isHome = false;
        tabs.add(nt);
        int idx = tabs.size() - 1;
        new android.os.Handler(getMainLooper()).post(() -> selectTab(idx));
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
        scrollAcc += dy;
        if (scrollAcc > Ui.dpi(this, 24) && !barsHidden) {
            setBarsHidden(true);
            scrollAcc = 0;
        } else if (scrollAcc < -Ui.dpi(this, 12) && barsHidden) {
            setBarsHidden(false);
            scrollAcc = 0;
        }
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
        try {
            Intent i = url.startsWith("intent:") ? Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                    : new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(i);
        } catch (Exception e) {
            toast("无法打开该链接");
        }
    }

    @Override
    public void onRenderGone(BrowserTab tab) {
        int idx = tabs.indexOf(tab);
        if (idx >= 0) {
            toast("页面渲染进程已崩溃，已关闭该标签");
            if (tab.web != null) {
                if (tab.web.getParent() != null) ((ViewGroup) tab.web.getParent()).removeView(tab.web);
                tab.web.destroy();
            }
            tabs.remove(idx);
            if (tabs.isEmpty()) {
                currentIndex = -1;
                newTab(false);
            } else {
                currentIndex = Math.min(currentIndex, tabs.size() - 1);
                selectTab(currentIndex);
            }
        }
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
        if (currentSheet != null && currentSheet.isShown()) {
            dismissSheet();
            return;
        }
        if (TabsOverlay.isShowing()) {
            TabsOverlay.hide();
            return;
        }
        BrowserTab t = current();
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
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK && pendingVpnAction != null) {
                pendingVpnAction.run();
                toast("正在启动 DNS 代理…");
            } else {
                toast("未授权 VPN，DNS 切换需要该权限");
            }
            pendingVpnAction = null;
            return;
        }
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
        handleIntent(intent, false);
    }

    private void handleIntent(Intent intent, boolean openInNewTab) {
        if (intent == null || intent.getData() == null) return;
        String url = intent.getData().toString();
        new android.os.Handler(getMainLooper()).postDelayed(() -> {
            // 冷启动恢复了旧标签时，外部链接另开一页，不覆盖用户原来正在看的页面
            if (openInNewTab) loadUrlInNewTab(url);
            else loadUrl(url);
        }, 220);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateHomeStatus();
        for (BrowserTab t : tabs) if (t.web != null) t.web.onResume();
        if (currentSheet != null) currentSheet.dismiss();
        currentSheet = null;
    }

    @Override
    protected void onPause() {
        for (BrowserTab t : tabs) if (t.web != null) t.web.onPause();
        // 进程可能随时被回收，退到后台前先落盘标签快照
        saveTabs();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        for (BrowserTab t : tabs) if (t.web != null) t.web.destroy();
        tabs.clear();
        super.onDestroy();
    }
}
