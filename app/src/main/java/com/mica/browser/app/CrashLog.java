package com.mica.browser.app;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;

/**
 * 崩溃日志：把未捕获异常落到应用私有目录，供设置页查看与导出。
 *
 * <p>不引第三方崩溃上报 SDK —— 记录只留在本机，用户想给才给。
 * 只能捕获 Java 层未捕获异常；native（含 mihomo 内核）崩溃不在覆盖范围内。</p>
 */
public final class CrashLog {

    private static final String DIR = "crash";
    private static final int KEEP = 5;
    private static volatile boolean installed;

    private CrashLog() {
    }

    /** 安装全局未捕获异常处理器；重复调用无副作用。 */
    public static void install(Context c) {
        if (installed) return;
        installed = true;
        final Context app = c.getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                write(app, thread, error);
            } catch (Throwable e) {
                // 崩溃处理里再抛异常就会丢掉原始堆栈，这里必须兜住；也不能走 Logs（会碰 Looper）
                android.util.Log.e("MicaCrash", "写入崩溃日志失败", e);
            }
            // 交回系统默认处理（弹系统崩溃对话框 / 结束进程）
            if (prev != null) prev.uncaughtException(thread, error);
        });
    }

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), DIR);
        if (!d.exists() && !d.mkdirs()) {
            // 目录建不出来就退到缓存目录，至少别丢
            d = new File(c.getCacheDir(), DIR);
            if (!d.exists()) d.mkdirs();
        }
        return d;
    }

    private static void write(Context c, Thread thread, Throwable error) {
        String ts = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        File f = new File(dir(c), "crash-" + ts + ".txt");

        StringBuilder sb = new StringBuilder();
        sb.append("时间      ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date())).append('\n');
        sb.append("版本      ").append(versionName(c)).append('\n');
        sb.append("机型      ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append("系统      ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("ABI       ").append(Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0
                ? Build.SUPPORTED_ABIS[0] : "?").append('\n');
        sb.append("线程      ").append(thread == null ? "?" : thread.getName()).append('\n');
        sb.append("----------------------------------------\n");

        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        error.printStackTrace(pw);
        pw.flush();
        sb.append(sw);

        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            out.write(sb.toString().getBytes("UTF-8"));
            } catch (Throwable e) {
                // 这里不能再抛：崩溃处理器自身失败会导致进程二次崩溃
                android.util.Log.e("MicaCrash", "写入崩溃日志失败", e);
            }
        prune(c);
    }

    private static String versionName(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName == null ? "?" : pi.versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** 只保留最近 {@link #KEEP} 份，避免长期占用空间。 */
    private static void prune(Context c) {
        File[] fs = list(c);
        if (fs.length <= KEEP) return;
        for (int i = KEEP; i < fs.length; i++) {
            // list 已按时间倒序，后面的更旧
            if (!fs[i].delete()) {
                android.util.Log.w("MicaCrash", "清理旧崩溃日志失败: " + fs[i].getName());
            }
        }
    }

    /**
     * 记录一条「不该静默」的非致命异常：只进 logcat，不落盘。
     * 用于通知失败、网络回调异常这类不影响主流程、但要能查到的场景。
     */
    public static void note(String where, Throwable e) {
        android.util.Log.w("Mica", where, e);
    }

    /** 崩溃日志文件，按修改时间倒序（最新在前）。 */
    public static File[] list(Context c) {        File[] fs = dir(c).listFiles((d, name) -> name.startsWith("crash-") && name.endsWith(".txt"));
        if (fs == null) return new File[0];
        Arrays.sort(fs, Comparator.comparingLong(File::lastModified).reversed());
        return fs;
    }

    /** 最新一份崩溃日志内容；没有则返回空串。 */
    public static String latest(Context c) {
        File[] fs = list(c);
        if (fs.length == 0) return "";
        try {
            byte[] buf = new byte[(int) Math.min(fs[0].length(), 256 * 1024)];
            try (java.io.FileInputStream in = new java.io.FileInputStream(fs[0])) {
                int off = 0;
                while (off < buf.length) {
                    int n = in.read(buf, off, buf.length - off);
                    if (n <= 0) break;
                    off += n;
                }
                return new String(buf, 0, off, "UTF-8");
            }
        } catch (Exception e) {
            return "";
        }
    }

    /** Immutable summary from one directory scan; timestamps are milliseconds since epoch. */
    public static final class Snapshot {
        public final int count;
        public final long latestTime;

        private Snapshot(int count, long latestTime) {
            this.count = count;
            this.latestTime = latestTime;
        }
    }

    /**
     * Reads count and newest modification time together, without sorting or reading contents.
     * A successful empty scan has count/latestTime 0; access failures throw IOException.
     * Like list(), uses the cache fallback when the private log directory cannot be created.
     */
    public static Snapshot snapshot(Context c) throws IOException {
        try {
            File directory = dir(c);
            if (!directory.isDirectory()) {
                throw new IOException("Cannot open crash log directory: " + directory);
            }
            CrashLogScan result = CrashLogScan.scan(directory);
            return new Snapshot(result.count, result.latestTime);
        } catch (SecurityException e) {
            throw new IOException("Cannot access crash log directory", e);
        }
    }

    public static long latestTime(Context c) {
        File[] fs = list(c);
        return fs.length == 0 ? 0 : fs[0].lastModified();
    }

    public static int count(Context c) {
        return list(c).length;
    }

    public static void clear(Context c) {
        for (File f : list(c)) {
            if (!f.delete()) {
                android.util.Log.w("MicaCrash", "删除崩溃日志失败: " + f.getName());
            }
        }
    }
}
