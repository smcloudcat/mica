package com.mica.browser.ui.sheets;

import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.browser.BrowserTab;
import com.mica.browser.plugin.Plugin;
import com.mica.browser.plugin.PluginEngine;
import com.mica.browser.plugin.PluginStore;
import com.mica.browser.ui.IconView;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;

import java.util.List;

/** 插件面板：安装 / 启停 / 删除。 */
public final class PluginsSheet {

    private PluginsSheet() {}

    public static void show(MainActivity a, Theme t) {
        Sheet s = new Sheet(a, t);
        s.title("插件");
        s.maxHeightRatio(0.9f);
        s.subtitle("插件包（manifest.json + JS/CSS）和油猴脚本（.user.js）都会随页面自动注入，效果类似电脑浏览器的扩展");

        LinearLayout body = s.body();
        body.setPadding(0, 0, 0, Ui.dpi(a, 22));

        List<Plugin> plugins = PluginStore.list(a);
        String pageUrl = "";
        BrowserTab tab = a.currentTab();
        if (tab != null && !tab.isHome && tab.url != null) pageUrl = tab.url;
        int hit = PluginEngine.activeCount(a, pageUrl);

        // 状态卡
        LinearLayout status = Ui.column(a);
        status.setBackground(Ui.gradient(new int[]{
                Ui.blend(t.accent, 0xFF000000, 0.15f), t.accent2}, Ui.dpi(a, 22)));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(Ui.dpi(a, 16), Ui.dpi(a, 6), Ui.dpi(a, 16), Ui.dpi(a, 6));
        status.setLayoutParams(slp);
        status.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 16), Ui.dpi(a, 20), Ui.dpi(a, 16));

        LinearLayout head = Ui.row(a);
        IconView ic = new IconView(a, Icons.PUZZLE, 0xFFFFFFFF);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dpi(a, 26), Ui.dpi(a, 26));
        ilp.rightMargin = Ui.dpi(a, 12);
        head.addView(ic, ilp);
        LinearLayout col = Ui.column(a);
        col.addView(Ui.boldText(a, "已安装 " + plugins.size() + " 个插件", 16f, 0xFFFFFFFF));
        String sub = pageUrl.isEmpty()
                ? "打开网页后插件会自动生效"
                : ("当前页面命中 " + hit + " 个 · " + shortUrl(pageUrl));
        col.addView(Ui.ellipsize(Ui.text(a, sub, 11.5f, 0xCCFFFFFF)));
        head.addView(col, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        status.addView(head);

        LinearLayout actions = Ui.row(a);
        actions.setPadding(0, Ui.dpi(a, 14), 0, 0);
        actions.addView(pill(a, t, "＋ 安装插件 / 油猴脚本", 0xFFFFFFFF, t.accent, v -> {
            s.dismiss();
            a.postDelayed(a::installPluginPackage, 160);
        }));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gap.leftMargin = Ui.dpi(a, 10);
        actions.addView(pill(a, t, "重载当前页", 0x33FFFFFF, 0xFFFFFFFF, v -> {
            s.dismiss();
            a.postDelayed(() -> {
                a.reload();
                a.toast("已重新加载，插件将重新注入");
            }, 160);
        }), gap);
        status.addView(actions);
        body.addView(status);

        // 列表
        body.addView(Widgets.sectionTitle(a, t, "已安装", null, null));
        if (plugins.isEmpty()) {
            LinearLayout empty = Widgets.card(a, t);
            margin(empty, 16, 0, 16, 0);
            empty.setPadding(Ui.dpi(a, 18), Ui.dpi(a, 16), Ui.dpi(a, 18), Ui.dpi(a, 16));
            empty.addView(Ui.text(a, "还没有插件。点上面的「安装插件 / 油猴脚本」选一个 .zip"
                    + "（manifest.json + main.js），或者直接选 .user.js 油猴脚本。", 12.5f, t.textSecondary));
            body.addView(empty);
        } else {
            LinearLayout card = Widgets.card(a, t);
            margin(card, 16, 0, 16, 0);
            body.addView(card);
            for (int i = 0; i < plugins.size(); i++) {
                final Plugin p = plugins.get(i);
                card.addView(pluginRow(a, t, s, p, plugins));
                if (i < plugins.size() - 1) card.addView(Ui.divider(a, t.divider, Ui.dpi(a, 16)));
            }
        }

        // 写法说明
        body.addView(Widgets.sectionTitle(a, t, "插件怎么写", null, null));
        LinearLayout doc = Widgets.card(a, t);
        margin(doc, 16, 0, 16, 0);
        doc.setPadding(Ui.dpi(a, 18), Ui.dpi(a, 14), Ui.dpi(a, 18), Ui.dpi(a, 14));
        String code = "manifest.json\n"
                + "{\n"
                + "  \"id\": \"my-plugin\",\n"
                + "  \"name\": \"我的插件\",\n"
                + "  \"version\": \"1.0\",\n"
                + "  \"matches\": [\"*://*/*\"],\n"
                + "  \"run_at\": \"end\",\n"
                + "  \"js\": \"main.js\",\n"
                + "  \"css\": \"style.css\",\n"
                + "  \"permissions\": [\"store\"]\n"
                + "}";
        TextView tv = Ui.text(a, code, 11f, t.textSecondary);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setLineSpacing(Ui.dp(a, 2.5f), 1f);
        tv.setTextIsSelectable(true);
        doc.addView(tv);
        TextView tip = Ui.text(a, "脚本里可以调用 Mica：\n"
                + "Mica.log(level, msg) · Mica.toast(msg) · Mica.url() · Mica.title()\n"
                + "Mica.store(key, value) / Mica.load(key) 存插件自己的配置\n\n"
                + "permissions 可选 store / toast / log。没写时只给 log + toast；"
                + "store 存的是按插件隔离的本机配置，必须声明才会生效。"
                + "插件之间读不到彼此的数据，网页脚本也调不了这些接口。",
                11f, t.textTertiary);
        tip.setPadding(0, Ui.dpi(a, 10), 0, 0);
        tip.setLineSpacing(Ui.dp(a, 3), 1f);
        doc.addView(tip);
        body.addView(doc);

        s.show();
    }

    private static View pluginRow(MainActivity a, Theme t, Sheet s, Plugin p, List<Plugin> all) {
        Widgets.Toggle tg = new Widgets.Toggle(a)
                .colors(t.accent, t.dark ? 0x33FFFFFF : 0x22000000, 0xFFFFFFFF)
                .checked(p.enabled)
                .label((p.enabled ? "停用 " : "启用 ") + p.manifest.name);

        // 不用 Widgets.row：它的副标题是单行省略，权限那一行会被截掉，
        // 而「这个插件能干什么」正是这个面板最该说清楚的东西
        LinearLayout row = Ui.row(a);
        row.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 12), Ui.dpi(a, 16), Ui.dpi(a, 12));

        FrameLayout iconWrap = new FrameLayout(a);
        int isz = Ui.dpi(a, 34);
        iconWrap.setBackground(Ui.round(Ui.alpha(t.textPrimary, t.dark ? 14 : 10), Ui.dpi(a, 11)));
        IconView iv = new IconView(a, Icons.PUZZLE, t.textSecondary);
        iv.setLayoutParams(new FrameLayout.LayoutParams(isz, isz));
        iconWrap.addView(iv);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(isz, isz);
        ilp.rightMargin = Ui.dpi(a, 14);
        row.addView(iconWrap, ilp);

        LinearLayout col = Ui.column(a);
        col.addView(Ui.ellipsize(Ui.text(a, p.manifest.name, 15f, t.textPrimary)));
        TextView meta = Ui.ellipsize(Ui.text(a, p.subtitle(), 11.5f, t.textTertiary));
        meta.setPadding(0, Ui.dpi(a, 2), 0, 0);
        col.addView(meta);

        TextView perm = Ui.text(a, "权限：" + p.permissionSummary()
                + (p.manifest.permissionsDeclared() ? "" : "（清单未声明）"),
                11.5f, t.textSecondary);
        perm.setPadding(0, Ui.dpi(a, 3), 0, 0);
        perm.setLineSpacing(Ui.dp(a, 1.5f), 1f);
        col.addView(perm);

        if (p.manifest.description != null && !p.manifest.description.isEmpty()) {
            TextView desc = Ui.text(a, p.manifest.description, 11.5f, t.textTertiary);
            desc.setPadding(0, Ui.dpi(a, 4), 0, 0);
            desc.setMaxLines(2);
            desc.setEllipsize(android.text.TextUtils.TruncateAt.END);
            desc.setLineSpacing(Ui.dp(a, 2), 1f);
            col.addView(desc);
        }
        row.addView(col, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(tg, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        row.setOnClickListener(v -> {
            boolean next = !tg.isChecked();
            tg.set(next);
            p.enabled = next;
            PluginStore.setEnabled(a, p.id(), next);
            PluginEngine.clearCache();
            a.toast(next ? "已启用 " + p.manifest.name : "已停用 " + p.manifest.name);
            if (next) a.reload();
        });
        row.setOnLongClickListener(v -> {
            confirmDelete(a, t, s, p);
            return true;
        });
        Ui.addRipple(row, Ui.round(0x00000000, Ui.dpi(a, 14)),
                t.dark ? 0x18FFFFFF : 0x0D000000);
        return row;
    }

    private static void confirmDelete(MainActivity a, Theme t, Sheet old, Plugin p) {
        String msg = p.builtin()
                ? "「" + p.manifest.name + "」是内置插件，不能删除。要停用它吗？"
                : "删除「" + p.manifest.name + "」？插件目录会一起删掉。";
        old.dismiss();
        a.postDelayed(() -> {
            Sheet c = new Sheet(a, t);
            c.title(p.builtin() ? "停用插件" : "删除插件");
            LinearLayout body = c.body();
            body.setPadding(Ui.dpi(a, 22), Ui.dpi(a, 4), Ui.dpi(a, 22), Ui.dpi(a, 10));
            TextView tv = Ui.text(a, msg, 13.5f, t.textSecondary);
            tv.setLineSpacing(Ui.dp(a, 3), 1f);
            body.addView(tv);

            LinearLayout actions = Ui.row(a);
            actions.setPadding(0, Ui.dpi(a, 18), 0, Ui.dpi(a, 8));
            TextView cancel = pill(a, t, "取消", t.dark ? 0x1AFFFFFF : 0x0F000000,
                    t.textPrimary, v -> c.dismiss());
            cancel.setGravity(Gravity.CENTER);
            actions.addView(cancel, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            TextView ok = pill(a, t, p.builtin() ? "停用" : "删除", 0xFFFF5B5B, 0xFFFFFFFF, v -> {
                PluginStore.Result r = PluginStore.delete(a, p);
                a.toast(r.message);
                c.dismiss();
                a.postDelayed(a::openPlugins, 150);
            });
            ok.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            okLp.leftMargin = Ui.dpi(a, 10);
            actions.addView(ok, okLp);
            body.addView(actions);
            c.show();
        }, 140);
    }

    private static TextView pill(MainActivity a, Theme t, String text, int bg, int fg,
                                 View.OnClickListener l) {
        TextView tv = Ui.boldText(a, text, 12.5f, fg);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 8), Ui.dpi(a, 16), Ui.dpi(a, 8));
        tv.setBackground(Ui.round(bg, Ui.dpi(a, 17)));
        tv.setOnClickListener(l);
        return tv;
    }

    private static void margin(View v, int l, int tp, int r, int b) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) lp).setMargins(Ui.dpi(v.getContext(), l),
                    Ui.dpi(v.getContext(), tp), Ui.dpi(v.getContext(), r), Ui.dpi(v.getContext(), b));
            v.setLayoutParams(lp);
        }
    }

    private static String shortUrl(String url) {
        String s = url.replace("https://", "").replace("http://", "");
        return s.length() > 42 ? s.substring(0, 42) + "…" : s;
    }
}
