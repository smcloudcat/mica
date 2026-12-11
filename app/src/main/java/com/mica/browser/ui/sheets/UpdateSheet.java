package com.mica.browser.ui.sheets;

import com.mica.browser.app.Logs;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.ui.IconView;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;
import com.mica.browser.update.UpdateChecker;

/** 检查更新的结果面板：版本概览、更新说明、下载入口。 */
public final class UpdateSheet {

    private UpdateSheet() {}

    public static void show(MainActivity a, Theme t, UpdateChecker.Result r) {
        Sheet s = new Sheet(a, t);
        s.title(I18n.s(r.ok && r.newer ? R.string.p34_update_new_version : R.string.p34_update_title));
        s.subtitle(I18n.s(r.ok ? R.string.p34_update_subtitle_ok : R.string.p34_update_subtitle_failed,
                r.currentVersion, r.lite ? I18n.s(R.string.p34_update_lite_suffix) : "", r.tag));

        LinearLayout body = s.body();
        body.setPadding(0, 0, 0, Ui.dpi(a, 20));

        LinearLayout head = card(a, t);
        head.addView(brandRow(a, t, r));

        if (!r.ok) {
            TextView err = Ui.text(a, r.error == null ? I18n.s(R.string.p34_update_unknown_error) : r.error, 11f, t.textSecondary);
            err.setTypeface(android.graphics.Typeface.MONOSPACE);
            err.setLineSpacing(Ui.dp(a, 2.5f), 1f);
            err.setTextIsSelectable(true);
            err.setPadding(0, Ui.dpi(a, 12), 0, 0);
            head.addView(err);
            LinearLayout ops = Ui.row(a);
            ops.setPadding(0, Ui.dpi(a, 12), 0, 0);
            ops.addView(pill(a, t, I18n.s(R.string.p34_update_retry), 0xFFFFFFFF, t.accent, v -> {
                s.dismiss();
                a.postDelayed(a::checkUpdate, 130);
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            head.addView(ops);
            body.addView(head);
            s.show();
            return;
        }

        TextView versions = Ui.text(a,
                I18n.s(R.string.p34_update_versions, r.currentVersion, r.tag,
                        r.newer ? "" : I18n.s(R.string.p34_update_latest_suffix),
                        shortTime(r.publishedAt), sourceLabel(r.source)), 12f, t.textSecondary);
        versions.setLineSpacing(Ui.dp(a, 3.5f), 1f);
        versions.setPadding(0, Ui.dpi(a, 12), 0, 0);
        head.addView(versions);
        body.addView(head);

        if (!r.newer) {
            LinearLayout tip = card(a, t);
            TextView tv = Ui.text(a, I18n.s(R.string.p34_update_up_to_date_hint), 12f, t.textSecondary);
            tv.setLineSpacing(Ui.dp(a, 3), 1f);
            tip.addView(tv);
            body.addView(tip);
            LinearLayout ops = Ui.row(a);
            ops.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 12), Ui.dpi(a, 16), 0);
            ops.addView(pill(a, t, I18n.s(R.string.p34_update_release_page), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
                s.dismiss();
                a.postDelayed(() -> a.loadUrlInNewTab(UpdateChecker.RELEASE_PAGE), 130);
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (r.lite) {
                LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
                gap.leftMargin = Ui.dpi(a, 8);
                ops.addView(pill(a, t, I18n.s(R.string.p34_update_full_download), 0xFFFFFFFF, t.accent, v -> {
                    s.dismiss();
                    a.postDelayed(a::openLite, 130);
                }), gap);
            }
            body.addView(ops);
            s.show();
            return;
        }

        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_update_notes), I18n.s(R.string.p34_update_copy),
                v -> copy(a, r.notes == null ? "" : r.notes)));
        LinearLayout noteCard = card(a, t);
        TextView notes = Ui.text(a, trimNotes(r.notes), 11f, t.textSecondary);
        notes.setTypeface(android.graphics.Typeface.MONOSPACE);
        notes.setLineSpacing(Ui.dp(a, 2.5f), 1f);
        notes.setTextIsSelectable(true);
        noteCard.addView(notes);
        body.addView(noteCard);

        body.addView(Widgets.sectionTitle(a, t,
                I18n.s(R.string.p34_update_download_file, r.apkName == null ? "" : r.apkName,
                        r.apkSize > 0 ? " · " + mb(r.apkSize) : ""), null, null));

        LinearLayout ops = Ui.row(a);
        ops.setPadding(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), 0);
        ops.addView(pill(a, t, I18n.s(R.string.p34_update_download_apk, UpdateChecker.abiSuffix()),
                0xFFFFFFFF, t.accent, v -> openApk(a, s, r, false)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        gap.leftMargin = Ui.dpi(a, 8);
        ops.addView(pill(a, t, I18n.s(R.string.p34_update_mirror_download), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary,
                v -> openApk(a, s, r, true)), gap);
        body.addView(ops);

        LinearLayout ops2 = Ui.row(a);
        ops2.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 10), Ui.dpi(a, 16), 0);
        ops2.addView(pill(a, t, I18n.s(R.string.p34_update_release_page), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
            s.dismiss();
            a.postDelayed(() -> a.loadUrlInNewTab(r.pageUrl), 130);
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams gap2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        gap2.leftMargin = Ui.dpi(a, 8);
        ops2.addView(pill(a, t, I18n.s(R.string.p34_update_copy_link), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
            copy(a, r.apkUrl == null ? "" : r.apkUrl);
            a.toast(I18n.s(R.string.p34_update_link_copied));
        }), gap2);
        body.addView(ops2);

        String boundary = I18n.s(R.string.update_security_policy_boundary);
        TextView hint = Ui.text(a, I18n.s(r.lite
                ? R.string.p34_update_lite_hint : R.string.p34_update_install_hint) + boundary, 11.5f, t.textTertiary);
        hint.setLineSpacing(Ui.dp(a, 3), 1f);
        hint.setPadding(Ui.dpi(a, 18), Ui.dpi(a, 12), Ui.dpi(a, 18), 0);
        body.addView(hint);

        s.show();
    }

