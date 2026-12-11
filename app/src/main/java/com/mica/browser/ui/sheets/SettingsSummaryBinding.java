package com.mica.browser.ui.sheets;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.app.Logs;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Widgets;

import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** One read-only summary. Navigation belongs to the row, never to its query state. */
final class SettingsSummaryBinding<T> {
    final LinearLayout row;
    final TextView summary;
    private final ListQueryOwner<T> owner;
    private View lifetime;
    private final View.OnAttachStateChangeListener detach;

    SettingsSummaryBinding(Context context, Theme theme, int icon, String title,
            String loading, String errorText, View trailing, View.OnClickListener navigation,
            View lifetime, BooleanSupplier visible, Executor worker, Executor main,
            ListQueryOwner.Source<T> source, Function<T, String> format) {
        row = Widgets.row(context, theme, icon, title, loading, trailing, navigation);
        // Widgets.row's text column follows its optional icon; loading is deliberately nonempty.
        summary = (TextView) ((LinearLayout) row.getChildAt(icon == 0 ? 0 : 1)).getChildAt(1);
        TextView target = summary;
        owner = new ListQueryOwner<>(worker, main, source, visible,
                result -> target.setText(format.apply(result)), error -> {
                    Logs.w("settings", "Summary query failed: " + title, error);
                    target.setText(errorText);
                });
        this.lifetime = lifetime;
        detach = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {}
            @Override public void onViewDetachedFromWindow(View view) { close(); }
        };
        lifetime.addOnAttachStateChangeListener(detach);
    }

    void refresh() { owner.query(""); }

    void close() {
        owner.close(); // Releases all View/Activity callbacks even if the source is already running.
        if (lifetime != null) {
            lifetime.removeOnAttachStateChangeListener(detach);
            lifetime = null;
        }
    }
}
