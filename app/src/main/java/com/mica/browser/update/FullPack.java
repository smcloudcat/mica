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
        /** Main-thread progress callback; cancel the returned task to abort the operation. */
        void onProgress(long done, long total);

        void onDone(boolean ok, String msg, File apk);
    }

    /** GitHub 直连不通时的下载镜像前缀。 */
    public static final String MIRROR = "https://gh-proxy.com/";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile UpdateTask active;
    private static volatile UpdateTask latest;
    private static volatile long progressDone;
    private static volatile long progressTotal;
    private static volatile String verifiedSha256;
    private static volatile long verifiedSize;

    private FullPack() {}

    public static boolean none(Context c) {
        return !MihomoCore.bundled(c);
    }

    public static boolean running() {
        return active != null;
    }

    public static long doneBytes() {
        return progressDone;
    }

    public static long totalBytes() {
        return progressTotal;
    }

    public static void cancel() {
        UpdateTask task = active;
        if (task != null) task.cancel();
    }

    /** 下载落点：cache/full/。FileProvider 已按此路径授权，见 res/xml/mica_paths.xml。 */
    public static File target(Context c) {
        return new File(new File(c.getCacheDir(), "full"), "mica-full.apk");
    }

    /** Download full asset through the same verifier used for ordinary updates. */
    public static UpdateTask download(final Context ctx, final UpdateChecker.Result r, final Callback cb) {
        return download(ctx, r, true, false, cb);
    }

    public static synchronized UpdateTask download(final Context ctx, final UpdateChecker.Result r,
            final boolean full, final boolean mirror, final Callback cb) {
        final String url = r == null ? null : (full ? r.fullApkUrl : r.apkUrl);
        final long size = r == null ? 0 : (full ? r.fullApkSize : r.apkSize);
        final String digest = r == null ? null : (full ? r.fullApkSha256 : r.apkSha256);
        if (url == null || url.isEmpty()) {
            MAIN.post(() -> cb.onDone(false, I18n.s(R.string.p34_module_full_apk_missing), null));
            return null;
        }
        if (active != null) {
            MAIN.post(() -> cb.onDone(false, I18n.s(R.string.p34_module_download_busy), null));
            return null;
        }
        final UpdateTask task = new UpdateTask(5 * 60 * 1000L);
        active = latest = task;
        progressDone = 0;
        verifiedSha256 = null;
        verifiedSize = 0;
        progressTotal = size;
        final Context app = ctx.getApplicationContext();
        final File dst = target(app);
        // 大文件下载走 bulk：几十秒起步，进 IO 池会让期间所有网页资源加载排队
        AppExecutors.runBulk(() -> {
            String err = "";
            final long[] lastTick = {0L};
            try {
                task.check();
                UpdatePolicy.requireHttps(url);
                if (dst.isFile()) {
                    try {
                        ApkVerifier.verify(app, dst, size, digest);
                        // Capture a content hash even when release metadata has no digest.
                        task.check();
                        verifiedSha256 = ApkVerifier.hash(dst);
                        task.check();
                        verifiedSize = dst.length();
                        return;
                    } catch (Exception invalidCache) {
                        task.check();
                        if (!dst.delete()) throw new SecurityException("Cannot remove invalid update cache");
                    }
                }
                UpdateTransport.Progress p = (done, total) -> {
                    progressDone = done;
                    if (total > 0) progressTotal = total;
                    long now = System.currentTimeMillis();
                    if (now - lastTick[0] > 140) {
                        lastTick[0] = now;
                        final long tickDone = done, tickTotal = progressTotal;
                        MAIN.post(() -> {
                            if (latest == task && !task.isStopped()) cb.onProgress(tickDone, tickTotal);
                        });
                    }
                    return !task.isStopped();
                };
                try {
                    UpdateTransport.download(mirror ? MIRROR + url : url, dst, p, task);
                } catch (Exception e) {
                    task.check();
                    // Direct and mirror attempts share the same operation deadline.
                    if (mirror) throw e;
                    UpdateTransport.download(MIRROR + url, dst, p, task);
                }
                task.check();
                ApkVerifier.verify(app, dst, size, digest);
                task.check();
                String hash = ApkVerifier.hash(dst);
                task.check();
                verifiedSha256 = hash;
                verifiedSize = dst.length();
            } catch (Throwable e) {
                err = msg(e);
            } finally {
                if (task.isCancelled()) err = I18n.s(R.string.p34_module_cancelled);
                if (!task.isCancelled() && task.isStopped()) err = I18n.s(R.string.update_network_deadline);
                if (!err.isEmpty()) { verifiedSha256 = null; verifiedSize = 0; }
                task.finish();
                final boolean ok = err.isEmpty();
                final String boundary = I18n.s(digest == null
                        ? R.string.update_security_signer_boundary : R.string.update_security_digest_boundary);
                final String m = ok ? (I18n.s(R.string.p34_module_downloaded_size, mb(dst.length())) + boundary) : err;
                final File out = ok ? dst : null;
                synchronized (FullPack.class) { if (active == task) active = null; }
                MAIN.post(() -> { if (latest == task) cb.onDone(ok && !task.isCancelled(),
                        task.isCancelled() ? I18n.s(R.string.p34_module_cancelled) : m,
                        task.isCancelled() ? null : out); });
            }
        });
        return task;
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
        if (a.isFinishing() || a.isDestroyed()) return;
        if (apk == null || !apk.exists() || apk.length() <= 0) {
            Toast.makeText(a, I18n.s(R.string.p34_module_apk_missing), Toast.LENGTH_SHORT).show();
            return;
        }
        final String expectedHash = verifiedSha256;
        final long expectedSize = verifiedSize;
        AppExecutors.runBulk(() -> {
            try {
                if (!apk.getCanonicalFile().equals(target(a).getCanonicalFile()) || expectedHash == null)
                    throw new SecurityException("APK was not verified by updater; download it again");
                ApkVerifier.verify(a, apk, expectedSize, expectedHash);
                MAIN.post(() -> launchInstaller(a, apk));
            } catch (Exception e) {
                MAIN.post(() -> {
                    if (!a.isFinishing() && !a.isDestroyed())
                        Toast.makeText(a, msg(e), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private static void launchInstaller(Activity a, File apk) {
        if (a.isFinishing() || a.isDestroyed()) return;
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
