package com.mica.browser.ui.sheets;

import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.data.Prefs;
import com.mica.browser.dns.DnsState;
import com.mica.browser.i18n.I18n;
import com.mica.browser.proxy.ProxyManager;
import com.mica.browser.ui.IconView;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;

/** 主菜单。 */
public final class MenuSheet {

    private MenuSheet() {}

    private static class Item {
        final int icon;
        final String label;
        final Runnable action;
        boolean active;

        Item(int icon, String label, boolean active, Runnable action) {
            this.icon = icon;
            this.label = label;
            this.active = active;
            this.action = action;
        }
    }

    public static void show(MainActivity a, Theme t) {
        Sheet s = new Sheet(a, t);
        s.title(I18n.s(R.string.menu_title));

        LinearLayout grid = Ui.column(a);
        grid.setPadding(Ui.dpi(a, 10), Ui.dpi(a, 4), Ui.dpi(a, 10), Ui.dpi(a, 14));

        java.util.List<Item> items = new java.util.ArrayList<>();
        items.add(new Item(Icons.STAR, I18n.s(R.string.menu_bookmarks), false, a::openBookmarks));
        items.add(new Item(Icons.CLOCK, I18n.s(R.string.menu_history), false, a::openHistory));
        items.add(new Item(Icons.DOWNLOAD, I18n.s(R.string.menu_downloads), false, a::openDownloads));
        items.add(new Item(Icons.SHARE, I18n.s(R.string.menu_share), false, a::shareCurrent));
        items.add(new Item(Icons.SEARCH, I18n.s(R.string.menu_find), false, a::findInPage));
        items.add(new Item(Icons.READ, I18n.s(R.string.menu_reader),
                a.current() != null && a.current().reading, a::toggleRead));
        items.add(new Item(Icons.FONT, I18n.s(R.string.menu_reader_settings), false, a::openRead));
        items.add(new Item(Icons.SHIELD, I18n.s(R.string.menu_site_info), false, a::openCert));
        items.add(new Item(Icons.MASK, I18n.s(R.string.menu_incognito), false, a::reopenAsIncognito));
        items.add(new Item(Icons.DESKTOP, I18n.s(R.string.menu_desktop), Prefs.desktopMode(a), () -> {
            Prefs.setDesktopMode(a, !Prefs.desktopMode(a));
            a.applyWebSettings();
            a.reload();
            a.toast(Prefs.desktopMode(a) ? I18n.s(R.string.toast_desktop_on) : I18n.s(R.string.toast_desktop_off));
        }));
        items.add(new Item(Icons.MOON, I18n.s(R.string.menu_night),
                com.mica.browser.web.NightMode.active(a), a::openNight));
        items.add(new Item(Icons.DNS, I18n.s(R.string.menu_dns), DnsState.running && !"system".equals(DnsState.serverId),
                a::openDns));
        items.add(new Item(Icons.PROXY, I18n.s(R.string.menu_proxy), ProxyManager.active != null, a::openProxy));
        items.add(new Item(Icons.PUZZLE, I18n.s(R.string.menu_plugins), false, a::openPlugins));
        if (Prefs.devMode(a)) {
            items.add(new Item(Icons.CODE, I18n.s(R.string.menu_dev), false, a::openDev));
        }
        items.add(new Item(Icons.SETTINGS, I18n.s(R.string.menu_settings), false, a::openSettings));
        items.add(new Item(Icons.REFRESH, I18n.s(R.string.menu_reload), false, a::reload));

        for (int i = 0; i < items.size(); i += 4) {
            LinearLayout row = Ui.row(a);
            row.setPadding(0, Ui.dpi(a, 4), 0, Ui.dpi(a, 4));
            for (int j = i; j < Math.min(i + 4, items.size()); j++) {
                row.addView(cell(a, t, items.get(j), s), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            grid.addView(row);
        }
        s.body().addView(grid);
        s.show();
    }

    private static View cell(MainActivity a, Theme t, Item item, Sheet s) {
        LinearLayout col = Ui.column(a);
        col.setGravity(Gravity.CENTER);
        col.setPadding(0, Ui.dpi(a, 8), 0, Ui.dpi(a, 6));

        FrameLayout box = new FrameLayout(a);
        int size = Ui.dpi(a, 46);
        GradientDrawable bg;
        if (item.active) {
            bg = Ui.gradient(new int[]{t.accent, t.accent2}, Ui.dpi(a, 15));
        } else {
            bg = Ui.roundStroke(t.dark ? 0x1AFFFFFF : 0x0D000000, Ui.dpi(a, 15),
                    t.dark ? 0x1AFFFFFF : 0x0F000000, Ui.dp(a, 0.7f));
        }
        box.setBackground(bg);
        IconView iv = new IconView(a, item.icon, item.active ? 0xFFFFFFFF : t.textPrimary);
        iv.setLayoutParams(new FrameLayout.LayoutParams(size, size));
        iv.padding(0.26f);
        box.addView(iv);
        col.addView(box, new LinearLayout.LayoutParams(size, size));

        TextView label = Ui.text(a, item.label, 11.5f, item.active ? t.accent : t.textSecondary);
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, Ui.dpi(a, 8), 0, 0);
        col.addView(label);

        col.setOnClickListener(v -> {
            s.dismiss();
            // 弹层切换要"接力"，留太长的空档会看到背景一下再弹回来（闪两次）
            v.postDelayed(item.action, 120);
        });
        GradientDrawable rb = Ui.round(0x00000000, Ui.dpi(a, 18));
        Ui.addRipple(col, rb, t.dark ? 0x22FFFFFF : 0x12000000);
        return col;
    }
}
