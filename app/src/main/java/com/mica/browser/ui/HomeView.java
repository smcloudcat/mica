package com.mica.browser.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import java.util.ArrayList;
import java.util.List;

/** 新标签页 / 首页。 */
public class HomeView extends FrameLayout {

    public interface Listener {
        void onSearchTap();

        void onOpen(String url);
    }

    public static class Shortcut {
        public final String name;
        public final String url;
        public final int color;

        public Shortcut(String name, String url, int color) {
            this.name = name;
            this.url = url;
            this.color = color;
        }
    }

    private static final List<Shortcut> SHORTCUTS = new ArrayList<>();

    static {
        SHORTCUTS.add(new Shortcut("百度", "https://www.baidu.com", 0xFF3B6CF6));
        SHORTCUTS.add(new Shortcut("知乎", "https://www.zhihu.com", 0xFF1B7BFF));
        SHORTCUTS.add(new Shortcut("哔哩哔哩", "https://m.bilibili.com", 0xFFFB7299));
        SHORTCUTS.add(new Shortcut("GitHub", "https://github.com", 0xFF24292F));
        SHORTCUTS.add(new Shortcut("微博", "https://m.weibo.cn", 0xFFE6B422));
        SHORTCUTS.add(new Shortcut("掘金", "https://juejin.cn", 0xFF1E80FF));
        SHORTCUTS.add(new Shortcut("淘宝", "https://m.taobao.com", 0xFFFF5000));
        SHORTCUTS.add(new Shortcut("豆瓣", "https://m.douban.com", 0xFF2E963B));
    }

    private final Theme theme;
    private final Activity activity;
    private final AuroraView aurora;
    private final LinearLayout content;
    private final TextView statusLine;
    private TextView taglineView;
    private TextView hintView;
    private TextView tipView;
    private LinearLayout grid;
    private Listener listener;
    private int gridCols;

    public HomeView(Activity a, Theme t, Listener l) {
        super(a);
        this.activity = a;
        this.theme = t;

        aurora = new AuroraView(a);
        if (t.dark) {
            aurora.colors(0xFF0B0E15, 0xFF101722);
        } else {
            aurora.colors(0xFFF5F7FE, 0xFFFAF6FF);
        }
        addView(aurora, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipToPadding(false);
        addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        content = new LinearLayout(a);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, 0, 0, Ui.dpi(a, 90));
        scroll.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        content.addView(new View(a), new LinearLayout.LayoutParams(1, Ui.dpi(a, 118)));

        // Logo
        LinearLayout logoRow = Ui.row(a);
        logoRow.setGravity(Gravity.CENTER);
        FrameLayout badge = new FrameLayout(a);
        int bs = Ui.dpi(a, 62);
        GradientDrawable bg = Ui.gradient(new int[]{t.accent, t.accent2, t.accent3}, bs / 2f);
        badge.setBackground(bg);
        badge.setElevation(Ui.dp(a, 8));
        IconView globe = new IconView(a, Icons.GLOBE, 0xFFFFFFFF);
        globe.setLayoutParams(new FrameLayout.LayoutParams(bs, bs));
        A11y.decorative(globe);
        badge.addView(globe);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(bs, bs);
        blp.rightMargin = Ui.dpi(a, 14);
        logoRow.addView(badge, blp);

        LinearLayout nameCol = Ui.column(a);
        TextView name = Ui.text(a, "Mica", 30f, t.textPrimary);
        name.setTypeface(android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL));
        name.setLetterSpacing(0.12f);
        nameCol.addView(name);
        TextView tag = Ui.text(a, I18n.s(R.string.home_tagline), 11.5f, t.textTertiary);
        tag.setLetterSpacing(0.18f);
        tag.setPadding(0, Ui.dpi(a, 1), 0, 0);
        taglineView = tag;
        nameCol.addView(tag);
        logoRow.addView(nameCol);
        content.addView(logoRow);

        content.addView(new View(a), new LinearLayout.LayoutParams(1, Ui.dpi(a, 30)));

