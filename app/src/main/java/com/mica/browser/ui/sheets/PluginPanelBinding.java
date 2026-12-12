package com.mica.browser.ui.sheets;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.plugin.Plugin;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/** Real panel binding. Only the source and accepted storage operations run on the worker. */
final class PluginPanelBinding {
    static final class State {
        final List<Plugin> plugins;
        final int matches;
        final String message;
        final boolean reload;
        State(List<Plugin> plugins, int matches, String message, boolean reload) {
            this.plugins = plugins;
            this.matches = matches;
            this.message = message;
            this.reload = reload;
        }
    }

    final TextView count;
    final TextView subtitle;
    final LinearLayout list;
    private final ListQueryOwner<State> owner;
    private boolean mutating;

    PluginPanelBinding(Context c, Theme t, String pageUrl, Executor worker, Executor main,
            ListQueryOwner.Source<State> source, BooleanSupplier visible,
            Function<Plugin, View> row, Consumer<State> effect) {
        count = Ui.boldText(c, I18n.s(R.string.settings_plugins_loading), 16f, 0xFFFFFFFF);
        subtitle = Ui.ellipsize(Ui.text(c, I18n.s(R.string.p34_plugins_auto_apply), 11.5f, 0xCCFFFFFF));
        list = Ui.column(c);
        owner = new ListQueryOwner<>(worker, main, source, visible, state -> {
            mutating = false;
            count.setText(I18n.s(R.string.p34_plugins_count, state.plugins.size()));
            String shortUrl = pageUrl.replace("https://", "").replace("http://", "");
            if (shortUrl.length() > 42) shortUrl = shortUrl.substring(0, 42) + "…";
            subtitle.setText(pageUrl.isEmpty() ? I18n.s(R.string.p34_plugins_auto_apply)
                    : I18n.s(R.string.p34_plugins_page_matches, state.matches, shortUrl));
            list.removeAllViews();
            if (state.plugins.isEmpty()) {
                TextView empty = Ui.text(c, I18n.s(R.string.p34_plugins_empty), 12.5f, t.textSecondary);
                empty.setPadding(Ui.dpi(c, 18), Ui.dpi(c, 16), Ui.dpi(c, 18), Ui.dpi(c, 16));
                list.addView(empty);
            } else {
                for (int i = 0; i < state.plugins.size(); i++) {
                    list.addView(row.apply(state.plugins.get(i)));
                    if (i < state.plugins.size() - 1) list.addView(Ui.divider(c, t.divider, Ui.dpi(c, 16)));
                }
            }
            effect.accept(state);
        }, error -> {
            com.mica.browser.app.Logs.w("plugin", "Plugin panel operation failed", error);
            mutating = false;
            count.setText(I18n.s(R.string.settings_plugins_error));
            for (int i = 0; i < list.getChildCount(); i++) list.getChildAt(i).setEnabled(true);
        });
    }

    void refresh() { owner.query(null); }
    boolean isActive() { return owner.isActive() && !mutating; }
    void mutate(Runnable operation) {
        if (!isActive()) return;
        mutating = true;
        owner.mutate(operation);
    }
    void close() { owner.close(); }
}
