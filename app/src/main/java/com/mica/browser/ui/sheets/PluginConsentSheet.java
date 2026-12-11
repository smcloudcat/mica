package com.mica.browser.ui.sheets;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.plugin.Plugin;
import com.mica.browser.plugin.PluginPermissions;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;

import java.util.Set;

/**
 * 安装前的权限确认。
 *
 * <p>插件是直接在网页上下文里跑的脚本，能读写页面 DOM、能往页面里塞任意 JS ——
 * Android 上没有 Chrome 扩展那种隔离世界，所以「装之前让用户看清它能干什么」
 * 是这套模型里唯一真正有效的把关点。</p>
 */
public final class PluginConsentSheet {

    private PluginConsentSheet() {}

    public static void show(MainActivity a, Theme t, Plugin p, Runnable onInstall, Runnable onCancel) {
        Sheet s = new Sheet(a, t);
        final boolean[] decided = { false };
        s.onDismiss(() -> {
            if (decided[0]) return;
            decided[0] = true;
            if (onCancel != null) onCancel.run();
        });
        s.title(I18n.s(R.string.p34_consent_title));
        s.maxHeightRatio(0.85f);
        LinearLayout body = s.body();
        body.setPadding(Ui.dpi(a, 22), Ui.dpi(a, 4), Ui.dpi(a, 22), Ui.dpi(a, 18));

        LinearLayout head = Ui.column(a);
        head.addView(Ui.boldText(a, p.displayName(), 16f, t.textPrimary));
        String sub = "v" + p.manifest.version + " · " + p.sourceLabel()
                + (p.displayAuthor() == null || p.displayAuthor().isEmpty()
                ? "" : " · " + p.displayAuthor());
        TextView subTv = Ui.text(a, sub, 11.5f, t.textTertiary);
        subTv.setPadding(0, Ui.dpi(a, 4), 0, 0);
        head.addView(subTv);
        if (p.displayDescription() != null && !p.displayDescription().isEmpty()) {
            TextView desc = Ui.text(a, p.displayDescription(), 12.5f, t.textSecondary);
            desc.setLineSpacing(Ui.dp(a, 3), 1f);
            desc.setPadding(0, Ui.dpi(a, 10), 0, 0);
            head.addView(desc);
        }
        body.addView(head);

        // ---------------- 权限
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_consent_permissions), null, null));
        LinearLayout card = Widgets.card(a, t);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = Ui.dpi(a, 16);
        clp.rightMargin = Ui.dpi(a, 16);
        card.setLayoutParams(clp);
        body.addView(card);

        Set<String> perms = p.manifest.effectivePermissions();
        boolean first = true;
        if (perms.isEmpty()) {
            LinearLayout row = Ui.column(a);
            row.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 14), Ui.dpi(a, 16), Ui.dpi(a, 14));
            row.addView(Ui.text(a, I18n.s(R.string.p34_consent_no_permissions), 13f, t.textPrimary));
            card.addView(row);
            first = false;
        } else {
            for (String perm : PluginPermissions.ALL) {
                if (!perms.contains(perm)) continue;
                if (!first) card.addView(Ui.divider(a, t.divider, Ui.dpi(a, 16)));
                first = false;
                LinearLayout row = Ui.column(a);
                row.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 12), Ui.dpi(a, 16), Ui.dpi(a, 12));
                row.addView(Ui.text(a, "· " + PluginPermissions.label(perm), 13f, t.textPrimary));
                TextView d = Ui.text(a, PluginPermissions.detail(perm), 11.5f, t.textTertiary);
                d.setPadding(0, Ui.dpi(a, 3), 0, 0);
                d.setLineSpacing(Ui.dp(a, 2), 1f);
                row.addView(d);
                card.addView(row);
            }
        }

        TextView note = Ui.text(a,
                I18n.s(R.string.p34_consent_safety_note,
                        PluginPermissions.declarationNote(p.manifest.permissionsDeclared())),
                11f, t.textTertiary);
        note.setLineSpacing(Ui.dp(a, 3), 1f);
        note.setPadding(0, Ui.dpi(a, 12), 0, 0);
        body.addView(note);

        // ---------------- 操作
        LinearLayout actions = Ui.row(a);
        actions.setPadding(0, Ui.dpi(a, 18), 0, 0);
        TextView cancel = pill(a, t, I18n.s(R.string.p34_consent_cancel), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary);
        cancel.setOnClickListener(v -> s.dismiss());
        actions.addView(cancel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView ok = pill(a, t, I18n.s(R.string.p34_consent_install_enable), t.accent, 0xFFFFFFFF);
        ok.setOnClickListener(v -> {
            if (decided[0]) return;
            decided[0] = true;
            s.dismiss();
            if (onInstall != null) onInstall.run();
        });
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        olp.leftMargin = Ui.dpi(a, 10);
        actions.addView(ok, olp);
        body.addView(actions);

        s.show();
    }

    private static TextView pill(MainActivity a, Theme t, String text, int bg, int fg) {
        TextView tv = Ui.boldText(a, text, 13f, fg);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 11), Ui.dpi(a, 16), Ui.dpi(a, 11));
        tv.setBackground(Ui.round(bg, Ui.dpi(a, 18)));
        return tv;
    }
}
