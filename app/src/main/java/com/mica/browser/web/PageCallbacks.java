package com.mica.browser.web;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.FrameLayout;

import com.mica.browser.app.Logs;
import com.mica.browser.browser.BrowserTab;
import com.mica.browser.browser.TabManager;
import com.mica.browser.ui.Backdrop;
import com.mica.browser.ui.ChromeController;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.sheets.ListSheet;

/**
 * 内核回调的实际实现。
 *
 * <p>这十几个回调原先直接长在 MainActivity 上（近 300 行），和布局、生命周期、
 * 面板入口搅在一起。搬出来之后 Activity 只剩视图层面的几个动作（{@link Host}），
 * 回调本身可以单独读、单独改。
 *
 * <p>两处带 Activity 状态的活也一并收进来了：
 * <ul>
 *   <li>文件选择器：回调挂起在 {@link #fileCallback}，结果从
 *       {@link #onActivityResult} 回来；</li>
 *   <li>全屏视频：自带一个懒建的黑色覆盖层，不用时连视图都不存在。</li>
 * </ul>
 */
public final class PageCallbacks implements BrowserHost {

    /** 文件选择器的 requestCode，宿主转交结果时要用。 */
    public static final int REQ_FILE = 0x11;

    public interface Host {

        Theme theme();

        BrowserTab current();

        /** 顶栏控制器（在 buildUi 之后才非空）。 */
        ChromeController chrome();

        TabManager tabManager();

        /** 全屏覆盖层的落点，通常是根容器。 */
        FrameLayout overlayHost();

        void toast(String s);

        void openUrl(String url);

        void openUrlInNewTab(String url);

        void openExternal(String url);

        void setHomeVisible(boolean visible);

        void showErrorPage(String url, int code, String desc);

        void hideErrorPage();
    }

    private final Activity act;
    private final Host host;

    private ValueCallback<Uri[]> fileCallback;

    private FrameLayout fullscreen;
    private WebChromeClient.CustomViewCallback fullscreenCallback;

    public PageCallbacks(Activity act, Host host) {
        this.act = act;
        this.host = host;
    }

    // ---------------------------------------------------------------- 页面状态

    @Override
    public void onPageStarted(BrowserTab tab, String url) {
        // 换页/刷新后覆盖层随旧文档一起没了，状态要复位
        tab.reading = false;
        if (tab != host.current()) return;
        host.setHomeVisible(tab.isHome);
        host.hideErrorPage();
        host.chrome().updateAddressDisplay();
        host.chrome().setRefreshIcon(Icons.CLOSE);
    }

    @Override
    public void onPageFinished(BrowserTab tab, String url) {
        if (tab != host.current()) return;
        host.chrome().updateChrome();
        host.chrome().setRefreshIcon(Icons.REFRESH);
        Backdrop.requestRefresh();
    }

    @Override
    public void onMixedContent(BrowserTab tab, int blocked) {
        if (tab != host.current()) return;
        host.chrome().updateAddressDisplay();
    }

    @Override
    public void onPageError(BrowserTab tab, String url, int code, String desc) {
        if (tab == null) return;
        // 别让标签页卡片显示内核的默认标题「网页无法打开」
        tab.title = I18n.s(R.string.p34_module_page_failed);
        if (tab != host.current()) return;
        host.showErrorPage(url, code, desc);
        host.chrome().setRefreshIcon(Icons.REFRESH);
        Backdrop.requestRefresh();
    }

    @Override
    public void onProgress(BrowserTab tab, int progress) {
        if (tab != host.current()) return;
        host.chrome().onProgress(progress);
        if (progress >= 100) host.chrome().setRefreshIcon(Icons.REFRESH);
        if (progress > 5) Backdrop.requestRefresh();
    }

    @Override
    public void onTitle(BrowserTab tab, String title) {
        if (tab != null && tab.error) return; // 错误页的默认标题不采用
        if (tab != host.current()) return;
        host.chrome().updateAddressDisplay();
    }

    @Override
    public void onFavicon(BrowserTab tab, Bitmap icon) {
        // 顶部胶囊按需自取，这里不做落盘
    }