    private static void openApk(MainActivity a, Sheet s, UpdateChecker.Result r, boolean mirror) {
        if (r.apkUrl == null || r.apkUrl.isEmpty()) {
            a.toast(I18n.s(R.string.p34_update_no_apk));
            return;
        }
        s.dismiss();
        final com.mica.browser.update.UpdateTask[] task = {null};
        android.app.AlertDialog pending = new android.app.AlertDialog.Builder(a)
                .setMessage(I18n.s(R.string.update_security_downloading))
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> {
                    if (task[0] != null) task[0].cancel();
                }).create();
        pending.setOnCancelListener(dialog -> { if (task[0] != null) task[0].cancel(); });
        pending.show();
        task[0] = com.mica.browser.update.FullPack.download(a, r, false, mirror,
                new com.mica.browser.update.FullPack.Callback() {
            @Override public void onProgress(long done, long total) {
                if ((a.isFinishing() || a.isDestroyed()) && task[0] != null) task[0].cancel();
            }
            @Override public void onDone(boolean ok, String message, java.io.File apk) {
                pending.dismiss();
                if (a.isFinishing() || a.isDestroyed()) return;
                if (!ok) { a.toast(message); return; }
                new android.app.AlertDialog.Builder(a)
                        .setMessage(message + "\n" + I18n.s(R.string.update_security_install_confirm))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                            if (com.mica.browser.update.FullPack.canInstall(a))
                                com.mica.browser.update.FullPack.install(a, apk);
                            else com.mica.browser.update.FullPack.openInstallPermission(a);
                        }).show();
            }
        });
    }

    // ---------------------------------------------------------------- 小工具

    private static View brandRow(MainActivity a, Theme t, UpdateChecker.Result r) {
        LinearLayout row = Ui.row(a);
        FrameLayout badge = new FrameLayout(a);
        int bs = Ui.dpi(a, 40);
        badge.setBackground(Ui.gradient(
                r.ok && r.newer ? new int[]{t.accent, t.accent2} : new int[]{t.accent3, t.accent},
                bs / 2f));
        IconView icon = new IconView(a, r.ok && r.newer ? Icons.DOWNLOAD : Icons.SHIELD, 0xFFFFFFFF);
        icon.setLayoutParams(new FrameLayout.LayoutParams(bs, bs));
        badge.addView(icon);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(bs, bs);
        blp.rightMargin = Ui.dpi(a, 12);
        row.addView(badge, blp);

        LinearLayout names = Ui.column(a);
        names.addView(Ui.boldText(a,
                r.name == null || r.name.isEmpty() ? I18n.s(R.string.p34_update_brand) : r.name, 15f, t.textPrimary));
        names.addView(Ui.text(a, I18n.s(R.string.p34_update_brand_version, r.tag == null ? "" : r.tag),
                11.5f, t.textTertiary));
        row.addView(names);
        return row;
    }

    private static LinearLayout card(MainActivity a, Theme t) {
        LinearLayout c = Widgets.card(a, t);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dpi(a, 16);
        lp.rightMargin = Ui.dpi(a, 16);
        lp.topMargin = Ui.dpi(a, 4);
        c.setLayoutParams(lp);
        c.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 12), Ui.dpi(a, 16), Ui.dpi(a, 12));
        return c;
    }

    private static TextView pill(MainActivity a, Theme t, String text, int bg, int fg,
                                 View.OnClickListener l) {
        TextView tv = Ui.boldText(a, text, 12.5f, fg);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dpi(a, 14), Ui.dpi(a, 10), Ui.dpi(a, 14), Ui.dpi(a, 10));
        tv.setBackground(Ui.round(bg, Ui.dpi(a, 16)));
        Ui.addRipple(tv, Ui.round(bg, Ui.dpi(a, 16)), 0x22888888);
        tv.setOnClickListener(l);
        return tv;
    }

    private static String sourceLabel(String src) {
        if (src == null) return "";
        if (src.startsWith("https://api.github.com")) return I18n.s(R.string.p34_update_github_direct);
        if (src.contains("kkgithub")) return I18n.s(R.string.p34_update_named_mirror, "kkgithub");
        if (src.contains("gh-proxy")) return I18n.s(R.string.p34_update_named_mirror, "gh-proxy");
        if (src.contains("ghfast")) return I18n.s(R.string.p34_update_named_mirror, "ghfast");
        if (src.contains("ghproxy")) return I18n.s(R.string.p34_update_named_mirror, "ghproxy");
        if (src.contains("llkk")) return I18n.s(R.string.p34_update_named_mirror, "llkk");
        return I18n.s(R.string.p34_update_mirror);
    }

    private static String shortTime(String iso) {
        if (iso == null || iso.length() < 10) return I18n.s(R.string.p34_update_unknown);
        return iso.substring(0, 10);
    }

    private static String mb(long bytes) {
        return String.format(java.util.Locale.CHINA, "%.1f MB", bytes / 1048576f);
    }

    private static String trimNotes(String notes) {
        if (notes == null || notes.trim().isEmpty()) return I18n.s(R.string.p34_update_no_notes);
        String s = notes.replace(String.valueOf((char) 13), "");
        return s.length() > 2400 ? I18n.s(R.string.p34_update_notes_truncated, s.substring(0, 2400)) : s;
    }

    private static void copy(Context c, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("mica", text));
        } catch (Throwable e) {
            Logs.w("ui", "复制到剪贴板失败", e);
        }
    }
}
