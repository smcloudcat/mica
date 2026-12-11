package com.mica.browser.browser;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.app.Activity;
import android.view.ViewGroup;

import com.mica.browser.data.Db;
import com.mica.browser.data.Prefs;
import com.mica.browser.devtools.DevTools;
import com.mica.browser.web.BrowserFactory;
import com.mica.browser.web.BrowserHost;

import java.util.ArrayList;
import java.util.List;

/**
 * 标签页集合：创建、切换、关闭、持久化、渲染进程崩溃兜底。
 *
 * <p>原来 tabs / currentIndex 直接挂在 Activity 上，顺带把 WebView 挂载、首页显隐、
 * 工具栏刷新也一起做了。现在只留数据与生命周期，界面侧通过 {@link Host} 回调出去。
 */
public final class TabManager {

    /** 持久化上限：再多也没人翻，反而拖慢冷启动。 */
    private static final int MAX_SAVED = 30;

    public interface Host {
        ViewGroup contentHost();

        void toast(String msg);

        /** 当前标签换了一个：首页显隐、错误页同步、地址栏与工具栏刷新。 */
        void onTabSelected(BrowserTab tab);

        /** 标签数量变了但当前页没换（例如关了后台标签）。 */
        void onTabCountChanged();
    }

    private final Activity activity;
    private final BrowserHost browserHost;
    private final Host host;
    private final List<BrowserTab> tabs = new ArrayList<>();
    private int currentIndex = -1;

    public TabManager(Activity activity, BrowserHost browserHost, Host host) {
        this.activity = activity;
        this.browserHost = browserHost;
        this.host = host;
    }

    public List<BrowserTab> all() {
        return tabs;
    }

    public int currentIndex() {
        return currentIndex;
    }

    public BrowserTab current() {
        if (currentIndex < 0 || currentIndex >= tabs.size()) return null;
        return tabs.get(currentIndex);
    }

    public BrowserTab at(int index) {
        if (index < 0 || index >= tabs.size()) return null;
        return tabs.get(index);
    }

    public void newTab(boolean incognito) {
        if (incognito) host.toast(I18n.s(R.string.incognito_boundary));
        BrowserTab tab = new BrowserTab(System.nanoTime(), incognito);
        tab.web = BrowserFactory.create(activity, tab, browserHost);
        tabs.add(tab);
        select(tabs.size() - 1);
    }

    public void select(int index) {
        if (index < 0 || index >= tabs.size()) return;
        BrowserTab prev = current();
        if (prev != null && prev.web != null && prev.web.getParent() != null) {
            ((ViewGroup) prev.web.getParent()).removeView(prev.web);
        }
        currentIndex = index;
        BrowserTab tab = tabs.get(index);
        boolean webCreated = tab.web == null;
        if (webCreated) {
            tab.web = BrowserFactory.create(activity, tab, browserHost);
        }
        if (tab.web.getParent() == null) {
            host.contentHost().addView(tab.web);
        }
        DevTools.setCurrent(tab.web);
        DevTools.setMeta(tab.web, tab.url, tab.title);
        if (TabState.needsInitialNavigation(webCreated, tab.isHome, tab.url)) {
            tab.web.loadUrl(tab.url);
        }
        host.onTabSelected(tab);
    }

    public void close(int index) {
        if (index < 0 || index >= tabs.size()) return;
        removeTab(index);
        save();
    }

    /** Keep the selected tab's identity until the old list indices have been resolved. */
    private void removeTab(int index) {
        BrowserTab previous = current();
        int nextIndex = TabState.selectedIndexAfterRemoval(currentIndex, index, tabs.size());
        BrowserTab removed = tabs.remove(index);
        destroy(removed);
        if (tabs.isEmpty()) {
            currentIndex = -1;
            newTab(false);
            return;
        }
        if (removed == previous) {
            // The old current no longer exists: do not detach a surviving background tab
            // by looking up its shifted index from select().
            currentIndex = -1;
            select(nextIndex);
        } else {
            currentIndex = nextIndex;
            host.onTabCountChanged();
        }
    }

