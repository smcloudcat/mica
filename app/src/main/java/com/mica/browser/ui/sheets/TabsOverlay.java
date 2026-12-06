package com.mica.browser.ui.sheets;

import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.browser.BrowserTab;
import com.mica.browser.search.SearchEngines;
import com.mica.browser.ui.Backdrop;
import com.mica.browser.ui.FrostPanel;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;

import java.util.List;

/** 全屏标签页切换器。 */
public final class TabsOverlay {

    private static View overlay;
    private static boolean showing;

    private TabsOverlay() {}

    public static boolean isShowing() {
        return showing;
    }

    public static void hide() {
        if (overlay == null) return;
        showing = false;
        View v = overlay;
        overlay = null;
        v.animate().alpha(0f).setDuration(150).withEndAction(() -> {
            ViewGroup p = (ViewGroup) v.getParent();
            if (p != null) p.removeView(v);
        }).start();
    }

    public static void show(MainActivity a, Theme t) {
        if (showing) return;
        showing = true;

        FrostPanel root = new FrostPanel(a);
        root.tint(t.dark ? 0xB410141A : 0xA6E7EAF3, t.dark ? 0xE00A0C11 : 0xC8E4E7F2);
        root.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.setClickable(true);

        LinearLayout col = Ui.column(a);
        root.addView(col, Ui.match());

        int statusTop;
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowInsets insets = a.getWindow().getDecorView().getRootWindowInsets();
            statusTop = insets == null ? 0 : insets.getInsets(
                    android.view.WindowInsets.Type.statusBars()).top;
        } else {
            int id = a.getResources().getIdentifier("status_bar_height", "dimen", "android");
            statusTop = id > 0 ? a.getResources().getDimensionPixelSize(id) : Ui.dpi(a, 24);
        }
        col.setPadding(0, statusTop + Ui.dpi(a, 6), 0, 0);