        // 搜索框
        FrameLayout search = new FrameLayout(a);
        GradientDrawable sbg = Ui.roundStroke(
                t.dark ? 0x1FFFFFFF : 0xB3FFFFFF, Ui.dpi(a, 27),
                t.dark ? 0x1AFFFFFF : 0x88FFFFFF, Ui.dp(a, 0.8f));
        search.setBackground(sbg);
        search.setElevation(Ui.dp(a, 4));
        search.setOnClickListener(v -> l.onSearchTap());
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(a, 54));
        slp.leftMargin = Ui.dpi(a, 24);
        slp.rightMargin = Ui.dpi(a, 24);
        content.addView(search, slp);

        LinearLayout srow = Ui.row(a);
        srow.setPadding(Ui.dpi(a, 18), 0, Ui.dpi(a, 18), 0);
        search.addView(srow, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        IconView si = new IconView(a, Icons.SEARCH, t.textSecondary);
        A11y.decorative(si);
        srow.addView(si, new LinearLayout.LayoutParams(Ui.dpi(a, 24), Ui.dpi(a, 24)));
        TextView hint = Ui.text(a, I18n.s(R.string.home_search_hint), 15f, t.textTertiary);
        hint.setPadding(Ui.dpi(a, 11), 0, 0, 0);
        hintView = hint;
        srow.addView(hint, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        IconView si2 = new IconView(a, Icons.BOLT, t.accent);
        A11y.decorative(si2);
        srow.addView(si2, new LinearLayout.LayoutParams(Ui.dpi(a, 18), Ui.dpi(a, 18)));

        statusLine = Ui.text(a, "", 11.5f, t.textTertiary);
        statusLine.setGravity(Gravity.CENTER);
        statusLine.setPadding(0, Ui.dpi(a, 12), 0, 0);
        content.addView(statusLine);

        content.addView(new View(a), new LinearLayout.LayoutParams(1, Ui.dpi(a, 26)));

        // 快捷方式网格
        this.listener = l;
        grid = Ui.column(a);
        grid.setPadding(Ui.dpi(a, 18), 0, Ui.dpi(a, 18), 0);
        content.addView(grid);
        buildGrid(Ui.isWide(a) ? (Ui.isLandscapeWide(a) ? 6 : 4) : 4);

        content.addView(new View(a), new LinearLayout.LayoutParams(1, Ui.dpi(a, 22)));

        TextView tip = Ui.text(a, I18n.s(R.string.home_tip), 11.5f, t.textTertiary);
        tip.setGravity(Gravity.CENTER);
        tipView = tip;
        content.addView(tip);
    }

    /**
     * 按当前语言重绑文案。
     *
     * <p>文案是构造时一次性写进 TextView 的；个别 ROM 在进程启动后才把正确的
     * locale 下发到 Resources（先给 en，几秒后纠正成 zh），若只在构造时取词，
     * 首页会一直停在启动瞬间的语言。由宿主在配置变化 / 启动后复查时调用。</p>
     */
    public void refreshTexts() {
        if (taglineView != null) taglineView.setText(I18n.s(R.string.home_tagline));
        if (hintView != null) hintView.setText(I18n.s(R.string.home_search_hint));
        if (tipView != null) tipView.setText(I18n.s(R.string.home_tip));
    }

    private void buildGrid(int cols) {
        if (grid == null) return;
        gridCols = cols;
        grid.removeAllViews();
        for (int i = 0; i < SHORTCUTS.size(); i += cols) {
            LinearLayout row = Ui.row(activity);
            row.setPadding(0, Ui.dpi(activity, 6), 0, Ui.dpi(activity, 6));
            int end = Math.min(i + cols, SHORTCUTS.size());
            for (int j = i; j < end; j++) {
                row.addView(shortcutView(SHORTCUTS.get(j), listener),
                        Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            // 补齐空位，保证每列宽度一致
            for (int j = end; j < i + cols; j++) {
                row.addView(new View(activity), Ui.lp(0, Ui.dpi(activity, 1), 1));
            }
            grid.addView(row);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        // 平板/横屏：内容限宽居中，快捷方式列数自适应
        if (content != null) {
            ViewGroup.LayoutParams lp = content.getLayoutParams();
            if (lp instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams f = (FrameLayout.LayoutParams) lp;
                boolean wide = w >= Ui.dpi(activity, 720);
                int target = wide ? Ui.maxContentWidth(activity, 820) : ViewGroup.LayoutParams.MATCH_PARENT;
                int grav = wide ? Gravity.CENTER_HORIZONTAL : Gravity.NO_GRAVITY;
                if (f.width != target || f.gravity != grav) {
                    f.width = target;
                    f.gravity = grav;
                    content.setLayoutParams(f);
                }
            }
        }
        int cols = w >= Ui.dpi(activity, 960) ? 6 : (w >= Ui.dpi(activity, 640) ? 5 : 4);
        if (cols != gridCols) buildGrid(cols);
    }

    private View shortcutView(Shortcut s, Listener l) {
        LinearLayout col = Ui.column(activity);
        col.setGravity(Gravity.CENTER);
        col.setPadding(0, Ui.dpi(activity, 6), 0, Ui.dpi(activity, 8));

        FrameLayout box = new FrameLayout(activity);
        int size = Ui.dpi(activity, 60);
        GradientDrawable bg = Ui.roundStroke(
                theme.dark ? 0x1FFFFFFF : 0xCCFFFFFF, size / 2.6f,
                theme.dark ? 0x1AFFFFFF : 0x99FFFFFF, Ui.dp(activity, 0.7f));
        box.setBackground(bg);
        box.setElevation(Ui.dp(activity, 2));
        TextView letter = Ui.boldText(activity, s.name.substring(0, 1), 22f, s.color);
        letter.setGravity(Gravity.CENTER);
        box.addView(letter, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        col.addView(box, new LinearLayout.LayoutParams(size, size));

        TextView label = Ui.text(activity, s.name, 11.5f, theme.textSecondary);
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, Ui.dpi(activity, 8), 0, 0);
        col.addView(label);

        col.setOnClickListener(v -> l.onOpen(s.url));
        return col;
    }

    public void setStatus(String text) {
        statusLine.setText(text == null ? "" : text);
    }

    public void refreshTheme(Theme t) {
        // 主题变更时由 MainActivity 重建首页，这里留空
    }
}
