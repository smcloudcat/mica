package com.mica.browser.ui;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.app.AppExecutors;
import com.mica.browser.browser.BrowserTab;
import com.mica.browser.data.Db;
import com.mica.browser.data.BookmarkOwner;
import com.mica.browser.app.Logs;
import com.mica.browser.R;
import com.mica.browser.data.Prefs;
import com.mica.browser.i18n.I18n;
import com.mica.browser.search.SearchEngines;
import com.mica.browser.search.Suggest;
import com.mica.browser.web.SiteSecurity;

import java.util.ArrayList;
import java.util.List;

/**
 * 顶栏 + 底栏：地址胶囊、安全标识、刷新、标签数、菜单入口、底部导航条，
 * 以及随滚动收起/展开的动画与地址栏状态同步。
 *
 * <p>这是从 Activity 里搬出来的最大一块：原来十几个视图字段与一组状态方法全挂在
 * Activity 上，改一处文案都要动 Activity。现在它自己建视图、自己刷新，只通过
 * {@link Host} 往外要「当前标签」和几个动作。
 */
public final class ChromeController {

    private static final int TOP_BAR_DP = 54;
    /** 「需要留意」的琥珀色：明文页面、被拦的混合内容都用它。 */
    private static final int WARN = 0xFFC08A3E;
    private static final int BOTTOM_BAR_DP = 56;

    public interface Host {
        Theme theme();

        boolean dark();

        BrowserTab current();

        /** 顶栏/底栏挂到哪个容器上。 */
        FrameLayout root();

        int tabCount();

        void loadUrl(String url);

        void openMenu();

        void openTabs();

        void openCert();

        void reload();

        void stopLoading();

        void goBack();

        void goForward();

        void goHome();

        void toggleBookmark();

        void updateHomeStatus();

        /** 状态栏 / 导航栏高度变化，网页容器与错误页要重新让位。 */
        void onInsetsChanged();
    }

    private final Activity activity;
    private final Host host;
    private final Theme theme;
    private final boolean dark;
    private final BookmarkOwner bookmarks;
    // UI-only identity token avoids relying on restored/nanotime tab IDs being unique.
    private BrowserTab bookmarkTab;
    private long bookmarkTabToken;

    private FrameLayout topBar;
    /** 顶栏内容行：要把状态栏高度让出来，否则内容被状态栏盖住。 */
    private LinearLayout topRow;
    private FrameLayout bottomBar;
    private FrameLayout pill;
    private EditText address;
    private IconView securityIcon;
    private FrameLayout securityWrap;
    private FrameLayout tabBtn;
    private FrameLayout refreshWrap;
    private IconView refreshIcon;
    private View progressLine;
    private TextView tabCount;
    private IconView backIcon;
    private IconView forwardIcon;
    private IconView starIcon;

    private FrameLayout suggestPanel;
    private LinearLayout suggestList;
    private int suggestSeq;

    private int statusBarHeight;
    private int navBarHeight;
    private boolean barsHidden;

    interface BookmarkFeedback {
        void show(int message, RuntimeException error);
    }

    public ChromeController(Activity activity, Host host) {
        this(activity, host, AppExecutors.single(),
                new android.os.Handler(android.os.Looper.getMainLooper())::post,
                bookmarkStore(activity.getApplicationContext()), (message, error) -> {
                    if (error != null) Logs.w("bookmark", "Bookmark operation failed", error);
                    android.widget.Toast.makeText(activity, I18n.s(message),
                            android.widget.Toast.LENGTH_SHORT).show();
                });
    }

