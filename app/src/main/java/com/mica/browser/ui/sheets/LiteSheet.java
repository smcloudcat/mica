package com.mica.browser.ui.sheets;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.proxy.MihomoCore;
import com.mica.browser.ui.IconView;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;
import com.mica.browser.update.FullPack;
import com.mica.browser.update.UpdateChecker;

/**
 * 精简版面板：说明本包不含内核，并按需下载完整版覆盖安装。
 *
 * <p>为什么不是「下载一个内核文件直接跑」：Android 10+ 禁止执行 App 可写目录
 * 里的文件，唯一可执行的 nativeLibraryDir 又是只读的，裸内核没有合法落点。
 * 完整版 APK 走系统安装器装进 nativeLibraryDir，是唯一既省流量又不牺牲功能的形状。</p>
 */
public final class LiteSheet {

    private LiteSheet() {}

    public static void show(MainActivity a, Theme t) {
        Sheet s = new Sheet(a, t);
        s.title("精简版");
        s.subtitle("当前安装包不含代理内核 · 需要加密协议时再下载完整版");

        LinearLayout body = s.body();
        body.setPadding(0, 0, 0, Ui.dpi(a, 24));

        body.addView(hero(a, t));
        body.addView(Widgets.label(a, t,
                "· 精简版省掉 64 MB 内核二进制，安装包从约 24 MB 降到约 8 MB\n"
                        + "· HTTP / SOCKS5 节点仍可直接使用（WebView 原生代理，不需要内核）\n"
                        + "· SS / VMess / VLESS / Trojan / Hysteria2 需要完整版\n"
                        + "· 完整版覆盖安装，书签、历史、订阅、设置全部保留"));

        LinearLayout holder = Ui.column(a);
        holder.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 14), Ui.dpi(a, 16), 0);
        body.addView(holder);

        TextView state = Ui.boldText(a, "正在查询最新版本…", 13f, t.textPrimary);
        TextView detail = Ui.text(a, "连接 GitHub Releases", 11.5f, t.textTertiary);
        detail.setPadding(0, Ui.dpi(a, 4), 0, 0);

        LinearLayout card = Widgets.card(a, t);
        LinearLayout inner = Ui.column(a);
        inner.setPadding(Ui.dpi(a, 18), Ui.dpi(a, 14), Ui.dpi(a, 18), Ui.dpi(a, 16));
        inner.addView(state);
        inner.addView(detail);

        // 进度条：两段 weight 拼出来，百分比变化只改权重，不重绘整个布局
        LinearLayout track = Ui.row(a);
        track.setBackground(Ui.round(t.dark ? 0x1AFFFFFF : 0x12000000, Ui.dpi(a, 3)));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(a, 6));
        tlp.topMargin = Ui.dpi(a, 12);
        tlp.bottomMargin = Ui.dpi(a, 12);
        View fill = new View(a);
        fill.setBackground(Ui.round(t.accent, Ui.dpi(a, 3)));
        track.addView(fill, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0f));
        track.setVisibility(View.GONE);
        inner.addView(track, tlp);

        LinearLayout ops = Ui.row(a);
        ops.setPadding(0, Ui.dpi(a, 12), 0, 0);
        inner.addView(ops);

        card.addView(inner);
        holder.addView(card);
        s.show();

        UpdateChecker.check(a, r -> {
            if (!s.isShown()) return;
            render(a, t, s, r, state, detail, track, ops, fill);
        });
    }

    /** 依据查询结果渲染按钮区。 */
    private static void render(MainActivity a, Theme t, Sheet s, UpdateChecker.Result r,
                               TextView state, TextView detail, LinearLayout track,
                               LinearLayout ops, View fill) {
        ops.removeAllViews();
        track.setVisibility(View.GONE);
        if (!r.ok) {
            state.setText("没能查到最新版本");
            detail.setText("所有查询源都失败，可以稍后重试或直接去发布页");
            addButton(a, t, ops, "重试", 0xFFFFFFFF, t.accent, v -> {
                state.setText("正在查询最新版本…");
                detail.setText("连接 GitHub Releases");
                ops.removeAllViews();
                UpdateChecker.check(a, r2 -> {
                    if (!s.isShown()) return;
                    render(a, t, s, r2, state, detail, track, ops, fill);
                });
            }, true);
            addButton(a, t, ops, "打开发布页", t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary,
                    v -> {
                        s.dismiss();
                        a.postDelayed(() -> a.loadUrlInNewTab(UpdateChecker.RELEASE_PAGE), 130);
                    }, false);
            return;
        }
        if (r.fullApkUrl == null || r.fullApkUrl.isEmpty()) {
            state.setText("最新发布还没提供完整版安装包");
            detail.setText(r.tag + " 里没有本机架构（" + UpdateChecker.abiSuffix() + "）的完整版");
            addButton(a, t, ops, "打开发布页", t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary,
                    v -> {
                        s.dismiss();
                        a.postDelayed(() -> a.loadUrlInNewTab(r.pageUrl), 130);
                    }, true);
            return;
        }

        state.setText("完整版 " + r.tag + (r.fullApkSize > 0 ? " · " + FullPack.mb(r.fullApkSize) : ""));
        detail.setText("覆盖安装后内核自动就位，数据保留");

        addButton(a, t, ops, "下载并安装", 0xFFFFFFFF, t.accent, v -> {
            if (!FullPack.canInstall(a)) {
                a.toast("请先允许本应用安装应用");
                FullPack.openInstallPermission(a);
                return;
            }
            state.setText("正在下载完整版…");
            detail.setText("0%");
            track.setVisibility(View.VISIBLE);
            ops.removeAllViews();
            addButton(a, t, ops, "取消下载", t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v2 -> {
                FullPack.cancel();
            }, true);
            FullPack.download(a, r, new FullPack.Callback() {
                @Override
                public void onProgress(long done, long total) {
                    if (!s.isShown()) return;
                    int pct = total > 0 ? (int) Math.min(99, done * 100 / total) : 0;
                    setBar(fill, pct);
                    state.setText("正在下载完整版… " + pct + "%");
                    detail.setText(FullPack.mb(done) + (total > 0 ? " / " + FullPack.mb(total) : ""));
                }

                @Override
                public void onDone(boolean ok, String msg, java.io.File apk) {
                    if (!s.isShown()) return;
                    setBar(fill, ok ? 100 : 0);
                    if (!ok) {
                        state.setText("下载失败");
                        detail.setText(msg == null || msg.isEmpty() ? "网络异常，可换镜像再试" : msg);
                        track.setVisibility(View.GONE);
                        ops.removeAllViews();
                        addButton(a, t, ops, "重试", 0xFFFFFFFF, t.accent, v2 -> {
                            if (!s.isShown()) return;
                            render(a, t, s, r, state, detail, track, ops, fill);
                        }, true);
                        addButton(a, t, ops, "打开发布页", t.dark ? 0x1AFFFFFF : 0x0F000000,
                                t.textPrimary, v2 -> {
                                    s.dismiss();
                                    a.postDelayed(() -> a.loadUrlInNewTab(r.pageUrl), 130);
                                }, false);
                        return;
                    }
                    state.setText("下载完成，准备安装");
                    detail.setText(msg);
                    track.setVisibility(View.GONE);
                    ops.removeAllViews();
                    if (!FullPack.canInstall(a)) {
                        detail.setText("需要「安装未知应用」权限才能继续");
                        addButton(a, t, ops, "去授权", 0xFFFFFFFF, t.accent,
                                v2 -> FullPack.openInstallPermission(a), true);
                        addButton(a, t, ops, "稍后安装", t.dark ? 0x1AFFFFFF : 0x0F000000,
                                t.textPrimary, v2 -> s.dismiss(), false);
                        return;
                    }
                    addButton(a, t, ops, "立即安装", 0xFFFFFFFF, t.accent, v2 -> {
                        s.dismiss();
                        a.postDelayed(() -> FullPack.install(a, apk), 130);
                    }, true);
                }
            });
        }, true);
    }

    private static void setBar(View fill, int pct) {
        if (!(fill.getLayoutParams() instanceof LinearLayout.LayoutParams)) return;
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) fill.getLayoutParams();
        lp.weight = Math.max(0f, Math.min(100f, pct));
        fill.setLayoutParams(lp);
    }

    private static void addButton(MainActivity a, Theme t, LinearLayout ops, String text,
                                  int bg, int fg, View.OnClickListener l, boolean primary) {
        TextView tv = Ui.boldText(a, text, 12.5f, fg);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dpi(a, 14), Ui.dpi(a, 10), Ui.dpi(a, 14), Ui.dpi(a, 10));
        tv.setBackground(Ui.round(bg, Ui.dpi(a, 16)));
        Ui.addRipple(tv, Ui.round(bg, Ui.dpi(a, 16)), 0x22888888);
        tv.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        if (ops.getChildCount() > 0) lp.leftMargin = Ui.dpi(a, 8);
        ops.addView(tv, lp);
    }

    /** 顶部深色卡：一眼看出「精简版」与当前版本。 */
    private static View hero(MainActivity a, Theme t) {
        LinearLayout card = Ui.column(a);
        card.setBackground(Ui.gradient(new int[]{Ui.blend(t.accent, 0xFF000000, 0.25f), t.accent2},
                Ui.dpi(a, 22)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Ui.dpi(a, 16), Ui.dpi(a, 6), Ui.dpi(a, 16), Ui.dpi(a, 10));
        card.setLayoutParams(lp);
        card.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 16), Ui.dpi(a, 20), Ui.dpi(a, 16));

        LinearLayout head = Ui.row(a);
        IconView ic = new IconView(a, Icons.DOWNLOAD, 0xFFFFFFFF);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dpi(a, 26), Ui.dpi(a, 26));
        ilp.rightMargin = Ui.dpi(a, 12);
        head.addView(ic, ilp);
        LinearLayout col = Ui.column(a);
        col.addView(Ui.boldText(a, "精简版 · 没有内置内核", 16f, 0xFFFFFFFF));
        col.addView(Ui.text(a, "已装 v" + UpdateChecker.currentVersion(a)
                + " · 浏览器功能完整，代理协议受限", 11.5f, 0xCCFFFFFF));
        head.addView(col, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.addView(head);
        return card;
    }

    /** 精简版专用小提示条（给代理面板用）。 */
    public static View banner(MainActivity a, Theme t, View.OnClickListener click) {
        LinearLayout row = Ui.row(a);
        // 底色要同时当 ripple 的 mask：addRipple 会整体替换背景，传透明 mask 会把底色抹掉
        android.graphics.drawable.GradientDrawable bg = Ui.roundStroke(
                Ui.blend(t.accent, 0xFF000000, 0.18f), Ui.dpi(a, 16),
                t.dark ? 0x22FFFFFF : 0x18000000, Ui.dp(a, 0.8f));
        row.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Ui.dpi(a, 16), Ui.dpi(a, 4), Ui.dpi(a, 16), Ui.dpi(a, 8));
        row.setLayoutParams(lp);
        row.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 12), Ui.dpi(a, 16), Ui.dpi(a, 12));
        row.setGravity(Gravity.CENTER_VERTICAL);
        IconView ic = new IconView(a, Icons.DOWNLOAD, 0xFFFFFFFF);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dpi(a, 20), Ui.dpi(a, 20));
        ilp.rightMargin = Ui.dpi(a, 10);
        row.addView(ic, ilp);
        LinearLayout col = Ui.column(a);
        col.addView(Ui.boldText(a, "精简版不含内核", 13f, 0xFFFFFFFF));
        col.addView(Ui.text(a, "SS / VMess / VLESS / Trojan 需要完整版，点此下载",
                11f, 0xCCFFFFFF));
        row.addView(col, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView go = Ui.boldText(a, "下载", 12f, 0xFFFFFFFF);
        go.setGravity(Gravity.CENTER);
        go.setPadding(Ui.dpi(a, 12), Ui.dpi(a, 7), Ui.dpi(a, 12), Ui.dpi(a, 7));
        go.setBackground(Ui.round(0x33FFFFFF, Ui.dpi(a, 14)));
        row.addView(go);
        Ui.addRipple(row, bg, 0x22FFFFFF);
        row.setOnClickListener(click);
        return row;
    }

    /** 代理面板里判断是否要插提示条。 */
    public static boolean needed(MainActivity a) {
        return !MihomoCore.bundled(a);
    }
}