    // ---------------------------------------------------------------- 标签 / 渲染

    @Override
    public WebView createWindowWebView(BrowserTab from) {
        BrowserTab nt = host.tabManager().createWindowTab(from);
        final int idx = host.tabManager().all().size() - 1;
        new Handler(Looper.getMainLooper()).post(() -> host.tabManager().select(idx));
        return nt.web;
    }

    @Override
    public void onRenderGone(BrowserTab tab) {
        host.tabManager().onRenderGone(tab);
    }

    // ---------------------------------------------------------------- 下载 / 文件

    @Override
    public void onDownload(String url, String userAgent, String contentDisposition, String mime, long size) {
        String guess = android.webkit.URLUtil.guessFileName(url, contentDisposition, mime);
        if (tryExternal(url, userAgent, mime, guess)) return;
        enqueueSystemDownload(url, userAgent, mime, guess);
    }

    /**
     * 尝试把下载交给外部下载器（Felldl 等）。返回 {@code true} 表示已经接管，
     * 调用方不要再派给系统下载器。
     *
     * <p>接管是增强而非替代：任何一步失败都要回落，所以这里只做「发起」，真正的
     * 结果判断和回落都在后台线程里完成。</p>
     */
    private boolean tryExternal(String url, String userAgent, String mime, String fileName) {
        if (!com.mica.browser.download.ExternalDownloader.shouldTakeOver(act, url)) return false;
        if (!com.mica.browser.download.ExternalDownloader.claimDispatch(url,
                android.os.SystemClock.elapsedRealtime())) return true; // 重复回调，静默吞掉

        // Do not even read WebView cookies until the explicit global opt-in is enabled.
        String cookie = "";
        if (com.mica.browser.download.ExternalDownloader.shareCookies(act)) {
            try {
                String c = android.webkit.CookieManager.getInstance().getCookie(url);
                if (c != null) cookie = c;
            } catch (Throwable e) {
                Logs.d("download", "cookie unavailable for download, dispatching without it", e);
            }
        }

        com.mica.browser.download.ExternalDownloader.Request req =
                new com.mica.browser.download.ExternalDownloader.Request(url);
        req.userAgent = userAgent;
        req.fileName = fileName;
        req.cookie = cookie;
        req.referer = url;

        com.mica.browser.app.AppExecutors.io().execute(() -> {
            String id;
            try {
                id = com.mica.browser.download.ExternalDownloader.submit(act, req);
            } catch (Throwable t) {
                Logs.d("download", "external downloader rejected, falling back to system: " + url, t);
                com.mica.browser.download.ExternalDownloader.forgetDispatch(url);
                com.mica.browser.app.AppExecutors.main(() -> {
                    if (act.isDestroyed()) return;
                    host.toast(I18n.s(R.string.extdl_fallback, brief(t)));
                    enqueueSystemDownload(url, userAgent, mime, fileName);
                });
                return;
            }
            Logs.d("download", "handed off to external downloader: " + url + " id=" + id);
            com.mica.browser.app.AppExecutors.main(() -> {
                if (act.isDestroyed()) return;
                host.toast(I18n.s(R.string.extdl_handed_off, fileName));
            });
        });
        return true;
    }

    /** 外部下载器的失败原因可能很长，提示里只留一句。 */
    private static String brief(Throwable t) {
        String m = t == null ? null : t.getMessage();
        if (m == null || m.trim().isEmpty()) return t == null ? "?" : t.getClass().getSimpleName();
        String s = m.trim().replaceAll("\\s+", " ");
        return s.length() > 80 ? s.substring(0, 80) : s;
    }