    public void closeAll() {
        for (BrowserTab t : new ArrayList<>(tabs)) destroy(t);
        tabs.clear();
        currentIndex = -1;
        newTab(false);
        save();
    }

    public void reopenAsIncognito() {
        BrowserTab t = current();
        if (t == null) return;
        String url = t.url;
        newTab(true);
        BrowserTab nt = current();
        if (nt != null && nt.web != null && url != null && !url.isEmpty()) {
            nt.isHome = false;
            nt.url = url;
            nt.web.loadUrl(url);
        }
    }

    /** 渲染进程崩溃：关掉这个标签，别留一个永久白屏的页面。 */
    public void onRenderGone(BrowserTab tab) {
        int idx = tabs.indexOf(tab);
        if (idx < 0) return;
        host.toast(I18n.s(R.string.p34_module_renderer_crashed));
        removeTab(idx);
    }

    /** 给 window.open / target=_blank 造一个后台标签，返回它；调用方随后 select。 */
    public BrowserTab createWindowTab(BrowserTab from) {
        BrowserTab nt = new BrowserTab(System.nanoTime(), from != null && from.incognito);
        nt.web = BrowserFactory.create(activity, nt, browserHost);
        nt.isHome = false;
        tabs.add(nt);
        return nt;
    }

    private void destroy(BrowserTab tab) {
        if (tab == null || tab.web == null) return;
        if (tab.web.getParent() != null) ((ViewGroup) tab.web.getParent()).removeView(tab.web);
        DevTools.release(tab.web);
        tab.web.stopLoading();
        tab.web.loadUrl("about:blank");
        tab.web.destroy();
        tab.web = null;
    }

    // ---------------------------------------------------------------- 持久化

    /**
     * 从数据库恢复上次的标签（无痕标签不进库，因此不会恢复）。
     *
     * @return 是否恢复出了标签（false 表示调用方需要新建一个）
     */
    public boolean restore() {
        Db.TabSession session;
        try {
            session = Db.get(activity).loadTabSession(Prefs.getInt(activity, "tab_cur", 0));
        } catch (Exception e) {
            android.util.Log.w("MicaTabs", "读取标签快照失败", e);
            return false;
        }
        List<Db.TabRow> rows = session.rows;
        if (rows.isEmpty()) return false;
        for (Db.TabRow r : rows) {
            BrowserTab tab = new BrowserTab(System.nanoTime(), false);
            String u = r.url == null ? "" : r.url;
            boolean home = u.isEmpty() || u.startsWith("mica://") || u.equals("about:home");
            tab.isHome = home;
            tab.url = home ? "" : u;
            tab.title = r.title == null ? "" : r.title;
            tabs.add(tab);
        }
        select(session.selectedIndex);
        return true;
    }

    /** 把当前标签快照写进数据库（跳过无痕标签）。 */
    public void save() {
        if (tabs.isEmpty()) return;
        BrowserTab cur = current();
        List<Db.TabRow> rows = new ArrayList<>();
        int curSaved = -1;
        int lastSaved = 0;
        for (BrowserTab t : tabs) {
            if (t == null || t.incognito) continue;
            if (rows.size() >= MAX_SAVED) break;
            if (t == cur) curSaved = rows.size();
            String u = t.isHome ? "" : (t.url == null ? "" : t.url);
            rows.add(new Db.TabRow(u, t.title));
            lastSaved = rows.size() - 1;
        }
        // 无痕或超出持久化上限的当前标签，回退到最后一个已保存普通标签。
        // 保持同步：onPause 调用返回前落盘，避免异步任务尚未执行时进程被回收。
        try {
            Db.get(activity).saveTabs(rows, curSaved >= 0 ? curSaved : lastSaved);
        } catch (Exception e) {
            android.util.Log.w("MicaTabs", "保存标签快照失败，保留上次会话", e);
        }
    }
}