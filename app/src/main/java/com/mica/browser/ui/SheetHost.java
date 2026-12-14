package com.mica.browser.ui;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import com.mica.browser.MainActivity;
import com.mica.browser.browser.BrowserTab;
import com.mica.browser.ui.sheets.AdBlockSheet;
import com.mica.browser.ui.sheets.CertSheet;
import com.mica.browser.ui.sheets.CrashSheet;
import com.mica.browser.ui.sheets.DevSheet;
import com.mica.browser.ui.sheets.DnsSheet;
import com.mica.browser.ui.sheets.ListSheet;
import com.mica.browser.ui.sheets.LiteSheet;
import com.mica.browser.ui.sheets.MenuSheet;
import com.mica.browser.ui.sheets.NightSheet;
import com.mica.browser.ui.sheets.PluginsSheet;
import com.mica.browser.ui.sheets.PromptSheet;
import com.mica.browser.ui.sheets.ProxySheet;
import com.mica.browser.ui.sheets.ReadSheet;
import com.mica.browser.ui.sheets.SettingsSheet;
import com.mica.browser.ui.sheets.TabsOverlay;
import com.mica.browser.ui.sheets.UpdateSheet;
import com.mica.browser.update.UpdateChecker;

/**
 * 面板（Sheet）编排：同一时刻只留一个，负责记录当前面板、统一 dismiss，
 * 以及各入口的打开逻辑。
 *
 * <p>原来这段和窗口、标签、代理的代码混在 Activity 里，且所有 Sheet 都直接持有
 * Activity 引用，找不到一个「谁负责关面板」的唯一位置。
 */
public final class SheetHost {

    public interface Host {
        Theme theme();

        BrowserTab current();

        void toast(String msg);

        /** 页面已销毁（异步回调回来时不要再去碰视图）。 */
        boolean alive();
    }

    private final MainActivity activity;
    private final Host host;
    private Sheet current;
    private com.mica.browser.update.UpdateTask updateCheck;
    private long updateGeneration;
    private boolean disposed;

    public SheetHost(MainActivity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    public void show(Sheet s) {
        if (current != null) current.dismiss();
        current = s;
        s.show();
    }

    public void dismiss() {
        if (current != null) {
            current.dismiss();
            current = null;
        }
    }

    /** 当前是否有面板正开着（返回键要先关面板）。 */
    public boolean isShowing() {
        return current != null && current.isShown();
    }

    // ---------------------------------------------------------------- 各入口

    public void openMenu() {
        MenuSheet.show(activity, host.theme());
    }

    /** Include sheets presented directly, even while their exit animation is running. */
    public boolean blocksPageKeys() {
        return SheetAccessibility.hasOverlay(activity.getWindow().getDecorView()) || TabsOverlay.isShowing();
    }

    public void openTabs() {
        TabsOverlay.show(activity, host.theme());
    }

    public void openAdBlock() {
        AdBlockSheet.show(activity, host.theme());
    }

    public void openNight() {
        NightSheet.show(activity, host.theme());
    }

    public void openRead() {
        ReadSheet.show(activity, host.theme());
    }

    public void openSettings() {
        SettingsSheet.show(activity, host.theme());
    }

    public void openDns() {
        DnsSheet.show(activity, host.theme());
    }

    public void openProxy() {
        ProxySheet.show(activity, host.theme());
    }

    /** 精简版面板：说明无内核 + 按需下载完整版覆盖安装。 */
    public void openLite() {
        LiteSheet.show(activity, host.theme());
    }

    public void openPlugins() {
        PluginsSheet.show(activity, host.theme());
    }

    public void openDev() {
        DevSheet.show(activity, host.theme());
    }

    public void openBookmarks() {
        ListSheet.showBookmarks(activity, host.theme());
    }

    public void openHistory() {
        ListSheet.showHistory(activity, host.theme());
    }

    public void openDownloads() {
        ListSheet.showDownloads(activity, host.theme());
    }

    /** 打开当前站点的信息（连接安全 + 证书详情）。 */
    public void openCert() {
        BrowserTab t = host.current();
        if (t == null || t.isHome || t.url == null || t.url.isEmpty()) {
            host.toast(I18n.s(R.string.p34_module_open_site_first));
            return;
        }
        CertSheet.show(activity, host.theme(), t.url, t.mixedBlocked);
    }

    public void openCrash() {
        CrashSheet.show(activity, host.theme());
    }

    /** 检查更新：多源查询（直连 + 多个镜像），结果用 UpdateSheet 展示。 */
    public void checkUpdate() {
        if (disposed || !host.alive()) return;
        final long generation = ++updateGeneration;
        if (updateCheck != null) updateCheck.cancel();
        host.toast(I18n.s(R.string.p34_module_checking_update));
        updateCheck = UpdateChecker.check(activity, r -> {
            if (disposed || generation != updateGeneration || !host.alive()) return;
            updateCheck = null;
            if (!r.ok) host.toast(I18n.s(R.string.p34_module_all_sources_failed));
            UpdateSheet.show(activity, host.theme(), r);
        });
    }

    /** Main-thread teardown; stale metadata completions cannot reopen a result sheet. */
    public void dispose() {
        if (disposed) return;
        disposed = true;
        ++updateGeneration;
        if (updateCheck != null) {
            updateCheck.cancel();
            updateCheck = null;
        }
        dismiss();
    }

    public void promptUrl(String title, String hint, String initial, PromptSheet.Callback cb) {
        PromptSheet.show(activity, host.theme(), title, hint, initial, cb);
    }
}