    // Same production listener/view binding, with no database or executor globals required by tests.
    ChromeController(Activity activity, Host host, java.util.concurrent.Executor worker,
                     BookmarkOwner.Delivery delivery, BookmarkOwner.Store store,
                     BookmarkFeedback feedback) {
        this.activity = activity;
        this.host = host;
        this.theme = host.theme();
        this.dark = host.dark();
        bookmarks = new BookmarkOwner(worker, delivery, store, (id, url, marked, mutation, error) -> {
                    BrowserTab current = host.current();
                    if (current == null || current != bookmarkTab || current.isHome || bookmarkTabToken != id
                            || !java.util.Objects.equals(current.url, url)) return;
                    if (error != null) {
                        feedback.show(R.string.bookmark_operation_failed, error);
                        return;
                    }
                    showBookmark(marked);
                    if (mutation) feedback.show(
                            marked ? R.string.toast_bookmark_on : R.string.toast_bookmark_off, null);
                });
    }

    private static BookmarkOwner.Store bookmarkStore(android.content.Context app) {
        return new BookmarkOwner.Store() {
            @Override public boolean query(String url) {
                return Db.get(app).isBookmarkedChecked(url);
            }
            @Override public boolean toggle(String url, String title) {
                return Db.get(app).toggleBookmarkChecked(url, title);
            }
        };
    }

    private long bookmarkIdentity(BrowserTab tab) {
        if (bookmarkTab != tab) {
            bookmarkTab = tab;
            bookmarkTabToken++;
        }
        return bookmarkTabToken;
    }

    public void dispose() {
        bookmarks.dispose();
        bookmarkTab = null;
    }

    /** Capture title and identity on UI only; the worker never sees a tab or Activity. */
    public void toggleBookmark() {
        BrowserTab tab = host.current();
        if (tab == null || tab.isHome || tab.url == null || tab.url.isEmpty()) return;
        if (bookmarks.select(bookmarkIdentity(tab), tab.url)) showBookmark(false);
        bookmarks.toggle(tab.displayTitle());
    }

    private void showBookmark(boolean marked) {
        if (starIcon == null) return;
        starIcon.setType(marked ? Icons.STAR : Icons.BOOK);
        A11y.rename(starIcon.getParent() instanceof View ? (View) starIcon.getParent() : starIcon,
                marked ? I18n.s(R.string.nav_bookmark_on) : I18n.s(R.string.nav_bookmark_off));
    }

    public void build() {
        buildTopBar();
        buildBottomBar();
        buildSuggestPanel();
    }

    private int dp(float v) {
        return Ui.dpi(activity, v);
    }

    public int statusBarHeight() {
        return statusBarHeight;
    }

    public int navBarHeight() {
        return navBarHeight;
    }

    public boolean barsHidden() {
        return barsHidden;
    }

    /** 网页内容顶部要避让的高度：状态栏 +（工具栏展开时的）工具栏高度。 */
    public int contentTopInset() {
        return statusBarHeight + (barsHidden ? 0 : dp(TOP_BAR_DP));
    }

    public int topBarHeight() {
        return statusBarHeight + dp(TOP_BAR_DP);
    }

    private void buildTopBar() {
        topBar = new FrameLayout(activity);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(TOP_BAR_DP));
        lp.gravity = Gravity.TOP;
        host.root().addView(topBar, lp);

        FrostView frost = new FrostView(activity);
        frost.tint(dark ? 0xB8121620 : 0xB8FFFFFF, dark ? 0xD00E1119 : 0xDCFBFCFE);
        topBar.addView(frost, Ui.match());

