package com.mica.browser.browser;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.app.Activity;
import android.view.ViewGroup;
import android.webkit.WebView;

import com.mica.browser.devtools.DevTools;
import com.mica.browser.web.BrowserFactory;
import com.mica.browser.web.BrowserHost;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 标签页集合：创建、切换、关闭、持久化、渲染进程崩溃兜底。
 *
 * <p>原来 tabs / currentIndex 直接挂在 Activity 上，顺带把 WebView 挂载、首页显隐、
 * 工具栏刷新也一起做了。现在只留数据与生命周期，界面侧通过 {@link Host} 回调出去。
 */
public final class TabManager {

    private static final ClosedTabs CLOSED_TABS = new ClosedTabs();

    private final TabSessionRepository sessions;
    private final long sessionOwner;
    private TabSessionRestore.Request restoreRequest;
    private boolean restorePending;
    private boolean disposed;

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
    private final TabLifecycleBudget<WebView> lifecycle = new TabLifecycleBudget<>(
            new TabLifecycleBudget.Lifecycle<WebView>() {
                @Override public void pause(WebView page) { page.onPause(); }
                @Override public void resume(WebView page) { page.onResume(); }
            });

    public TabManager(Activity activity, BrowserHost browserHost, Host host) {
        this.activity = activity;
        this.browserHost = browserHost;
        this.host = host;
        sessions = TabSessionRepository.get(activity);
        sessionOwner = sessions.newOwner();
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
        invalidatePendingRestore();
        if (incognito) host.toast(I18n.s(R.string.incognito_boundary));
        BrowserTab tab = new BrowserTab(System.nanoTime(), incognito);
        tab.web = BrowserFactory.create(activity, tab, browserHost);
        tabs.add(tab);
        select(tabs.size() - 1);
    }

    public void select(int index) {
        if (index < 0 || index >= tabs.size()) return;
        BrowserTab prev = current();
        BrowserTab tab = tabs.get(index);
        if (prev != tab && prev != null && prev.web != null && prev.web.getParent() != null) {
            ((ViewGroup) prev.web.getParent()).removeView(prev.web);
        }
        currentIndex = index;
        boolean webCreated = tab.web == null;
        if (webCreated) {
            tab.web = BrowserFactory.create(activity, tab, browserHost);
        }
        if (tab.web.getParent() == null) {
            host.contentHost().addView(tab.web);
        }
        lifecycle.select(tab.web);
        DevTools.setCurrent(tab.web);
        DevTools.setMeta(tab.web, tab.url, tab.title);
        if (TabState.needsInitialNavigation(webCreated, tab.isHome, tab.url)) {
            tab.web.loadUrl(tab.url);
        }
        host.onTabSelected(tab);
    }

    public void close(int index) {
        invalidatePendingRestore();
        if (index < 0 || index >= tabs.size()) return;
        BrowserTab removed = tabs.get(index);
        BrowserTab active = current();
        if (active != null && !active.incognito) {
            CLOSED_TABS.record(removed.title, removed.url, removed.incognito, removed.isHome,
                    removed.error, ClosedTabs.CloseCause.EXPLICIT_USER_ACTION);
        }
        removeTab(index);
        save();
    }

    /** Return a stable newest-first list for normal-mode UI; never reveals it to private tabs. */
    public List<ClosedTabs.Entry> recentlyClosed(boolean incognitoMode) {
        return incognitoMode ? java.util.Collections.emptyList() : CLOSED_TABS.snapshot();
    }

    public void clearRecentlyClosed() {
        CLOSED_TABS.clear();
    }

    /** Clear the session-only tab undo stack only after the history transaction commits. */
    public static void clearRecentlyClosedAfterHistoryClear() {
        CLOSED_TABS.clear();
    }

    /**
     * Reopen an entry as a new normal tab. It is consumed once WebView accepts the navigation;
     * this is dispatch success only, not a guarantee that an asynchronous network load finishes.
     * WebView history/form state is not retained by this session-only URL/title undo feature.
     */
    public boolean reopenRecentlyClosed(ClosedTabs.Entry entry) {
        if (disposed || entry == null || !CLOSED_TABS.contains(entry)
                || !ClosedTabs.isRestorableWebUrl(entry.url)) return false;
        invalidatePendingRestore();
        BrowserTab previous = current();
        int previousIndex = currentIndex;
        BrowserTab tab = new BrowserTab(System.nanoTime(), false);
        tab.isHome = false;
        tab.error = false;
        tab.title = entry.title;
        tab.url = entry.url;
        tabs.add(tab);
        int tabIndex = tabs.size() - 1;
        try {
            select(tabIndex);
            if (tab.web == null || !CLOSED_TABS.consume(entry)) {
                rollbackReopenedTab(tab, previous, previousIndex);
                return false;
            }
            save();
            return true;
        } catch (RuntimeException error) {
            com.mica.browser.app.Logs.w("tabs", "最近关闭标签恢复失败，保留记录", error);
            rollbackReopenedTab(tab, previous, previousIndex);
            return false;
        }
    }