        // 头部
        LinearLayout head = Ui.row(a);
        head.setPadding(Ui.dpi(a, 22), Ui.dpi(a, 10), Ui.dpi(a, 14), Ui.dpi(a, 8));
        TextView title = Ui.boldText(a, I18n.s(R.string.nav_tabs), 22f, t.textPrimary);
        head.addView(title, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView closeAll = Ui.text(a, I18n.s(R.string.tabs_close_all), 12.5f, t.textSecondary);
        closeAll.setPadding(Ui.dpi(a, 12), Ui.dpi(a, 8), Ui.dpi(a, 12), Ui.dpi(a, 8));
        closeAll.setOnClickListener(v -> {
            a.closeAllTabs();
            hide();
        });
        head.addView(closeAll);
        FrameLayout newBtn = Widgets.glassButton(a, t, Icons.PLUS, 38,
                t.dark ? 0x24FFFFFF : 0x1A000000, v -> {
                    a.newTab(false);
                    hide();
                });
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(Ui.dpi(a, 38), Ui.dpi(a, 38));
        nlp.leftMargin = Ui.dpi(a, 8);
        head.addView(newBtn, nlp);
        col.addView(head);

        ScrollView sc = new ScrollView(a);
        sc.setVerticalScrollBarEnabled(false);
        sc.setClipToPadding(false);
        sc.setPadding(0, Ui.dpi(a, 2), 0, Ui.dpi(a, 30));
        col.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout grid = Ui.column(a);
        // 大屏时限宽居中，避免卡片被拉得过宽
        int gw = Math.min(a.getResources().getDisplayMetrics().widthPixels - Ui.dpi(a, 24), Ui.dpi(a, 1100));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(gw, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        sc.addView(grid, glp);
        grid.setPadding(Ui.dpi(a, 12), 0, Ui.dpi(a, 12), 0);

        List<BrowserTab> tabs = a.tabs();
        // 平板/横屏多列，手机两列
        int cols = 2;
        if (Ui.isWide(a)) cols = Ui.isLandscapeWide(a) ? 4 : 3;
        for (int i = 0; i < tabs.size(); i += cols) {
            LinearLayout row = Ui.row(a);
            row.setGravity(Gravity.TOP);
            int end = Math.min(i + cols, tabs.size());
            for (int j = i; j < end; j++) {
                row.addView(card(a, t, tabs.get(j), j), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            for (int j = end; j < i + cols; j++) {
                row.addView(new View(a), Ui.lp(0, Ui.dpi(a, 1), 1));
            }
            grid.addView(row);
        }

        // 抓帧要在挂视图之前（拿到的才是没被这层盖住的背景）
        Backdrop.capture(a);
        ViewGroup decor = (ViewGroup) a.getWindow().getDecorView();
        decor.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay = root;
        // 全屏面板做 alpha 动画会强制整层离屏合成，这里改成直接显示，
        // 磨砂背景自己会淡入，观感上不缺过渡
        root.setAlpha(1f);
    }

    private static View card(MainActivity a, Theme t, BrowserTab tab, int index) {
        boolean active = index == a.currentIndex();
        LinearLayout card = Ui.column(a);
        GradientDrawable bg = Ui.roundStroke(
                t.dark ? (active ? 0x33FFFFFF : 0x1FFFFFFF) : (active ? 0xFAFFFFFF : 0xEFFFFFFF),
                Ui.dpi(a, 18),
                active ? Ui.alpha(t.accent, 190) : (t.dark ? 0x26FFFFFF : 0x33000000),
                Ui.dp(a, active ? 1.6f : 0.7f));
        card.setBackground(bg);
        card.setElevation(Ui.dp(a, active ? 10 : 5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(a, 92));
        lp.setMargins(Ui.dpi(a, 6), Ui.dpi(a, 6), Ui.dpi(a, 6), Ui.dpi(a, 6));
        card.setLayoutParams(lp);
        card.setPadding(Ui.dpi(a, 13), Ui.dpi(a, 10), Ui.dpi(a, 8), Ui.dpi(a, 10));

        LinearLayout top = Ui.row(a);
        GradientDrawable fb = new GradientDrawable();
        fb.setShape(GradientDrawable.OVAL);
        fb.setColor(tab.isHome ? Ui.alpha(t.accent, 36) : Ui.alpha(t.accent3, 36));
        TextView initial = Ui.boldText(a, tab.isHome ? "M" : letter(tab), 11f,
                tab.isHome ? t.accent : t.accent3);
        initial.setGravity(Gravity.CENTER);
        FrameLayout fav = new FrameLayout(a);
        fav.setBackground(fb);
        fav.addView(initial, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(Ui.dpi(a, 20), Ui.dpi(a, 20));
        flp.rightMargin = Ui.dpi(a, 8);
        top.addView(fav, flp);

        TextView name = Ui.text(a, tab.displayTitle(), 12.5f, t.textPrimary);
        name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(name, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        FrameLayout close = Widgets.iconButton(a, Icons.CLOSE, t.textTertiary, 24, I18n.s(R.string.tabs_close_one), v -> {
            a.closeTab(index);
            hide();
            a.postDelayed(() -> show(a, t), 180);
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(Ui.dpi(a, 24), Ui.dpi(a, 24));
        clp.leftMargin = Ui.dpi(a, 2);
        top.addView(close, clp);
        card.addView(top);

        LinearLayout bottom = Ui.row(a);
        bottom.setPadding(Ui.dpi(a, 28), Ui.dpi(a, 4), 0, 0);
        TextView host = Ui.ellipsize(Ui.text(a,
                tab.isHome ? I18n.s(R.string.tabs_start_page) : SearchEngines.pretty(tab.url), 10.5f, t.textTertiary));
        bottom.addView(host, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (tab.incognito) {
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.leftMargin = Ui.dpi(a, 6);
            bottom.addView(Widgets.chip(a, t, I18n.s(R.string.menu_incognito), t.accent2), mlp);
        }
        card.addView(bottom);

        card.setOnClickListener(v -> {
            a.selectTab(index);
            hide();
        });
        card.setOnLongClickListener(v -> {
            a.closeTab(index);
            hide();
            a.postDelayed(() -> show(a, t), 180);
            return true;
        });
        Ui.rippleKeep(card, t.dark ? 0x22FFFFFF : 0x12000000);
        return card;
    }

    private static String letter(BrowserTab tab) {
        String h = SearchEngines.host(tab.url);
        if (h.isEmpty()) return "?";
        return h.substring(0, 1).toUpperCase();
    }
}