        View hair = new View(activity);
        hair.setBackgroundColor(theme.divider);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.6f)));
        hlp.gravity = Gravity.BOTTOM;
        topBar.addView(hair, hlp);

        LinearLayout row = Ui.row(activity);
        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        rlp.topMargin = dp(5);
        rlp.leftMargin = dp(8);
        rlp.rightMargin = dp(6);
        topBar.addView(row, rlp);
        topRow = row;

        // 地址胶囊
        pill = new FrameLayout(activity);
        GradientDrawable pbg = Ui.roundStroke(
                dark ? 0x1FFFFFFF : 0xE6FFFFFF, dp(21),
                dark ? 0x1AFFFFFF : 0x66000000, Ui.dp(activity, 0.6f));
        pill.setBackground(pbg);
        row.addView(pill, Ui.lp(0, dp(42), 1));

        LinearLayout prow = Ui.row(activity);
        prow.setPadding(dp(14), 0, dp(6), 0);
        pill.addView(prow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 图标 22dp，外面套 34dp 点击区：手指好点，也方便看证书
        securityIcon = new IconView(activity, Icons.SEARCH, theme.textTertiary);
        securityIcon.setLayoutParams(new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        securityWrap = new FrameLayout(activity);
        securityWrap.addView(securityIcon);
        GradientDrawable swbg = new GradientDrawable();
        swbg.setShape(GradientDrawable.OVAL);
        swbg.setColor(0x00000000);
        Ui.addRipple(securityWrap, swbg, 0x22888888);
        securityWrap.setOnClickListener(v -> host.openCert());
        prow.addView(securityWrap, new LinearLayout.LayoutParams(dp(34), dp(34)));

        address = new EditText(activity);
        address.setBackground(null);
        address.setSingleLine(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        address.setTextSize(14.5f);
        address.setTextColor(theme.textPrimary);
        address.setHintTextColor(theme.textTertiary);
        address.setHint(I18n.s(R.string.nav_search_hint));
        address.setPadding(dp(10), 0, dp(6), 0);
        address.setIncludeFontPadding(false);
        address.setSelectAllOnFocus(true);
        address.setFocusable(false);
        address.setFocusableInTouchMode(false);
        prow.addView(address, Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));

        refreshIcon = new IconView(activity, Icons.REFRESH, theme.textSecondary);
        refreshWrap = new FrameLayout(activity);
        refreshWrap.setLayoutParams(new LinearLayout.LayoutParams(dp(34), dp(34)));
        refreshIcon.setLayoutParams(new FrameLayout.LayoutParams(dp(34), dp(34)));
        refreshWrap.addView(refreshIcon);
        GradientDrawable rbg = new GradientDrawable();
        rbg.setShape(GradientDrawable.OVAL);
        rbg.setColor(0x00000000);
        Ui.addRipple(refreshWrap, rbg, 0x22888888);
        refreshWrap.setOnClickListener(v -> {
            BrowserTab t = host.current();
            if (t != null && t.web != null && t.web.getProgress() < 100
                    && t.progress > 0 && t.progress < 100) {
                host.stopLoading();
            } else {
                host.reload();
            }
        });
        prow.addView(refreshWrap);
        A11y.label(refreshWrap, I18n.s(R.string.nav_refresh));

        pill.setOnClickListener(v -> focusAddress());
        // EditText 自己会吃掉点击，单独再挂一次，否则点地址栏没反应
        address.setOnClickListener(v -> focusAddress());

        // 标签数按钮
        tabBtn = new FrameLayout(activity);
        GradientDrawable tbg = new GradientDrawable();
        tbg.setShape(GradientDrawable.OVAL);
        tbg.setColor(dark ? 0x1FFFFFFF : 0x1A000000);
        Ui.addRipple(tabBtn, tbg, 0x33888888);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(40), dp(40));
        tlp.leftMargin = dp(8);
        row.addView(tabBtn, tlp);
        tabCount = Ui.boldText(activity, "1", 14f, theme.textPrimary);
        tabCount.setGravity(Gravity.CENTER);
        tabBtn.addView(tabCount, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        tabBtn.setOnClickListener(v -> host.openTabs());
        A11y.label(tabBtn, I18n.s(R.string.nav_tabs));

        FrameLayout menuBtn = Widgets.iconButton(activity, Icons.MORE_H, theme.textPrimary, 40,
                I18n.s(R.string.nav_more), v -> host.openMenu());
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(40), dp(40));
        mlp.leftMargin = dp(2);
        row.addView(menuBtn, mlp);

        progressLine = new View(activity);
        progressLine.setBackgroundColor(theme.accent);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(0, dp(2));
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
                hideSuggest();
                updateAddressDisplay();
            } else if (!address.getText().toString().trim().isEmpty()) {
                scheduleSuggest();
            }
        });
    }

    private void buildBottomBar() {
        bottomBar = new FrameLayout(activity);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(BOTTOM_BAR_DP));
        lp.gravity = Gravity.BOTTOM;
        lp.leftMargin = dp(12);
        lp.rightMargin = dp(12);
        lp.bottomMargin = dp(10);
        host.root().addView(bottomBar, lp);
        bottomBar.setElevation(Ui.dp(activity, 12));
        bottomBar.setClipToOutline(true);
        bottomBar.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(28));
            }
        });
        GradientDrawable bg = Ui.roundStroke(
                dark ? 0x40000000 : 0x40FFFFFF, dp(28),
                dark ? 0x1FFFFFFF : 0x66FFFFFF, Ui.dp(activity, 0.7f));
        bottomBar.setBackground(bg);

        FrostView frost = new FrostView(activity);
        frost.tint(dark ? 0xB0141922 : 0xA6FFFFFF, dark ? 0xCC0E1119 : 0xD2FAFBFE);
        bottomBar.addView(frost, Ui.match());

        LinearLayout row = Ui.row(activity);
        row.setPadding(dp(4), 0, dp(4), 0);
        bottomBar.addView(row, Ui.match());

        backIcon = new IconView(activity, Icons.BACK, theme.textPrimary);
        forwardIcon = new IconView(activity, Icons.FORWARD, theme.textPrimary);
        starIcon = new IconView(activity, Icons.BOOK, theme.textPrimary);

        row.addView(navItem(backIcon, I18n.s(R.string.nav_back), v -> host.goBack()),
                Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        row.addView(navItem(forwardIcon, I18n.s(R.string.nav_forward), v -> host.goForward()),
                Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        row.addView(navItem(new IconView(activity, Icons.HOME, theme.textPrimary), I18n.s(R.string.nav_home),
                        v -> host.goHome()),
                Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        row.addView(navItem(starIcon, I18n.s(R.string.nav_bookmark), v -> host.toggleBookmark()),
                Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        row.addView(navItem(new IconView(activity, Icons.GRID, theme.textPrimary), I18n.s(R.string.nav_grid),
                        v -> host.openMenu()),
                Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
    }

    private View navItem(IconView icon, String label, View.OnClickListener l) {
        FrameLayout f = new FrameLayout(activity);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(29), dp(29));
        lp.gravity = Gravity.CENTER;
        icon.setLayoutParams(lp);
        f.addView(icon);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x00000000);
        Ui.addRipple(f, bg, dark ? 0x33FFFFFF : 0x22888888);
        f.setOnClickListener(l);
        f.setClickable(true);
        A11y.label(f, label);
        return f;
    }

    // ---------------------------------------------------------------- 状态刷新

    public void updateChrome() {
        BrowserTab tab = host.current();
        updateAddressDisplay();
        if (tabCount != null) tabCount.setText(String.valueOf(host.tabCount()));
        if (tabBtn != null) {
            A11y.rename(tabBtn, I18n.s(R.string.nav_tabs_count, host.tabCount()));
        }
        if (backIcon != null) {
            backIcon.setIconColor(tab != null && tab.canGoBack() ? theme.textPrimary : theme.textTertiary);
            forwardIcon.setIconColor(tab != null && tab.canGoForward() ? theme.textPrimary : theme.textTertiary);
        }
        String bookmarkUrl = tab == null || tab.isHome ? null : tab.url;
        if (bookmarks.select(bookmarkIdentity(tab), bookmarkUrl)) showBookmark(false);
        if (progressLine != null) {
            progressLine.setLayoutParams(new FrameLayout.LayoutParams(0, dp(2)));
        }
        setBarsHidden(false);
        host.updateHomeStatus();
    }

    /** 地址栏右侧的刷新/停止图标：加载中用 X，加载完换回刷新箭头。 */
    public void setRefreshIcon(int type) {
        if (refreshIcon != null) refreshIcon.setType(type);
        if (refreshWrap != null) {
            A11y.rename(refreshWrap, type == Icons.CLOSE ? I18n.s(R.string.nav_stop) : I18n.s(R.string.nav_refresh));
        }
    }

    /**
     * 安全图标的读屏名（也充当点击后的说明）。
     *
     * <p>{@link IconView} 是 Canvas 自绘的，没有文字节点，不设 contentDescription
     * 时 TalkBack 只会念「按钮」，等于不可用。</p>
     */
    private void securityWrapDesc(String desc) {
        if (securityWrap == null) return;
        A11y.label(securityWrap, desc);
    }

    public void updateAddressDisplay() {
        BrowserTab tab = host.current();
        if (address == null || address.hasFocus()) return;
        if (tab == null || tab.isHome) {
            address.setText("");
            address.setHint(I18n.s(R.string.nav_search_hint));
            securityIcon.setType(Icons.SEARCH);
            securityIcon.setIconColor(theme.textTertiary);
            securityWrapDesc(I18n.s(R.string.nav_search));
        } else {
            address.setText(SearchEngines.pretty(tab.url));
            boolean https = SiteSecurity.isHttps(tab.url);
            if (tab.mixedBlocked > 0) {
                // https 页面里有 http 子资源被拦：比「未加密的主页」更值得提醒
                securityIcon.setType(Icons.WARNING);
                securityIcon.setIconColor(WARN);
                securityWrapDesc(I18n.s(R.string.nav_mixed_blocked, tab.mixedBlocked));
            } else {
                securityIcon.setType(https ? Icons.LOCK : Icons.GLOBE);
                // 明文页面不给「安全」的绿色，用琥珀色提示未加密
                securityIcon.setIconColor(https ? theme.accent3 : WARN);
                securityWrapDesc(https ? I18n.s(R.string.nav_https) : I18n.s(R.string.nav_http));
            }
        }
    }

    public void focusAddress() {
        BrowserTab tab = host.current();
        address.setFocusableInTouchMode(true);
        address.setFocusable(true);
        address.requestFocus();
        // 点地址栏时整段选中，直接输入就是新地址（浏览器通用习惯）
        if (tab != null && !tab.isHome) address.setText(tab.url);
        if (address.getText().length() > 0) address.selectAll();
        InputMethodManager imm = (InputMethodManager)
                activity.getSystemService(Activity.INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(address, InputMethodManager.SHOW_IMPLICIT);
        setBarsHidden(false);
    }

    private void submitAddress() {
        hideSuggest();
        String text = address.getText().toString().trim();
        if (text.isEmpty()) return;
        address.clearFocus();
        InputMethodManager imm = (InputMethodManager)
                activity.getSystemService(Activity.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(address.getWindowToken(), 0);
        host.loadUrl(SearchEngines.toUrl(text, Prefs.searchEngine(activity)));
    }

    // ---------------------------------------------------------------- 地址栏建议

    private void buildSuggestPanel() {
        suggestPanel = new FrameLayout(activity);
        GradientDrawable bg = Ui.roundStroke(
                dark ? 0xFF1A1F29 : 0xFFFFFFFF, dp(18),
                dark ? 0x26FFFFFF : 0x14000000, Ui.dp(activity, 0.8f));
        suggestPanel.setBackground(bg);
        suggestPanel.setElevation(Ui.dp(activity, 8));
        suggestPanel.setVisibility(View.GONE);

        suggestList = new LinearLayout(activity);
        suggestList.setOrientation(LinearLayout.VERTICAL);
        suggestList.setPadding(0, dp(6), 0, dp(6));
        suggestPanel.addView(suggestList, Ui.match());

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP;
        lp.leftMargin = dp(10);
        lp.rightMargin = dp(10);
        lp.topMargin = statusBarHeight + dp(TOP_BAR_DP) + dp(4);
        host.root().addView(suggestPanel, lp);

        address.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable e) {
                if (address.hasFocus()) scheduleSuggest();
            }
        });
    }

    /** 面板贴住顶栏底边；顶栏高度随 Insets 变。 */
    private void positionSuggestPanel() {
        if (suggestPanel == null) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) suggestPanel.getLayoutParams();
        lp.topMargin = statusBarHeight + dp(TOP_BAR_DP) + dp(4);
        suggestPanel.setLayoutParams(lp);
    }

    private void scheduleSuggest() {
        final int seq = ++suggestSeq;
        // 连打时少查几次库：120ms 内的输入算同一次
        AppExecutors.mainDelayed(() -> {
            if (seq != suggestSeq) return;
            refreshSuggest(seq);
        }, 120);
    }

    private void refreshSuggest(int seq) {
        final String q = address.getText().toString().trim();
        if (q.isEmpty()) {
            hideSuggest();
            return;
        }
        final String engine = SearchEngines.byId(Prefs.searchEngine(activity)).name;
        AppExecutors.run(() -> {
            List<Suggest.Entry> pool = new ArrayList<>();
            Db db = Db.get(activity);
            for (Db.Item b : db.bookmarks(q)) pool.add(new Suggest.Entry(b.url, b.title, 0, true));
            for (Db.Item h : db.history(40, q)) pool.add(new Suggest.Entry(h.url, h.title, h.visits, false));
            final List<Suggest.Item> items = Suggest.build(q, engine, pool, 6);
            AppExecutors.main(() -> {
                if (seq != suggestSeq) return;
                renderSuggest(items, q);
            });
        });
    }

    private void renderSuggest(List<Suggest.Item> items, final String q) {
        if (items == null || items.isEmpty()) {
            hideSuggest();
            return;
        }
        suggestList.removeAllViews();
        for (int i = 0; i < items.size(); i++) {
            final Suggest.Item it = items.get(i);
            if (i > 0) suggestList.addView(Ui.divider(activity, theme.divider, dp(44)));
            suggestList.addView(suggestRow(it, q));
        }
        if (suggestPanel.getVisibility() != View.VISIBLE) {
            suggestPanel.setAlpha(0f);
            suggestPanel.setVisibility(View.VISIBLE);
            suggestPanel.animate().alpha(1f).setDuration(120).start();
        }
    }

    private View suggestRow(final Suggest.Item it, final String q) {
        LinearLayout row = Ui.row(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), 0, dp(14), 0);

        int icon = it.type == Suggest.TYPE_SEARCH ? Icons.SEARCH
                : (it.type == Suggest.TYPE_BOOKMARK ? Icons.STAR : Icons.CLOCK);
        IconView iv = new IconView(activity, icon, theme.textTertiary);
        row.addView(iv, new LinearLayout.LayoutParams(dp(17), dp(17)));

        LinearLayout col = new LinearLayout(activity);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(12);
        col.setLayoutParams(clp);

        TextView title = Ui.text(activity, it.title, 14.5f, theme.textPrimary);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(title);

        String sub = it.type == Suggest.TYPE_SEARCH ? I18n.s(R.string.nav_search) : SearchEngines.pretty(it.url);
        TextView subView = Ui.text(activity, sub, 11.5f, theme.textTertiary);
        subView.setSingleLine(true);
        subView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(subView);
        row.addView(col);

        GradientDrawable rippleBg = new GradientDrawable();
        rippleBg.setColor(0x00000000);
        Ui.addRipple(row, rippleBg, dark ? 0x22FFFFFF : 0x14888888);
        row.setClickable(true);
        row.setOnClickListener(v -> {
            hideSuggest();
            address.clearFocus();
            InputMethodManager imm = (InputMethodManager)
                    activity.getSystemService(Activity.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(address.getWindowToken(), 0);
            if (it.type == Suggest.TYPE_SEARCH) {
                host.loadUrl(SearchEngines.toUrl(q, Prefs.searchEngine(activity)));
            } else {
                host.loadUrl(it.url);
            }
        });

        // 行高固定，列表不会因为标题长短跳动
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));
        return row;
    }

    public void hideSuggest() {
        if (suggestPanel == null || suggestPanel.getVisibility() != View.VISIBLE) return;
        suggestPanel.animate().alpha(0f).setDuration(90).withEndAction(() -> {
            suggestPanel.setVisibility(View.GONE);
            suggestList.removeAllViews();
        }).start();
    }


    // ---------------------------------------------------------------- 收起 / 展开

    public void setBarsHidden(boolean hide) {
        if (barsHidden == hide) return;
        if (!Prefs.gestureHide(activity) && hide) return;
        barsHidden = hide;
        if (hide) hideSuggest();
        // 网页可视区随工具栏一起伸缩：收起时页面顶部补到状态栏下方，
        // 展开时让出 54dp，页面自己的头图/搜索框不会被压住
        host.onInsetsChanged();
        float topOffset = -(statusBarHeight + dp(TOP_BAR_DP));
        topBar.animate().translationY(hide ? topOffset * 0.92f : 0f).setDuration(220)
                .setInterpolator(new DecelerateInterpolator()).start();
        float bOffset = navBarHeight + dp(80);
        bottomBar.animate().translationY(hide ? bOffset : 0f).setDuration(220)
                .setInterpolator(new DecelerateInterpolator()).start();
        bottomBar.animate().alpha(hide ? 0f : 1f).setDuration(hide ? 160 : 220).start();
    }

    /** 加载进度条：宽度跟着进度走，100% 后淡出。 */
    public void onProgress(int progress) {
        int w = topBar.getWidth();
        int px = (int) (w * progress / 100f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px, dp(2));
        lp.gravity = Gravity.BOTTOM;
        progressLine.setLayoutParams(lp);
        progressLine.setAlpha(progress >= 100 ? 0f : 1f);
        if (progress >= 100) setRefreshIcon(Icons.REFRESH);
    }

    /** 网页滚动：向下滚过阈值收起工具栏，向上滚一点就展开。 */
    public void onScroll(int dy) {
        scrollAcc += dy;
        if (scrollAcc > dp(24) && !barsHidden) {
            setBarsHidden(true);
            scrollAcc = 0;
        } else if (scrollAcc < -dp(12) && barsHidden) {
            setBarsHidden(false);
            scrollAcc = 0;
        }
    }

    private int scrollAcc;

    /** 系统栏尺寸变化：重新摆放顶栏与底栏。 */
    public void setInsets(int statusPx, int navPx) {
        statusBarHeight = statusPx;
        navBarHeight = navPx;
        if (topBar != null) {
            ViewGroup.LayoutParams lp = topBar.getLayoutParams();
            lp.height = statusBarHeight + dp(TOP_BAR_DP);
            topBar.setLayoutParams(lp);
        }
        if (topRow != null) {
            // 顶栏容器把状态栏那截也算进来了，内容行必须跟着下移；
            // 之前只在模拟器上验过（那边 statusBarHeight 为 0），真机上会被状态栏整个盖住
            FrameLayout.LayoutParams rlp = (FrameLayout.LayoutParams) topRow.getLayoutParams();
            rlp.topMargin = statusBarHeight + dp(5);
            topRow.setLayoutParams(rlp);
        }
        if (bottomBar != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) bottomBar.getLayoutParams();
            lp.bottomMargin = navBarHeight + dp(10);
            bottomBar.setLayoutParams(lp);
        }
        positionSuggestPanel();
        host.onInsetsChanged();
    }
}
