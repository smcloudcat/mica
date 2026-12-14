package com.mica.browser.web;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.app.Activity;
import android.app.DownloadManager;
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
 *   <li>文件选择器：回调由一次性所有权槽保存，结果从
 *       {@link #onActivityResult} 回来；</li>
 *   <li>全屏视频：自带一个懒建的黑色覆盖层，不用时连视图都不存在。</li>
 * </ul>
 */
public final class PageCallbacks implements BrowserHost {

    /** First file request code; Host must forward all unhandled activity results. */
    public static final int REQ_FILE = 0x11;
    // Reserved to this owner. Never reuse a code: an old picker may still return a result.
    private int nextFileRequest = REQ_FILE;
    private int pendingFileRequest = -1;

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

    private final PageCallbackState<ValueCallback<Uri[]>, WebChromeClient.CustomViewCallback> state =
            new PageCallbackState<>();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private FrameLayout fullscreen;

    public PageCallbacks(Activity act, Host host) {
        this.act = act;
        this.host = host;
    }

    // ---------------------------------------------------------------- 页面状态

    @Override
    public void onPageStarted(BrowserTab tab, String url) {
        if (state.isDisposed()) return;
        // 换页/刷新后覆盖层随旧文档一起没了，状态要复位
        tab.readerGeneration++;
        tab.reading = false;
        if (state.isDisposed() || tab != host.current()) return;
        host.setHomeVisible(tab.isHome);
        host.hideErrorPage();
        host.chrome().updateAddressDisplay();
        host.chrome().setRefreshIcon(Icons.CLOSE);
    }

    @Override
    public void onPageFinished(BrowserTab tab, String url) {
        if (state.isDisposed() || tab != host.current()) return;
        host.chrome().updateChrome();
        host.chrome().setRefreshIcon(Icons.REFRESH);
        Backdrop.requestRefresh();
    }

    @Override
    public void onMixedContent(BrowserTab tab, int blocked) {
        if (state.isDisposed() || tab != host.current()) return;
        host.chrome().updateAddressDisplay();
    }

    @Override
    public void onPageError(BrowserTab tab, String url, int code, String desc) {
        if (state.isDisposed() || tab == null) return;
        // 别让标签页卡片显示内核的默认标题「网页无法打开」
        tab.title = I18n.s(R.string.p34_module_page_failed);
        if (state.isDisposed() || tab != host.current()) return;
        host.showErrorPage(url, code, desc);
        host.chrome().setRefreshIcon(Icons.REFRESH);
        Backdrop.requestRefresh();
    }

    @Override
    public void onProgress(BrowserTab tab, int progress) {
        if (state.isDisposed() || tab != host.current()) return;
        host.chrome().onProgress(progress);
        if (progress >= 100) host.chrome().setRefreshIcon(Icons.REFRESH);
        if (progress > 5) Backdrop.requestRefresh();
    }

    @Override
    public void onTitle(BrowserTab tab, String title) {
        if (tab != null && tab.error) return; // 错误页的默认标题不采用
        if (state.isDisposed() || tab != host.current()) return;
        host.chrome().updateAddressDisplay();
    }

    @Override
    public void onFavicon(BrowserTab tab, Bitmap icon) {
        // 顶部胶囊按需自取，这里不做落盘
    }

    // ---------------------------------------------------------------- 标签 / 渲染

    @Override
    public WebView createWindowWebView(BrowserTab from) {
        if (state.isDisposed()) return null;
        BrowserTab nt = host.tabManager().createWindowTab(from);
        ui.post(state.guard(() -> {
            int index = host.tabManager().all().indexOf(nt);
            if (index >= 0) host.tabManager().select(index);
        }));
        return nt.web;
    }

    @Override
    public void onRenderGone(BrowserTab tab) {
        if (state.isDisposed()) return;
        host.tabManager().onRenderGone(tab);
    }

    // ---------------------------------------------------------------- 下载 / 文件

    @Override
    public void onDownload(String url, String userAgent, String contentDisposition, String mime, long size) {
        if (state.isDisposed()) return;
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

        // Accepted downloads outlive this UI owner. Never cancel a system download on dispose.
        final Context app = act.getApplicationContext();
        com.mica.browser.app.AppExecutors.io().execute(() -> {
            String id;
            try {
                id = com.mica.browser.download.ExternalDownloader.submit(app, req);
            } catch (Throwable t) {
                Logs.d("download", "external downloader rejected, falling back to system: " + url, t);
                com.mica.browser.download.ExternalDownloader.forgetDispatch(url);
                enqueueSystemDownload(app, url, userAgent, mime, fileName);
                postUi(() -> host.toast(I18n.s(R.string.extdl_fallback, brief(t))));
                return;
            }
            Logs.d("download", "handed off to external downloader: " + url + " id=" + id);
            postUi(() -> host.toast(I18n.s(R.string.extdl_handed_off, fileName)));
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

    private void postUi(Runnable action) {
        if (state.isDisposed()) return;
        ui.post(state.guard(() -> {
            if (!act.isDestroyed() && !act.isFinishing()) action.run();
        }));
    }

    private void enqueueSystemDownload(String url, String userAgent, String mime, String fileName) {
        enqueueSystemDownload(act.getApplicationContext(), url, userAgent, mime, fileName);
    }

    private void enqueueSystemDownload(Context context, String url, String userAgent, String mime, String fileName) {
        try {
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            req.setMimeType(mime);
            req.addRequestHeader("User-Agent", userAgent);
            req.setTitle(fileName);
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
            DownloadManager dm = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) return;
            dm.enqueue(req);
            postUi(() -> host.toast(I18n.s(R.string.p34_module_download_started, fileName)));
        } catch (Exception e) {
            Logs.w("download", "系统下载器派发失败：" + url, e);
            postUi(() -> host.toast(I18n.s(R.string.p34_module_download_failed, e.getMessage())));
        }
    }

    @Override
    public void onShowFileChooser(BrowserTab tab, ValueCallback<Uri[]> cb,
                                  WebChromeClient.FileChooserParams params) {
        if (state.isDisposed() || nextFileRequest > 0x7fff) {
            completeFile(cb, null);
            return;
        }
        final int request = nextFileRequest;
        nextFileRequest = request == REQ_FILE ? 0x4000 : request + 1;
        ValueCallback<Uri[]> previous = state.file.take();
        state.file.set(cb);
        pendingFileRequest = request;
        completeFile(previous, null);
        // A completion can synchronously dispose us or launch a newer chooser.
        if (state.isDisposed() || !state.file.is(cb)) return;
        try {
            Intent intent = params.createIntent();
            act.startActivityForResult(Intent.createChooser(intent, I18n.s(R.string.p34_module_choose_file)), request);
        } catch (RuntimeException e) {
            if (state.file.is(cb)) {
                pendingFileRequest = -1;
                completeFile(state.file.take(), null);
            }
            if (!state.isDisposed()) host.toast(I18n.s(R.string.p34_module_no_file_picker));
            Logs.d("file-picker", "file picker launch failed", e);
        }
    }

    /** Host forwards unhandled results; only this pending chooser's unique code is accepted. */
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (state.isDisposed() || requestCode != pendingFileRequest || !state.file.isPresent()) return;
        pendingFileRequest = -1;
        ValueCallback<Uri[]> callback = state.file.take();
        Uri[] results = null;
        try {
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
        } catch (RuntimeException e) {
            Logs.d("file-picker", "invalid file picker result", e);
            results = null;
        } finally {
            completeFile(callback, results);
        }
    }

    private static void completeFile(ValueCallback<Uri[]> callback, Uri[] results) {
        if (callback == null) return;
        try {
            callback.onReceiveValue(results);
        } catch (RuntimeException e) {
            Logs.d("file-picker", "file callback failed", e);
        }
    }

    // ---------------------------------------------------------------- 长按

    @Override
    public void onLongPress(BrowserTab tab, WebView.HitTestResult result) {
        if (state.isDisposed()) return;
        final String extra = result.getExtra();
        final int type = result.getType();
        if (extra == null) return;
        final String clean = CleanLink.clean(extra);
        final boolean canClean = !extra.equals(clean);
        final String[] items = LongPressMenu.items(type, canClean);
        final String[] actions = LongPressMenu.actions(type, canClean);
        if (items == null || actions == null) return;
        ListSheet.showActions(act, host.theme(), items, index -> {
            if (state.isDisposed()) return;
            switch (actions[index]) {
                case LongPressMenu.ACT_NEW_TAB:
                    host.openUrlInNewTab(extra);
                    break;
                case LongPressMenu.ACT_VIEW:
                    host.openUrl(extra);
                    break;
                case LongPressMenu.ACT_COPY:
                case LongPressMenu.ACT_COPY_CLEAN:
                    ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm == null) return;
                    String link = LongPressMenu.ACT_COPY_CLEAN.equals(actions[index]) ? clean : extra;
                    cm.setPrimaryClip(ClipData.newPlainText("url", link));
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
        if (state.isDisposed() || tab != host.current()) return;
        host.chrome().onScroll(dy);
        // 滚动期间不做磨砂取样，避免软绘制 WebView 造成掉帧与闪烁
        Backdrop.onScroll();
    }

    @Override
    public void onFullscreen(View view, WebChromeClient.CustomViewCallback callback) {
        if (state.isDisposed() || state.fullscreen.isPresent()) {
            completeFullscreen(callback);
            return;
        }
        state.fullscreen.set(callback);
        try {
            FrameLayout box = overlay();
            box.addView(view, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            box.setVisibility(View.VISIBLE);
        } catch (RuntimeException e) {
            hideFullscreen();
            Logs.d("fullscreen", "cannot show custom view", e);
        }
    }

    @Override
    public void onHideFullscreen() {
        hideFullscreen();
    }

    /** 退出全屏（覆盖层常驻，只在第一次全屏时才建）。 */
    public void hideFullscreen() {
        WebChromeClient.CustomViewCallback cb = state.fullscreen.take();
        try {
            if (fullscreen != null) {
                fullscreen.removeAllViews();
                fullscreen.setVisibility(View.GONE);
            }
        } finally {
            completeFullscreen(cb);
        }
    }

    private static void completeFullscreen(WebChromeClient.CustomViewCallback callback) {
        if (callback == null) return;
        try {
            callback.onCustomViewHidden();
        } catch (RuntimeException e) {
            Logs.d("fullscreen", "custom view completion failed", e);
        }
    }

    /** Main-thread only. Call before destroying tabs/views or other Host dependencies.
     * Accepted external/system downloads continue independently; only their UI feedback is dropped.
     */
    public void dispose() {
        if (!state.dispose()) return;
        ui.removeCallbacksAndMessages(null);
        pendingFileRequest = -1;
        completeFile(state.file.take(), null);
        try {
            hideFullscreen();
        } finally {
            FrameLayout box = fullscreen;
            fullscreen = null;
            if (box != null && box.getParent() instanceof ViewGroup) {
                ((ViewGroup) box.getParent()).removeView(box);
            }
        }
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
        if (state.isDisposed()) return;
        host.openExternal(url);
    }
}
