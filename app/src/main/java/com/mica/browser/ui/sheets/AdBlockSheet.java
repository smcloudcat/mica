package com.mica.browser.ui.sheets;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.data.Prefs;
import com.mica.browser.i18n.I18n;
import com.mica.browser.ui.IconView;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;
import com.mica.browser.web.AdBlocker;
import com.mica.browser.web.AdRules;

import java.util.ArrayList;
import java.util.List;

/** 广告拦截面板：总开关、本站白名单、规则更新、规则统计。 */
public final class AdBlockSheet {

    private AdBlockSheet() {}

    public static void show(MainActivity a, Theme t) {
        Sheet s = new Sheet(a, t);
        s.title(I18n.s(R.string.adblock_title));
        s.subtitle(I18n.s(R.string.adblock_sub_count, AdBlocker.ruleCount()));

        LinearLayout body = s.body();
        body.setPadding(0, 0, 0, Ui.dpi(a, 20));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = Ui.dpi(a, 16);
        clp.rightMargin = Ui.dpi(a, 16);

        // ---------------- 总开关
        LinearLayout card1 = Widgets.card(a, t);
        card1.setLayoutParams(copyOf(clp));
        body.addView(card1);
        card1.addView(switchRow(a, t, Icons.SHIELD, I18n.s(R.string.adblock_enable),
                I18n.s(R.string.adblock_enable_sub), Prefs.adblock(a), v -> {
                    Prefs.setAdblock(a, v);
                    a.toast(v ? I18n.s(R.string.adblock_toast_on) : I18n.s(R.string.adblock_toast_off));
                    rebuild(a, t, s);
                }));

        // ---------------- 本站
        String host = currentHost(a);
        if (host != null) {
            boolean allowed = AdBlocker.isAllowedHost(host);
            LinearLayout card2 = Widgets.card(a, t);
            card2.setLayoutParams(copyOf(clp));
            body.addView(card2);
            card2.addView(switchRow(a, t, Icons.GLOBE, I18n.s(R.string.adblock_site),
                    allowed ? I18n.s(R.string.adblock_site_allowed, host)
                            : I18n.s(R.string.adblock_site_allow, host),
                    allowed, v -> {
                        AdBlocker.toggleSite(a, host);
                        a.toast(v ? I18n.s(R.string.adblock_site_toast_off, host)
                                : I18n.s(R.string.adblock_site_toast_on, host));
                        a.reload();
                        rebuild(a, t, s);
                    }));
        }

        // ---------------- 规则
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.adblock_rules), null, null));
        LinearLayout card3 = Widgets.card(a, t);
        card3.setLayoutParams(copyOf(clp));
        body.addView(card3);

        AdRules r = AdBlocker.rules();
        card3.addView(infoRow(a, t, Icons.INFO, I18n.s(R.string.adblock_rules_title),
                I18n.s(R.string.adblock_rules_counts,
                        r.blockCount(), r.allowCount(), r.hideCount())));
        card3.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));

        String extra = AdBlocker.extraRulesInfo(a);
        LinearLayout updateRow = Widgets.row(a, t, Icons.REFRESH, I18n.s(R.string.adblock_update),
                extra.isEmpty() ? I18n.s(R.string.adblock_update_none) : extra, null, v -> {
                    a.toast(I18n.s(R.string.adblock_updating));
                    AdBlocker.updateRules(a, (ok, count, msg) -> {
                        a.toast(ok ? I18n.s(R.string.adblock_update_ok, count)
                                : I18n.s(R.string.adblock_update_fail, msg));
                        if (ok) {
                            a.reload();
                            rebuild(a, t, s);
                        }
                    });
                });
        card3.addView(updateRow);

        // ---------------- 白名单
        List<String> allow = splitAllow(a);
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.adblock_allow),
                allow.isEmpty() ? null : I18n.s(R.string.adblock_clear), v -> {
                    AdBlocker.clearAllowList(a);
                    a.toast(I18n.s(R.string.adblock_cleared));
                    a.reload();
                    rebuild(a, t, s);
                }));
        LinearLayout card4 = Widgets.card(a, t);
        card4.setLayoutParams(copyOf(clp));
        body.addView(card4);
        if (allow.isEmpty()) {
            LinearLayout empty = Ui.column(a);
            empty.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 18), Ui.dpi(a, 20), Ui.dpi(a, 18));
            empty.addView(Ui.text(a, I18n.s(R.string.adblock_empty_title), 13f, t.textSecondary));
            empty.addView(Ui.text(a, I18n.s(R.string.adblock_empty_sub),
                    11.5f, t.textTertiary));
            card4.addView(empty);
        } else {
            for (int i = 0; i < allow.size(); i++) {
                if (i > 0) card4.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
                final String h = allow.get(i);
                card4.addView(Widgets.row(a, t, Icons.GLOBE, h, I18n.s(R.string.adblock_remove),
                        removeIcon(a, t), v -> {
                            AdBlocker.toggleSite(a, h);
                            a.toast(I18n.s(R.string.adblock_site_toast_on, h));
                            a.reload();
                            rebuild(a, t, s);
                        }));
            }
        }

        s.show();
    }

    // ---------------------------------------------------------------- 辅助

    private static String currentHost(MainActivity a) {
        com.mica.browser.browser.BrowserTab tab = a.current();
        if (tab == null || tab.isHome || tab.url == null) return null;
        return AdRules.hostOf(tab.url);
    }

    private static List<String> splitAllow(MainActivity a) {
        List<String> out = new ArrayList<>();
        for (String raw : AdBlocker.allowList(a).split("\n")) {
            String d = raw.trim();
            if (!d.isEmpty()) out.add(d);
        }
        return out;
    }

    private static LinearLayout infoRow(MainActivity a, Theme t, int icon, String title, String sub) {
        LinearLayout row = Widgets.row(a, t, icon, title, sub, null, null);
        row.setClickable(false);
        return row;
    }

    private static View removeIcon(MainActivity a, Theme t) {
        FrameLayout wrap = new FrameLayout(a);
        int s = Ui.dpi(a, 28);
        wrap.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        IconView iv = new IconView(a, Icons.CLOSE, t.textTertiary);
        iv.setLayoutParams(new FrameLayout.LayoutParams(s, s));
        wrap.addView(iv);
        return wrap;
    }

    private static View switchRow(MainActivity a, Theme t, int icon, String title, String sub,
                                  boolean value, BoolConsumer onChange) {
        Widgets.Toggle tg = new Widgets.Toggle(a)
                .colors(t.accent, t.dark ? 0x33FFFFFF : 0x22000000, 0xFFFFFFFF)
                .checked(value)
                .label(title);
        tg.setOnClickListener(v -> {
            tg.set(!tg.isChecked());
            onChange.accept(tg.isChecked());
        });
        LinearLayout row = Widgets.row(a, t, icon, title, sub, tg, null);
        row.setOnClickListener(v -> {
            tg.set(!tg.isChecked());
            onChange.accept(tg.isChecked());
        });
        Ui.addRipple(row, Ui.round(0x00000000, Ui.dpi(a, 14)),
                t.dark ? 0x18FFFFFF : 0x0D000000);
        return row;
    }

    private static void rebuild(MainActivity a, Theme t, Sheet old) {
        old.dismiss();
        a.postDelayed(() -> show(a, t), 130);
    }

    private static LinearLayout.LayoutParams copyOf(LinearLayout.LayoutParams src) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(src.width, src.height);
        p.leftMargin = src.leftMargin;
        p.rightMargin = src.rightMargin;
        return p;
    }

    interface BoolConsumer {
        void accept(boolean v);
    }
}