    /** Roll back only the exact attempted identity and restore the exact previous selection. */
    private void rollbackReopenedTab(BrowserTab failed, BrowserTab previous, int previousIndex) {
        int failedIndex = tabs.indexOf(failed);
        if (failedIndex >= 0) tabs.remove(failedIndex);
        destroy(failed);
        if (previous != null) {
            int restoreIndex = tabs.indexOf(previous);
            if (restoreIndex >= 0) {
                currentIndex = restoreIndex;
                select(restoreIndex);
                return;
            }
        }
        if (tabs.isEmpty()) {
            currentIndex = -1;
            newTab(false);
            return;
        }
        currentIndex = Math.max(0, Math.min(previousIndex, tabs.size() - 1));
        select(currentIndex);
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
        invalidatePendingRestore();
        CLOSED_TABS.clear();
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
        invalidatePendingRestore();
        BrowserTab nt = new BrowserTab(System.nanoTime(), from != null && from.incognito);
        nt.web = BrowserFactory.create(activity, nt, browserHost);
        nt.isHome = false;
        tabs.add(nt);
        lifecycle.addBackground(nt.web);
        return nt;
    }

    /** Main-thread only; pauses this manager's pages, never process-wide JavaScript timers. */
    public void onHostPause() {
        lifecycle.setHostResumed(false);
    }

    /** Only the selected live page resumes; background pages retain their DOM and history. */
    public void onHostResume() {
        lifecycle.setHostResumed(true);
    }

    /**
     * Main-thread system memory-pressure hook. Only untouched background native-home
     * instances are expendable. Ordinary documents (including GET pages), private
     * tabs, and home tabs with any document/history remain live: URL alone cannot
     * establish that destroying a WebView preserves forms, POST state or JS state.
     * Selecting a reclaimed home lazily creates its empty WebView again.
     *
     * @return number of WebView instances released, not number of tabs removed
     */
    public int onTrimMemory(int level) {
        if (!TabMemoryReclaimPolicy.shouldReclaim(level)) return 0;
        BrowserTab selected = current();
        int released = 0;
        for (BrowserTab tab : tabs) {
            if (tab == null || tab.web == null
                    || !TabMemoryReclaimPolicy.isCandidate(tab == selected, tab.incognito,
                            tab.isHome, tab.url, tab.error, tab.reading)) continue;
            WebView web = tab.web;
            // Also protect unexpectedly attached instances rather than detaching UI.
            if (web.getParent() != null) continue;
            android.webkit.WebBackForwardList history = web.copyBackForwardList();
            if (history == null || !TabMemoryReclaimPolicy.hasEmptyWebState(
                    web.getUrl(), web.getOriginalUrl(), history.getSize())) continue;
            destroy(tab);
            released++;
        }
        return released;
    }

    /** Main-thread teardown, unlike closeAll(): never creates a replacement or saves a session. */
    public void dispose() {
        disposed = true;
        invalidatePendingRestore();
        lifecycle.setHostResumed(false);
        for (BrowserTab tab : new ArrayList<>(tabs)) destroy(tab);
        tabs.clear();
        currentIndex = -1;
        lifecycle.clear();
    }

    private void destroy(BrowserTab tab) {
        if (tab == null || tab.web == null) return;
        lifecycle.remove(tab.web);
        if (tab.web.getParent() != null) ((ViewGroup) tab.web.getParent()).removeView(tab.web);
        DevTools.release(tab.web);
        com.mica.browser.plugin.PluginBridge.revoke(tab.web);
        tab.web.stopLoading();
        tab.web.loadUrl("about:blank");
        tab.web.destroy();
        tab.web = null;
    }

    // ---------------------------------------------------------------- 持久化

    /** Main-thread startup; completion is dropped after user mutation, owner change or disposal. */
    public void restoreAsync(Consumer<Boolean> completion) {
        invalidatePendingRestore();
        if (disposed || !tabs.isEmpty()) return;
        restorePending = true;
        restoreRequest = sessions.restoreAsync(sessionOwner, (session, error) -> {
            restorePending = false;
            restoreRequest = null;
            if (disposed || !tabs.isEmpty()) return;
            if (error != null) android.util.Log.w("MicaTabs", "读取标签快照失败", error);
            boolean restored = error == null && session != null && applyRestoredSession(session);
            completion.accept(restored);
        });
    }

    /** Navigation/UI actions take precedence over a late cold-start result. */
    public void invalidatePendingRestore() {
        restorePending = false;
        if (restoreRequest != null) restoreRequest.cancel();
        restoreRequest = null;
    }

    private boolean applyRestoredSession(TabSnapshot session) {
        List<TabSnapshot.Entry> rows = session.rows;
        if (rows.isEmpty()) return false;
        for (TabSnapshot.Entry r : rows) {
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

    /** UI thread captures values only; the application-scoped worker performs database I/O. */
    public void save() {
        // Lifecycle pause before restoration must not replace the stored session with no tabs.
        if (disposed || (restorePending && tabs.isEmpty())) return;
        List<TabSnapshot.Entry> values = new ArrayList<>();
        for (BrowserTab tab : tabs) {
            values.add(tab == null ? null : new TabSnapshot.Entry(
                    tab.url, tab.title, tab.isHome, tab.incognito));
        }
        // Empty/all-private snapshots must clear the old normal session, not skip the save.
        // Returning from onPause does NOT guarantee this best-effort async write has committed.
        sessions.save(sessionOwner, TabSnapshot.capture(values, currentIndex));
    }
}