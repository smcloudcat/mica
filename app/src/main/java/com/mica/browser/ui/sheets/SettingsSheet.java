package com.mica.browser.ui.sheets;

import com.mica.browser.app.Logs;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.data.Db;
import com.mica.browser.data.Prefs;
import com.mica.browser.dns.DnsState;
import com.mica.browser.i18n.I18n;
import com.mica.browser.plugin.PluginStore;
import com.mica.browser.proxy.ProxyManager;
import com.mica.browser.search.SearchEngines;
import com.mica.browser.ui.IconView;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;

/** 设置面板。 */
public final class SettingsSheet {

    private SettingsSheet() {}

    public static void show(MainActivity a, Theme t) {
        Sheet s = new Sheet(a, t);
        s.title(I18n.s(R.string.settings_title));
        s.maxHeightRatio(0.9f);
        LinearLayout body = s.body();
        body.setPadding(0, 0, 0, Ui.dpi(a, 24));

        // ---------------- 外观
        body.addView(Widgets.sectionTitle(a, t, "外观", null, null));
        LinearLayout card1 = Widgets.card(a, t);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = Ui.dpi(a, 16);
        clp.rightMargin = Ui.dpi(a, 16);
        card1.setLayoutParams(clp);
        body.addView(card1);

        LinearLayout themeRow = Ui.column(a);
        themeRow.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 14), Ui.dpi(a, 20), Ui.dpi(a, 14));
        TextView tl = Ui.text(a, "主题", 14f, t.textPrimary);
        themeRow.addView(tl);
        LinearLayout chips = Ui.row(a);
        chips.setPadding(0, Ui.dpi(a, 10), 0, 0);
        int cur = Prefs.theme(a);
        chips.addView(chip(a, t, "跟随系统", cur == 0, v -> {
            Prefs.setTheme(a, 0);
            a.recreate();
        }), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        chips.addView(chip(a, t, "浅色", cur == 1, v -> {
            Prefs.setTheme(a, 1);
            a.recreate();
        }), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        chips.addView(chip(a, t, "深色", cur == 2, v -> {
            Prefs.setTheme(a, 2);
            a.recreate();
        }), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        themeRow.addView(chips);
        card1.addView(themeRow);

        card1.addView(Ui.divider(a, t.divider, Ui.dpi(a, 20)));

        // 语言：切换后整窗重建（自绘界面没有 XML 可以局部刷），标签快照在 onPause 落盘，不会丢标签
        LinearLayout langRow = Ui.column(a);
        langRow.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 14), Ui.dpi(a, 20), Ui.dpi(a, 14));
        langRow.addView(Ui.text(a, I18n.s(R.string.settings_language), 14f, t.textPrimary));
        LinearLayout langChips = Ui.row(a);
        langChips.setPadding(0, Ui.dpi(a, 10), 0, 0);
        String curLang = I18n.lang();
        langChips.addView(chip(a, t, I18n.s(R.string.lang_follow),
                I18n.FOLLOW.equals(curLang), v -> {
                    I18n.setLang(a, I18n.FOLLOW);
                    a.recreate();
                }), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        // 语言名用自己的语言写（切错了也认得回来），所以这两条不翻译
        langChips.addView(chip(a, t, "简体中文", I18n.ZH.equals(curLang), v -> {
            I18n.setLang(a, I18n.ZH);
            a.recreate();
        }), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        langChips.addView(chip(a, t, "English", I18n.EN.equals(curLang), v -> {
            I18n.setLang(a, I18n.EN);
            a.recreate();
        }), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        langRow.addView(langChips);
        card1.addView(langRow);

        card1.addView(Ui.divider(a, t.divider, Ui.dpi(a, 20)));

        LinearLayout fontRow = Ui.column(a);
        fontRow.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 14), Ui.dpi(a, 20), Ui.dpi(a, 8));
        LinearLayout fontHead = Ui.row(a);
        fontHead.addView(Ui.text(a, "网页字号", 14f, t.textPrimary), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView fontVal = Ui.boldText(a, Prefs.fontScale(a) + "%", 13f, t.accent);
        fontHead.addView(fontVal);
        fontRow.addView(fontHead);
        SeekBar sb = new SeekBar(a);
        sb.setMax(70);
        sb.setProgress(Math.max(0, Math.min(70, Prefs.fontScale(a) - 80)));
        sb.setPadding(Ui.dpi(a, 0), Ui.dpi(a, 10), 0, Ui.dpi(a, 6));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                fontVal.setText((progress + 80) + "%");
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {}

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                Prefs.setFontScale(a, seekBar.getProgress() + 80);
                a.applyWebSettings();
            }
        });
        fontRow.addView(sb);
        card1.addView(fontRow);

        // ---------------- 搜索
        body.addView(Widgets.sectionTitle(a, t, "搜索", null, null));
        LinearLayout card2 = Widgets.card(a, t);
        card2.setLayoutParams(copyOf(clp));
        body.addView(card2);
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout engs = Ui.row(a);
        engs.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 14), Ui.dpi(a, 16), Ui.dpi(a, 14));
        hs.addView(engs);
        final Sheet[] self = new Sheet[]{s};
        for (SearchEngines.Engine e : SearchEngines.ALL) {
            boolean on = e.id.equals(Prefs.searchEngine(a));
            TextView c = chip(a, t, e.name, on, v -> {
                Prefs.setSearchEngine(a, e.id);
                rebuild(a, t, self[0]);
            });
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.rightMargin = Ui.dpi(a, 8);
            engs.addView(c, elp);
        }
        card2.addView(hs);

        // ---------------- 浏览
        body.addView(Widgets.sectionTitle(a, t, "浏览", null, null));
        LinearLayout card3 = Widgets.card(a, t);
        card3.setLayoutParams(copyOf(clp));
        body.addView(card3);
        card3.addView(switchRow(a, t, Icons.BOLT, "启用 JavaScript", "关闭后部分网页无法正常显示",
                Prefs.javascript(a), v -> {
                    Prefs.setJavascript(a, v);
                    a.applyWebSettings();
                    a.reload();
                }));
        card3.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card3.addView(switchRow(a, t, Icons.DESKTOP, "桌面版网站", "以桌面浏览器 UA 加载页面",
                Prefs.desktopMode(a), v -> {
                    Prefs.setDesktopMode(a, v);
                    a.applyWebSettings();
                    a.reload();
                }));
        card3.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card3.addView(Widgets.row(a, t, Icons.MOON, "网页夜间", nightSummary(a),
                chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(a::openNight, 130);
                }));
        card3.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card3.addView(Widgets.row(a, t, Icons.SHIELD, "广告拦截", adblockSummary(a),
                chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(a::openAdBlock, 130);
                }));
        card3.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card3.addView(switchRow(a, t, Icons.IMAGE, "不加载图片", "节省流量，仅显示文字",
                Prefs.imageBlock(a), v -> {
                    Prefs.setImageBlock(a, v);
                    a.applyWebSettings();
                    a.reload();
                }));
        card3.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card3.addView(switchRow(a, t, Icons.CHEVRON_UP, "滑动隐藏工具栏", "向下滚动时自动收起地址栏",
                Prefs.gestureHide(a), v -> Prefs.setGestureHide(a, v)));

        // ---------------- 网络
        body.addView(Widgets.sectionTitle(a, t, "网络", null, null));
        LinearLayout card4 = Widgets.card(a, t);
        card4.setLayoutParams(copyOf(clp));
        body.addView(card4);
        String dnsSub = DnsState.running ? ("运行中 · " + DnsState.label) : "未启用";
        card4.addView(Widgets.row(a, t, Icons.DNS, "DNS 切换", dnsSub, chevron(a, t), v -> {
            s.dismiss();
            a.postDelayed(a::openDns, 130);
        }));
        card4.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        String proxySub = ProxyManager.active != null
                ? ("已启用 · " + ProxyManager.active.name) : "未启用";
        card4.addView(Widgets.row(a, t, Icons.PROXY, "代理 / Clash 订阅", proxySub, chevron(a, t), v -> {
            s.dismiss();
            a.postDelayed(a::openProxy, 130);
        }));

        // ---------------- 隐私
        body.addView(Widgets.sectionTitle(a, t, "隐私与数据", null, null));
        LinearLayout card5 = Widgets.card(a, t);
        card5.setLayoutParams(copyOf(clp));
        body.addView(card5);
        card5.addView(Widgets.row(a, t, Icons.TRASH, "清除浏览历史", Db.get(a).history(1, null).size() + " 条记录",
                null, v -> PromptSheet.confirm(a, t, "清除历史", "将删除本机全部浏览记录，不可恢复。", "清除", () -> {
                    Db.get(a).clearHistory();
                    a.toast("历史记录已清除");
                    rebuild(a, t, s);
                })));
        card5.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card5.addView(Widgets.row(a, t, Icons.CLOSE, "清除 Cookie 与缓存", null, null,
                v -> PromptSheet.confirm(a, t, "清除数据", "将清除所有网站的 Cookie、缓存与本地存储。", "清除", () -> {
                    CookieManager.getInstance().removeAllCookies(null);
                    CookieManager.getInstance().flush();
                    WebStorage.getInstance().deleteAllData();
                    a.toast("已清除");
                })));

        // ---------------- 高级
        body.addView(Widgets.sectionTitle(a, t, "高级", null, null));
        LinearLayout card7 = Widgets.card(a, t);
        card7.setLayoutParams(copyOf(clp));
        body.addView(card7);
        card7.addView(Widgets.row(a, t, Icons.PUZZLE, "插件",
                PluginStore.list(a).size() + " 个已安装", chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(a::openPlugins, 130);
                }));
        card7.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card7.addView(switchRow(a, t, Icons.CODE, "开发者模式",
                "菜单里出现开发者工具，并开始记录页面请求", Prefs.devMode(a), v -> {
                    Prefs.setDevMode(a, v);
                    a.toast(v ? "开发者模式已开启，菜单里可进入" : "开发者模式已关闭");
                }));

        // ---------------- 关于
        body.addView(Widgets.sectionTitle(a, t, "关于", null, null));
        LinearLayout card6 = Widgets.card(a, t);
        card6.setLayoutParams(copyOf(clp));
        body.addView(card6);
        LinearLayout about = Ui.column(a);
        about.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 16), Ui.dpi(a, 20), Ui.dpi(a, 16));
        LinearLayout brand = Ui.row(a);
        FrameLayout badge = new FrameLayout(a);
        int bs = Ui.dpi(a, 40);
        badge.setBackground(Ui.gradient(new int[]{t.accent, t.accent2, t.accent3}, bs / 2f));
        IconView g = new IconView(a, Icons.GLOBE, 0xFFFFFFFF);
        g.setLayoutParams(new FrameLayout.LayoutParams(bs, bs));
        badge.addView(g);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(bs, bs);
        blp.rightMargin = Ui.dpi(a, 12);
        brand.addView(badge, blp);
        LinearLayout names = Ui.column(a);
        names.addView(Ui.boldText(a, "Mica 浏览器", 15f, t.textPrimary));
        names.addView(Ui.text(a, "版本 " + com.mica.browser.update.UpdateChecker.currentVersion(a)
                + " · 基于 Android WebView", 11.5f, t.textTertiary));
        brand.addView(names);
        about.addView(brand);
        TextView desc = Ui.text(a,
                "磨砂玻璃界面 · DNS 加密解析 · Clash 订阅导入 · 多标签 · 广告拦截",
                12f, t.textSecondary);
        desc.setPadding(0, Ui.dpi(a, 12), 0, 0);
        desc.setLineSpacing(Ui.dp(a, 3), 1f);
        about.addView(desc);
        card6.addView(about);
        card6.addView(Ui.divider(a, t.divider, Ui.dpi(a, 20)));
        card6.addView(Widgets.row(a, t, Icons.REFRESH, "检查更新",
                "当前 v" + com.mica.browser.update.UpdateChecker.currentVersion(a)
                        + " · 直连失败会自动尝试镜像",
                chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(a::checkUpdate, 130);
                }));
        card6.addView(Ui.divider(a, t.divider, Ui.dpi(a, 20)));
        card6.addView(switchRow(a, t, Icons.DOWNLOAD, "自动检查更新",
                "启动后每 24 小时静默查一次，发现新版发通知", Prefs.autoUpdate(a), v -> {
                    Prefs.setAutoUpdate(a, v);
                    if (v) {
                        com.mica.browser.update.UpdateScheduler.markChecked(a);
                        requestNotifyPermission(a);
                    } else {
                        com.mica.browser.update.UpdateScheduler.cancel(a);
                    }
                    a.toast(v ? "已开启自动检查更新" : "已关闭自动检查更新");
                }));
        card6.addView(Ui.divider(a, t.divider, Ui.dpi(a, 20)));
        card6.addView(Widgets.row(a, t, Icons.STAR, "开源许可", "MIT License",
                chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(() -> a.loadUrlInNewTab(
                            "https://github.com/smcloudcat/mica/blob/main/LICENSE"), 130);
                }));
        card6.addView(Ui.divider(a, t.divider, Ui.dpi(a, 20)));
        card6.addView(Widgets.row(a, t, Icons.TERMINAL, "崩溃日志", crashSummary(a),
                chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(a::openCrash, 130);
                }));

        s.show();
    }

    /** 夜间入口的副标题：模式 + 当前是否生效。 */
    private static String nightSummary(MainActivity a) {
        int mode = Prefs.nightMode(a);
        String name;
        switch (mode) {
            case Prefs.NIGHT_ALWAYS:
                name = "总是开启";
                break;
            case Prefs.NIGHT_SCHEDULE:
                name = "定时 " + com.mica.browser.web.NightMode.scheduleLabel(a);
                break;
            case Prefs.NIGHT_OFF:
                return "已关闭";
            default:
                name = "跟随系统";
                break;
        }
        return name + (com.mica.browser.web.NightMode.active(a) ? " · 生效中" : " · 未生效");
    }

    /** 广告拦截入口的副标题：开关 + 规则数。 */
    private static String adblockSummary(MainActivity a) {
        int n = com.mica.browser.web.AdBlocker.ruleCount();
        return Prefs.adblock(a) ? "已开启 · " + n + " 条规则"
                : "已关闭 · " + n + " 条规则可用";
    }

    /** Android 13+ 发通知要运行时授权，开自动更新时顺手要一次。 */
    private static void requestNotifyPermission(MainActivity a) {
        if (android.os.Build.VERSION.SDK_INT < 33) return;
        try {
            if (a.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED) return;
            a.requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 0x91);
        } catch (Throwable e) {
            // 忽略：API 33 以下没有该权限常量，请求必然失败
            Logs.d("perm", "请求通知权限失败", e);
        }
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

    private static View chevron(MainActivity a, Theme t) {
        IconView iv = new IconView(a, Icons.CHEVRON_DOWN, t.textTertiary);
        iv.setRotation(90f); // 朝下的箭头转 90° 变成“进入”指示
        iv.setLayoutParams(new LinearLayout.LayoutParams(Ui.dpi(a, 18), Ui.dpi(a, 18)));
        return iv;
    }

    /** 崩溃日志入口的副标题：有记录就显示最近一次的时间。 */
    private static String crashSummary(MainActivity a) {
        try {
            if (com.mica.browser.app.CrashLog.count(a) == 0) return "暂无记录";
            long ts = com.mica.browser.app.CrashLog.latestTime(a);
            return "最近一次 "
                    + new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                    .format(new java.util.Date(ts));
        } catch (Exception e) {
            return "暂无记录";
        }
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

    private static TextView chip(MainActivity a, Theme t, String text, boolean on, View.OnClickListener l) {
        TextView tv = Ui.boldText(a, text, 12.5f, on ? 0xFFFFFFFF : t.textSecondary);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dpi(a, 14), Ui.dpi(a, 8), Ui.dpi(a, 14), Ui.dpi(a, 8));
        GradientDrawable bg = on ? Ui.gradient(new int[]{t.accent, t.accent2}, Ui.dpi(a, 18))
                : Ui.round(t.dark ? 0x1AFFFFFF : 0x0F000000, Ui.dpi(a, 18));
        tv.setBackground(bg);
        tv.setOnClickListener(l);
        return tv;
    }

    interface BoolConsumer {
        void accept(boolean v);
    }
}
