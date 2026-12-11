package com.mica.browser.update;

import com.mica.browser.i18n.I18n;
import com.mica.browser.app.Logs;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.app.AppExecutors;
import com.mica.browser.data.Prefs;

/**
 * 自动检查更新：冷启动后延迟查一次，24 小时内不重复，发现新版发通知。
 *
 * <p>设计上刻意「安静」：失败不提示、无新版不打扰、用户点过「跳过此版本」就闭嘴。
 * 手动检查仍在设置页和菜单里，走 {@link UpdateChecker} 原流程。
 */
public final class UpdateScheduler {

    /** 两次自动检查的最小间隔。 */
    private static final long INTERVAL_MS = 24L * 60 * 60 * 1000;
    /** 冷启动后的延迟：等首页绘制、标签恢复都做完再去占网络。 */
    private static final long FIRST_DELAY_MS = 9_000;

    private static final String CHANNEL = "mica-update";
    private static final int NOTIFY_ID = 0x4d31;

    private UpdateScheduler() {}

    /** 由 Application.onCreate 调用。 */
    public static void onCreate(Context context) {
        final Context app = context.getApplicationContext();
        if (!Prefs.autoUpdate(app)) return;
        long last = Prefs.updateLastCheck(app);
        long now = System.currentTimeMillis();
        // 上次检查在未来（用户改过系统时间）也要能恢复，按未检查处理
        if (last > 0 && last <= now && now - last < INTERVAL_MS) return;
        AppExecutors.mainDelayed(() -> run(app), FIRST_DELAY_MS);
    }

    /** 真正发起一次自动检查。 */
    public static void run(Context context) {
        final Context app = context.getApplicationContext();
        if (!Prefs.autoUpdate(app)) return;
        Prefs.setUpdateLastCheck(app, System.currentTimeMillis());
        android.util.Log.i("MicaUpdate", "自动检查更新开始");
        UpdateChecker.check(app, r -> {
            if (r == null) return;
            android.util.Log.i("MicaUpdate", "ok=" + r.ok + " latest=" + r.tag
                    + " current=" + r.currentVersion + " newer=" + r.newer);
            if (!r.ok || !r.newer) return;
            String skip = Prefs.updateSkipTag(app);
            if (skip != null && skip.equals(r.tag)) return;
            notifyUpdate(app, r);
        });
    }

    /** 设置页手动触发（会重置计时，避免刚查完又自动查）。 */
    public static void checkNow(Context context) {
        Prefs.setUpdateLastCheck(context, System.currentTimeMillis());
        run(context);
    }

    public static void markChecked(Context context) {
        Prefs.setUpdateLastCheck(context, System.currentTimeMillis());
    }

    // ---------------------------------------------------------------- 通知

    private static void notifyUpdate(Context c, UpdateChecker.Result r) {
        try {
            NotificationManager nm =
                    (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL, I18n.s(R.string.p34_module_update_channel), NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription(I18n.s(R.string.p34_module_update_channel_desc));
                ch.setShowBadge(true);
                nm.createNotificationChannel(ch);
            }
            // 用户在系统里关掉了通知，就别白费力气
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                    && !nm.areNotificationsEnabled()) return;

            Intent i = new Intent(c, MainActivity.class);
            i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            // 让 Activity 直接弹「检查更新」面板，而不是把用户丢到首页
            i.putExtra("open_update", true);
            i.putExtra("update_tag", r.tag);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pi = PendingIntent.getActivity(c, NOTIFY_ID, i, flags);

            String title = I18n.s(R.string.p34_module_new_version, r.tag == null ? "" : r.tag);
            String text = I18n.s(R.string.p34_module_update_notification, r.currentVersion)
                    + (r.apkSize > 0 ? I18n.s(R.string.p34_module_approx_size, mb(r.apkSize)) : "");

            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(c, CHANNEL)
                    : new Notification.Builder(c);
            b.setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(
                            r.notes == null || r.notes.isEmpty() ? text : brief(r.notes)))
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .setWhen(System.currentTimeMillis());
            nm.notify(NOTIFY_ID, b.build());
        } catch (Throwable e) {
            // 通知失败不能影响主流程（有的 ROM 会拦通知权限）
            com.mica.browser.app.CrashLog.note("UpdateScheduler.notify", e);
        }
    }

    public static void cancel(Context c) {
        try {
            NotificationManager nm =
                    (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIFY_ID);
        } catch (Throwable e) {
            Logs.d("update", "取消更新通知失败", e);
        }
    }

    private static String mb(long bytes) {
        return String.format(java.util.Locale.CHINA, "%.0f MB", bytes / 1048576.0);
    }

    private static String brief(String s) {
        String t = s.replace("\r", "").trim();
        return t.length() > 220 ? t.substring(0, 220) + "…" : t;
    }
}
