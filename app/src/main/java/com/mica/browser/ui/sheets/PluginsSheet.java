package com.mica.browser.ui.sheets;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.browser.BrowserTab;
import com.mica.browser.plugin.Plugin;
import com.mica.browser.app.AppExecutors;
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
        s.title(I18n.s(R.string.p34_plugins_title));
        s.maxHeightRatio(0.9f);
        s.subtitle(I18n.s(R.string.p34_plugins_subtitle));

        LinearLayout body = s.body();
        body.setPadding(0, 0, 0, Ui.dpi(a, 22));

        String pageUrl = "";
        BrowserTab tab = a.currentTab();
        if (tab != null && !tab.isHome && tab.url != null) pageUrl = tab.url;
        Source source = new Source(a.getApplicationContext(), pageUrl);
        PluginPanelBinding[] binding = new PluginPanelBinding[1];
        binding[0] = new PluginPanelBinding(a, t, pageUrl, AppExecutors.single(), AppExecutors::main,
                source, () -> s.isShown() && !a.isFinishing() && !a.isDestroyed()
                        && s.overlayView().isAttachedToWindow(),
                plugin -> pluginRow(a, t, s, plugin, binding[0], source), state -> {
                    if (state.message != null) a.toast(state.message);
                    if (state.reload) a.reload();
                });
        s.onDismissing(binding[0]::close);
        s.overlayView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {}
            @Override public void onViewDetachedFromWindow(View view) { binding[0].close(); }
        });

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
        col.addView(binding[0].count);
        col.addView(binding[0].subtitle);
        head.addView(col, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        status.addView(head);

        LinearLayout actions = Ui.row(a);
        actions.setPadding(0, Ui.dpi(a, 14), 0, 0);
        actions.addView(pill(a, t, I18n.s(R.string.p34_plugins_install), 0xFFFFFFFF, t.accent, v -> {
            if (!binding[0].isActive()) return;
            s.dismiss();
            a.postDelayed(() -> {
                if (!a.isFinishing() && !a.isDestroyed()) a.installPluginPackage();
            }, 160);
        }));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gap.leftMargin = Ui.dpi(a, 10);
        actions.addView(pill(a, t, I18n.s(R.string.p34_plugins_reload), 0x33FFFFFF, 0xFFFFFFFF, v -> {
            if (!binding[0].isActive()) return;
            s.dismiss();
            a.postDelayed(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                a.reload();
                a.toast(I18n.s(R.string.p34_plugins_reloaded));
            }, 160);
        }), gap);
        status.addView(actions);
        body.addView(status);

        // 列表
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_plugins_installed), null, null));
        LinearLayout card = Widgets.card(a, t);
        margin(card, 16, 0, 16, 0);
        card.addView(binding[0].list);
        body.addView(card);

        // 写法说明
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_plugins_authoring), null, null));
        LinearLayout doc = Widgets.card(a, t);
        margin(doc, 16, 0, 16, 0);
        doc.setPadding(Ui.dpi(a, 18), Ui.dpi(a, 14), Ui.dpi(a, 18), Ui.dpi(a, 14));
        String code = "manifest.json\n"
                + "{\n"
                + "  \"id\": \"my-plugin\",\n"
                + "  \"name\": \"" + I18n.s(R.string.sx_plugins_example_name) + "\",\n"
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
        TextView tip = Ui.text(a, I18n.s(R.string.p34_plugins_api_help),
                11f, t.textTertiary);
        tip.setPadding(0, Ui.dpi(a, 10), 0, 0);
        tip.setLineSpacing(Ui.dp(a, 3), 1f);
        doc.addView(tip);
        body.addView(doc);

        s.show();
        binding[0].refresh();
    }

    /** App context and worker-owned feedback only: never retains an Activity or View. */
    private static final class Source implements ListQueryOwner.Source<PluginPanelBinding.State> {
        final Context app;
        final String pageUrl;
        String message;
        boolean reload;
        Source(Context app, String pageUrl) { this.app = app; this.pageUrl = pageUrl; }
        @Override public PluginPanelBinding.State query(String ignored) {
            List<Plugin> plugins = PluginStore.list(app);
            int matches = 0;
            for (Plugin plugin : plugins) {
                if (plugin.enabled && plugin.manifest.matches(pageUrl)) matches++;
            }
            PluginPanelBinding.State result = new PluginPanelBinding.State(plugins, matches, message, reload);
            message = null;
            reload = false;
            return result;
        }
        void enable(String id, String name, boolean enabled) {
            try {
                PluginStore.setEnabled(app, id, enabled);
                message = I18n.s(enabled ? R.string.p34_plugins_enabled_named
                        : R.string.p34_plugins_disabled_named, name);
                reload = enabled;
            } catch (RuntimeException failure) {
                com.mica.browser.app.Logs.w("plugin", "Plugin toggle failed", failure);
                message = I18n.s(R.string.settings_plugins_error);
                reload = false;
            }
        }
    }

    private static View pluginRow(MainActivity a, Theme t, Sheet s, Plugin p,
            PluginPanelBinding binding, Source source) {
        Widgets.Toggle tg = new Widgets.Toggle(a)
                .colors(t.accent, t.dark ? 0x33FFFFFF : 0x22000000, 0xFFFFFFFF)
                .checked(p.enabled)
                .label(I18n.s(p.enabled ? R.string.p34_plugins_disable_named : R.string.p34_plugins_enable_named, p.displayName()));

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
        col.addView(Ui.ellipsize(Ui.text(a, p.displayName(), 15f, t.textPrimary)));
        TextView meta = Ui.ellipsize(Ui.text(a, p.subtitle(), 11.5f, t.textTertiary));
        meta.setPadding(0, Ui.dpi(a, 2), 0, 0);
        col.addView(meta);

        TextView perm = Ui.text(a, I18n.s(p.manifest.permissionsDeclared() ? R.string.p34_plugins_permissions
                        : R.string.p34_plugins_permissions_undeclared, p.permissionSummary()),
                11.5f, t.textSecondary);
        perm.setPadding(0, Ui.dpi(a, 3), 0, 0);
        perm.setLineSpacing(Ui.dp(a, 1.5f), 1f);
        col.addView(perm);

        if (p.displayDescription() != null && !p.displayDescription().isEmpty()) {
            TextView desc = Ui.text(a, p.displayDescription(), 11.5f, t.textTertiary);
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
            if (!binding.isActive() || !row.isEnabled()) return;
            boolean next = !tg.isChecked();
            // Keep persisted state authoritative; refresh replaces this row after the write.
            row.setEnabled(false);
            String id = p.id();
            String name = p.displayName();
            binding.mutate(() -> source.enable(id, name, next));
        });
        tg.setOnClickListener(v -> row.performClick());
        row.setOnLongClickListener(v -> {
            if (!binding.isActive()) return true;
            confirmDelete(a, t, s, p);
            return true;
        });
        Ui.addRipple(row, Ui.round(0x00000000, Ui.dpi(a, 14)),
                t.dark ? 0x18FFFFFF : 0x0D000000);
        return row;
    }

    private static void confirmDelete(MainActivity a, Theme t, Sheet old, Plugin p) {
        String pluginId = p.id();
        String msg = I18n.s(p.builtin() ? R.string.p34_plugins_confirm_disable_builtin
                : R.string.p34_plugins_confirm_delete, p.displayName());
        old.dismiss();
        a.postDelayed(() -> {
            if (a.isFinishing() || a.isDestroyed()) return;
            Sheet c = new Sheet(a, t);
            Context app = a.getApplicationContext();
            PluginStore.Result[] result = new PluginStore.Result[1];
            ListQueryOwner<PluginStore.Result> owner = new ListQueryOwner<>(
                    AppExecutors.single(), AppExecutors::main, ignored -> result[0],
                    () -> c.isShown() && !a.isFinishing() && !a.isDestroyed()
                            && c.overlayView().isAttachedToWindow(), r -> {
                        // Store's normal-delete success message incorrectly says installed.
                        // Builtin deletion intentionally returns fail with a successful-disable message.
                        if (!r.ok) a.toast(r.message);
                        c.dismiss();
                        a.postDelayed(() -> {
                            if (!a.isFinishing() && !a.isDestroyed()) a.openPlugins();
                        }, 150);
                    }, error -> {
                        com.mica.browser.app.Logs.w("plugin", "Plugin deletion failed", error);
                        a.toast(I18n.s(R.string.settings_plugins_error));
                        c.dismiss();
                    });
            c.onDismissing(owner::close);
            c.overlayView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) {}
                @Override public void onViewDetachedFromWindow(View view) { owner.close(); }
            });
            c.title(p.builtin() ? I18n.s(R.string.p34_plugins_disable_title) : I18n.s(R.string.p34_plugins_delete_title));
            LinearLayout body = c.body();
            body.setPadding(Ui.dpi(a, 22), Ui.dpi(a, 4), Ui.dpi(a, 22), Ui.dpi(a, 10));
            TextView tv = Ui.text(a, msg, 13.5f, t.textSecondary);
            tv.setLineSpacing(Ui.dp(a, 3), 1f);
            body.addView(tv);

            LinearLayout actions = Ui.row(a);
            actions.setPadding(0, Ui.dpi(a, 18), 0, Ui.dpi(a, 8));
            TextView cancel = pill(a, t, I18n.s(R.string.p34_plugins_cancel), t.dark ? 0x1AFFFFFF : 0x0F000000,
                    t.textPrimary, v -> c.dismiss());
            cancel.setGravity(Gravity.CENTER);
            actions.addView(cancel, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            TextView ok = pill(a, t, p.builtin() ? I18n.s(R.string.p34_plugins_disable) : I18n.s(R.string.p34_plugins_delete), 0xFFFF5B5B, 0xFFFFFFFF, v -> {
                if (!owner.isActive() || !v.isEnabled()) return;
                v.setEnabled(false);
                owner.mutate(() -> {
                    synchronized (PluginStore.class) {
                        Plugin fresh = PluginStore.find(app, pluginId);
                        result[0] = PluginStore.delete(app, fresh);
                    }
                });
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
}