    private void enqueueSystemDownload(String url, String userAgent, String mime, String fileName) {
        try {
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            req.setMimeType(mime);
            req.addRequestHeader("User-Agent", userAgent);
            req.setTitle(fileName);
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
            DownloadManager dm = (DownloadManager) act.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) return;
            dm.enqueue(req);
            host.toast(I18n.s(R.string.p34_module_download_started, fileName));
        } catch (Exception e) {
            Logs.w("download", "系统下载器派发失败：" + url, e);
            host.toast(I18n.s(R.string.p34_module_download_failed, e.getMessage()));
        }
    }

    @Override
    public void onShowFileChooser(BrowserTab tab, ValueCallback<Uri[]> cb,
                                  WebChromeClient.FileChooserParams params) {
        // 上一次的没回收就先回空，避免内核那边一直挂着等结果
        if (fileCallback != null) fileCallback.onReceiveValue(null);
        fileCallback = cb;
        try {
            Intent intent = params.createIntent();
            act.startActivityForResult(Intent.createChooser(intent, I18n.s(R.string.p34_module_choose_file)), REQ_FILE);
        } catch (ActivityNotFoundException e) {
            fileCallback = null;
            host.toast(I18n.s(R.string.p34_module_no_file_picker));
        }
    }

    /** 宿主把 onActivityResult 转过来；不属于文件选择器的 requestCode 一律无视。 */
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_FILE || fileCallback == null) return;
        Uri[] results = null;
        if (resultCode == Activity.RESULT_OK && data != null) {
            ClipData clip = data.getClipData();
            if (clip != null) {
                int n = clip.getItemCount();
                results = new Uri[n];
                for (int i = 0; i < n; i++) results[i] = clip.getItemAt(i).getUri();
            } else if (data.getData() != null) {
                results = new Uri[]{data.getData()};
            }
        }
        fileCallback.onReceiveValue(results);
        fileCallback = null;
    }

    // ---------------------------------------------------------------- 长按

    @Override
    public void onLongPress(BrowserTab tab, WebView.HitTestResult result) {
        final String extra = result.getExtra();
        final int type = result.getType();
        final String[] items = LongPressMenu.items(type);
        final String[] actions = LongPressMenu.actions(type);
        if (extra == null || items == null || actions == null) return;
        ListSheet.showActions(act, host.theme(), items, index -> {
            switch (actions[index]) {
                case LongPressMenu.ACT_NEW_TAB:
                    host.openUrlInNewTab(extra);
                    break;
                case LongPressMenu.ACT_VIEW:
                    host.openUrl(extra);
                    break;
                case LongPressMenu.ACT_COPY:
                    ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("url", extra));
                    host.toast(I18n.s(R.string.p34_module_copied));
                    break;
                case LongPressMenu.ACT_DOWNLOAD:
                    onDownload(extra, "", "", null, 0);
                    break;
            }
        });
    }

    // ---------------------------------------------------------------- 滚动 / 全屏

    @Override
    public void onScroll(BrowserTab tab, int dy) {
        if (tab != host.current()) return;
        host.chrome().onScroll(dy);
        // 滚动期间不做磨砂取样，避免软绘制 WebView 造成掉帧与闪烁
        Backdrop.onScroll();
    }

    @Override
    public void onFullscreen(View view, WebChromeClient.CustomViewCallback callback) {
        FrameLayout box = overlay();
        if (box.getChildCount() > 0) {
            callback.onCustomViewHidden();
            return;
        }
        box.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        box.setVisibility(View.VISIBLE);
        fullscreenCallback = callback;
    }

    @Override
    public void onHideFullscreen() {
        hideFullscreen();
    }

    /** 退出全屏（覆盖层常驻，只在第一次全屏时才建）。 */
    public void hideFullscreen() {
        if (fullscreen == null) return;
        WebChromeClient.CustomViewCallback cb = fullscreenCallback;
        fullscreenCallback = null;
        fullscreen.removeAllViews();
        fullscreen.setVisibility(View.GONE);
        if (cb != null) cb.onCustomViewHidden();
    }

    public boolean isFullscreen() {
        return fullscreen != null && fullscreen.getVisibility() == View.VISIBLE;
    }

    private FrameLayout overlay() {
        if (fullscreen == null) {
            fullscreen = new FrameLayout(act);
            fullscreen.setVisibility(View.GONE);
            fullscreen.setBackgroundColor(0xFF000000);
            host.overlayHost().addView(fullscreen, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        return fullscreen;
    }

    @Override
    public void onExternalScheme(String url) {
        host.openExternal(url);
    }
}
