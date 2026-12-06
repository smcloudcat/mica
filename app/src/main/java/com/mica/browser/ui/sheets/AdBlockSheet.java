package com.mica.browser.ui.sheets;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.data.Prefs;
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
        s.title("广告拦截");
        s.subtitle(AdBlocker.ruleCount() + " 条规则生效");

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
        card1.addView(switchRow(a, t, Icons.SHIELD, "启用广告拦截",
                "拦截广告、统计脚本与常见追踪", Prefs.adblock(a), v -> {
                    Prefs.setAdblock(a, v);
                    a.toast(v ? "广告拦截已开启" : "广告拦截已关闭");
                    rebuild(a, t, s);
                }));

        // ---------------- 本站
        String host = currentHost(a);
        if (host != null) {
            boolean allowed = AdBlocker.isAllowedHost(host);
            LinearLayout card2 = Widgets.card(a, t);
            card2.setLayoutParams(copyOf(clp));
            body.addView(card2);
            card2.addView(switchRow(a, t, Icons.GLOBE, "本站不过滤",
                    allowed ? host + " 已在白名单（广告全部放行）" : "对 " + host + " 放行全部广告",
                    allowed, v -> {
                        AdBlocker.toggleSite(a, host);
                        a.toast(v ? "已对 " + host + " 关闭拦截" : "已恢复对 " + host + " 的拦截");
                        a.reload();
                        rebuild(a, t, s);
                    }));
        }

        // ---------------- 规则
        body.addView(Widgets.sectionTitle(a, t, "规则", null, null));
        LinearLayout card3 = Widgets.card(a, t);
        card3.setLayoutParams(copyOf(clp));
        body.addView(card3);

        AdRules r = AdBlocker.rules();
        card3.addView(infoRow(a, t, Icons.INFO, "规则构成",
                "拦截 " + r.blockCount() + " · 例外 " + r.allowCount()
                        + " · 隐藏 " + r.hideCount()));
        card3.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));

        String extra = AdBlocker.extraRulesInfo(a);
        LinearLayout updateRow = Widgets.row(a, t, Icons.REFRESH, "更新第三方规则",
                extra.isEmpty() ? "未安装，点击拉取 EasyList China" : extra, null, v -> {
                    a.toast("正在下载规则…");
                    AdBlocker.updateRules(a, (ok, count, msg) -> {
                        a.toast(ok ? "规则已更新，共 " + count + " 条" : "更新失败：" + msg);
                        if (ok) {
                            a.reload();
                            rebuild(a, t, s);
                        }
                    });
                });
        card3.addView(updateRow);

        // ---------------- 白名单
        List<String> allow = splitAllow(a);
        body.addView(Widgets.sectionTitle(a, t, "站点白名单",
                allow.isEmpty() ? null : "全部清除", v -> {
                    AdBlocker.clearAllowList(a);
                    a.toast("白名单已清空");
                    a.reload();
                    rebuild(a, t, s);
                }));
        LinearLayout card4 = Widgets.card(a, t);
        card4.setLayoutParams(copyOf(clp));
        body.addView(card4);
        if (allow.isEmpty()) {
            LinearLayout empty = Ui.column(a);
            empty.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 18), Ui.dpi(a, 20), Ui.dpi(a, 18));
            empty.addView(Ui.text(a, "还没有放行的站点", 13f, t.textSecondary));
            empty.addView(Ui.text(a, "在任意页面打开这个面板，开启「本站不过滤」即可加入",
                    11.5f, t.textTertiary));
            card4.addView(empty);
        } else {
            for (int i = 0; i < allow.size(); i++) {
                if (i > 0) card4.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
                final String h = allow.get(i);
                card4.addView(Widgets.row(a, t, Icons.GLOBE, h, "点击移出白名单",
                        removeIcon(a, t), v -> {
                            AdBlocker.toggleSite(a, h);
                            a.toast("已恢复对 " + h + " 的拦截");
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
