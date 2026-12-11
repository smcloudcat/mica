package com.mica.browser.update;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import com.mica.browser.app.Logs;
import com.mica.browser.app.AppExecutors;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import com.mica.browser.net.Http;
import com.mica.browser.proxy.MihomoCore;

import java.io.File;

/**
 * 精简版 → 完整版的「按需下载」。
 *
 * <p>为什么不下载裸内核：Android 10+ 对 <b>App 可写目录</b> 里的文件禁止 exec
 * （实测 {@code Cannot run program ... error=13, Permission denied}），
 * 而唯一能执行二进制的 {@code nativeLibraryDir} 对 App 只读，
 * 下载好的内核没有合法落点。所以按需下载的对象是 <b>完整版 APK</b>：
 * 同 applicationId、同签名，覆盖安装后内核回到 nativeLibraryDir，
 * 数据与设置全部保留。</p>
 */
public final class FullPack {

    public interface Callback {
        /** 后台线程回调；返回 false 表示取消（这里不接管取消，UI 侧用 {@link #cancel()}）。 */
        void onProgress(long done, long total);

        void onDone(boolean ok, String msg, File apk);
    }

    /** GitHub 直连不通时的下载镜像前缀。 */
    public static final String MIRROR = "https://gh-proxy.com/";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile boolean running;
    private static volatile boolean cancelled;
    private static volatile long progressDone;
    private static volatile long progressTotal;

    private FullPack() {}

    public static boolean none(Context c) {
        return !MihomoCore.bundled(c);
    }

    public static boolean running() {
        return running;
    }

    public static long doneBytes() {
        return progressDone;
    }

    public static long totalBytes() {
        return progressTotal;
    }

    public static void cancel() {
        cancelled = true;
    }

    /** 下载落点：cache/full/。FileProvider 已按此路径授权，见 res/xml/mica_paths.xml。 */
    public static File target(Context c) {
        return new File(new File(c.getCacheDir(), "full"), "mica-full.apk");
    }

    /**
     * 下载完整版安装包。已有同尺寸缓存时直接复用，不重复下载。
     */
    public static void download(final Context ctx, final UpdateChecker.Result r, final Callback cb) {
        if (r == null || r.fullApkUrl == null || r.fullApkUrl.isEmpty()) {
            MAIN.post(() -> cb.onDone(false, I18n.s(R.string.p34_module_full_apk_missing), null));
            return;
        }
        if (running) {
            MAIN.post(() -> cb.onDone(false, I18n.s(R.string.p34_module_download_busy), null));
            return;
        }
        running = true;
        cancelled = false;
        progressDone = 0;
        progressTotal = r.fullApkSize;
        final Context app = ctx.getApplicationContext();
        final File dst = target(app);
        if (r.fullApkSize > 0 && dst.exists() && dst.length() == r.fullApkSize) {
            running = false;
            final File cached = dst;
            MAIN.post(() -> cb.onDone(true, I18n.s(R.string.p34_module_cached_apk), cached));
            return;
        }
        // 大文件下载走 bulk：几十秒起步，进 IO 池会让期间所有网页资源加载排队
        AppExecutors.runBulk(() -> {
            String err = "";
            final long[] lastTick = {0L};
            try {
                Http.Progress p = (done, total) -> {
                    progressDone = done;
                    if (total > 0) progressTotal = total;
                    long now = System.currentTimeMillis();
                    if (now - lastTick[0] > 140) {
                        lastTick[0] = now;
                        MAIN.post(() -> cb.onProgress(progressDone, progressTotal));
                    }
                    return !cancelled;
                };
                try {
                    Http.download(r.fullApkUrl, dst, 8000, p);
                } catch (Http.Cancelled e) {
                    err = I18n.s(R.string.p34_module_cancelled);
                    throw e;
                } catch (Exception e) {
                    if (cancelled) {
                        err = I18n.s(R.string.p34_module_cancelled);
                        throw e;
                    }
                    // 直连失败换镜像再试一次（国内网络下 GitHub 直连经常超时）
                    Http.download(MIRROR + r.fullApkUrl, dst, 8000, p);
                }
            } catch (Http.Cancelled e) {
                err = I18n.s(R.string.p34_module_cancelled);
            } catch (Throwable e) {
                err = msg(e);
            } finally {
                running = false;
                final boolean ok = err.isEmpty();
                final String m = ok ? (I18n.s(R.string.p34_module_downloaded_size, mb(dst.length()))) : err;
                final File out = ok ? dst : null;
                MAIN.post(() -> cb.onDone(ok, m, out));
            }
        });
    }

    // ---------------------------------------------------------------- 安装

    /** 是否已获准安装未知来源应用（Android 8+ 需按包授权）。 */
    public static boolean canInstall(Context c) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                return c.getPackageManager().canRequestPackageInstalls();
            }
            return true;
        } catch (Throwable e) {
            return true;
        }
    }

    /** 跳到「安装未知应用」授权页。 */
    public static void openInstallPermission(Activity a) {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + a.getPackageName()));
            a.startActivity(i);
        } catch (Throwable e) {
            try {
                a.startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS));
            } catch (Throwable e2) {
                Logs.w("fullpack", "打开安装来源安全设置页失败，改用提示文案", e2);
                Toast.makeText(a, I18n.s(R.string.p34_module_allow_install), Toast.LENGTH_LONG).show();
            }
        }
    }

    /** 拉起系统安装器（覆盖安装，签名与 applicationId 一致）。 */
    public static void install(Activity a, File apk) {
        if (apk == null || !apk.exists() || apk.length() <= 0) {
            Toast.makeText(a, I18n.s(R.string.p34_module_apk_missing), Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(a, a.getPackageName() + ".fileprovider", apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
        } catch (Throwable e) {
            Toast.makeText(a, I18n.s(R.string.p34_module_installer_failed, msg(e)), Toast.LENGTH_LONG).show();
        }
    }

    // ---------------------------------------------------------------- 小工具

    public static String mb(long bytes) {
        return String.format(java.util.Locale.CHINA, "%.1f MB", bytes / 1048576f);
    }

    private static String msg(Throwable e) {
        String m = e.getMessage();
        if (m == null || m.trim().isEmpty()) m = e.getClass().getSimpleName();
        return m.length() > 120 ? m.substring(0, 120) : m;
    }
}
