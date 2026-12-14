package com.mica.browser.ui.sheets;

import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.browser.BrowserTab;
import com.mica.browser.browser.ClosedTabs;
import com.mica.browser.browser.TabSearch;
import com.mica.browser.search.SearchEngines;
import com.mica.browser.ui.Backdrop;
import com.mica.browser.ui.FrostPanel;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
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
        View focused = v.findFocus();
        if (focused instanceof EditText) {
            InputMethodManager ime = v.getContext().getSystemService(InputMethodManager.class);
            if (ime != null) ime.hideSoftInputFromWindow(v.getWindowToken(), 0);
            focused.clearFocus();
        }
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
        root.setFocusableInTouchMode(true);
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) {
                if (overlay == v) {
                    overlay = null;
                    showing = false;
                }
            }
        });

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

        LinearLayout searchBar = Ui.row(a);
        searchBar.setBackground(Ui.round(t.dark ? 0x20FFFFFF : 0xAAFFFFFF, Ui.dpi(a, 16)));
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(a, 46));
        searchParams.setMargins(Ui.dpi(a, 18), 0, Ui.dpi(a, 18), Ui.dpi(a, 8));
        col.addView(searchBar, searchParams);
        EditText search = new EditText(a);
        search.setBackground(null);
        search.setSingleLine(true);
        search.setTextColor(t.textPrimary);
        search.setHintTextColor(t.textSecondary);
        search.setTextSize(14f);
        search.setPadding(Ui.dpi(a, 16), 0, Ui.dpi(a, 8), 0);
        search.setFilters(new InputFilter[]{new InputFilter.LengthFilter(160)});
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        search.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        search.setSaveEnabled(false);
        searchBar.addView(search, Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        View clear = Widgets.iconButton(a, Icons.CLOSE, t.textSecondary, 42,
                I18n.s(R.string.tabs_clear_search), v -> search.setText(""));
        clear.setVisibility(View.GONE);
        searchBar.addView(clear);

        TextView closedCount = Ui.text(a, "", 13f, t.textSecondary);
        LinearLayout recentlyClosed = Widgets.row(a, t, Icons.CLOCK,
                I18n.s(R.string.tabs_recently_closed), null, closedCount, null);
        recentlyClosed.setVisibility(View.GONE);
        col.addView(recentlyClosed);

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

        Runnable refresh = new Runnable() {
            @Override public void run() {
                String query = search.getText().toString();
                clear.setVisibility(query.isEmpty() ? View.GONE : View.VISIBLE);
                // Never let a filtered view silently close hidden tabs.
                closeAll.setVisibility(query.isEmpty() ? View.VISIBLE : View.GONE);
                // Closing the selected tab may switch modes while this overlay stays open.
                BrowserTab active = a.current();
                boolean currentPrivate = active != null && active.incognito;
                search.setHint(I18n.s(currentPrivate ? R.string.tabs_search_private : R.string.tabs_search));
                boolean showClosed = active != null && !currentPrivate && query.isEmpty();
                recentlyClosed.setVisibility(showClosed ? View.VISIBLE : View.GONE);
                int count = showClosed ? a.recentlyClosedTabs().size() : 0;
                closedCount.setText(count == 0 ? "" : String.valueOf(count));
                List<BrowserTab> matches = TabSearch.filter(a.tabs(), query, currentPrivate);
                grid.removeAllViews();
                if (matches.isEmpty()) {
                    TextView empty = Ui.text(a, I18n.s(R.string.tabs_no_results), 14f, t.textSecondary);
                    empty.setPadding(0, Ui.dpi(a, 36), 0, 0);
                    empty.setGravity(Gravity.CENTER);
                    grid.addView(empty);
                    return;
                }
                int cols = !Ui.isWide(a) ? 2 : Ui.isLandscapeWide(a) ? 4 : 3;
                for (int i = 0; i < matches.size(); i += cols) {
                    LinearLayout row = Ui.row(a);
                    row.setGravity(Gravity.TOP);
                    for (int j = i; j < i + cols; j++) {
                        if (j < matches.size()) {
                            row.addView(card(a, t, matches.get(j), this));
                        } else {
                            row.addView(new View(a), Ui.lp(0, Ui.dpi(a, 1), 1));
                        }
                    }
                    grid.addView(row);
                }
            }
        };
        recentlyClosed.setOnClickListener(v -> {
            if (!a.alive() || !showing || overlay != root || !v.isAttachedToWindow()
                    || search.length() != 0 || a.current() == null || a.current().incognito) return;
            showRecentlyClosed(a, t, refresh);
        });
        Ui.addRipple(recentlyClosed, Ui.round(0x00000000, Ui.dpi(a, 14)),
                t.dark ? 0x22FFFFFF : 0x14000000);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                sc.scrollTo(0, 0);
                refresh.run();
            }
        });
        refresh.run();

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

    private static void showRecentlyClosed(MainActivity a, Theme t, Runnable refreshTabs) {
        Sheet sheet = new Sheet(a, t).title(I18n.s(R.string.tabs_recently_closed))
                .subtitle(I18n.s(R.string.tabs_recently_closed_note)).maxHeightRatio(0.78f);
        LinearLayout body = sheet.body();
        body.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        List<ClosedTabs.Entry> entries = a.recentlyClosedTabs();
        if (entries.isEmpty()) {
            TextView empty = Ui.text(a, I18n.s(R.string.tabs_recently_closed_empty), 13f, t.textSecondary);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(Ui.dpi(a, 24), Ui.dpi(a, 24), Ui.dpi(a, 24), Ui.dpi(a, 24));
            body.addView(empty);
        } else {
            for (ClosedTabs.Entry entry : entries) {
                String host = SearchEngines.host(entry.url);
                String title = entry.title.trim().isEmpty() ? host : entry.title;
                body.addView(Widgets.row(a, t, 0, title, SearchEngines.origin(entry.url), null, v -> {
                    if (!a.alive() || !showing || !sheet.isShown() || !v.isAttachedToWindow()
                            || a.current() == null || a.current().incognito) return;
                    if (!a.reopenRecentlyClosedTab(entry)) {
                        a.toast(I18n.s(R.string.tabs_recently_closed_failed));
                        return;
                    }
                    a.dismissSheet();
                    hide();
                }));
            }
            TextView clear = Ui.text(a, I18n.s(R.string.tabs_recently_closed_clear), 14f, t.danger);
            clear.setGravity(Gravity.CENTER);
            clear.setMinHeight(Ui.dpi(a, 48));
            clear.setOnClickListener(v -> {
                if (!a.alive() || !showing || !sheet.isShown() || !v.isAttachedToWindow()
                        || a.current() == null || a.current().incognito) return;
                a.clearRecentlyClosedTabs();
                a.dismissSheet();
                refreshTabs.run();
            });
            body.addView(clear);
        }
        // Release URL-bearing click listeners even if the user dismisses via the scrim.
        sheet.onDismiss(body::removeAllViews);
        a.showSheet(sheet);
    }

    private static View card(MainActivity a, Theme t, BrowserTab tab, Runnable refresh) {
        boolean active = tab == a.current();
        LinearLayout card = Ui.column(a);
        GradientDrawable bg = Ui.roundStroke(
                t.dark ? (active ? 0x33FFFFFF : 0x1FFFFFFF) : (active ? 0xFAFFFFFF : 0xEFFFFFFF),
                Ui.dpi(a, 18),
                active ? Ui.alpha(t.accent, 190) : (t.dark ? 0x26FFFFFF : 0x33000000),
                Ui.dp(a, active ? 1.6f : 0.7f));
        card.setBackground(bg);
        card.setElevation(Ui.dp(a, active ? 10 : 5));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dpi(a, 92), 1);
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

        Runnable closeTab = () -> {
            if (!a.alive() || !card.isAttachedToWindow() || !showing) return;
            int index = a.tabs().indexOf(tab);
            if (index >= 0) a.closeTab(index);
            refresh.run();
        };
        FrameLayout close = Widgets.iconButton(a, Icons.CLOSE, t.textTertiary, 24,
                I18n.s(R.string.tabs_close_one), v -> closeTab.run());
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
            if (!a.alive() || !card.isAttachedToWindow() || !showing) return;
            int index = a.tabs().indexOf(tab);
            if (index < 0) {
                refresh.run();
                return;
            }
            a.selectTab(index);
            hide();
        });
        card.setOnLongClickListener(v -> {
            closeTab.run();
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
