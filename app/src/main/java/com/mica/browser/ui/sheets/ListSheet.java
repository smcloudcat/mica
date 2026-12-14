package com.mica.browser.ui.sheets;

import com.mica.browser.app.Logs;
import com.mica.browser.app.AppExecutors;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.data.Db;
import com.mica.browser.search.SearchEngines;
import com.mica.browser.ui.IconView;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 历史 / 书签 / 下载 列表。 */
public final class ListSheet {

    public interface ItemCallback {
        void onSelect(int index);
    }

    private ListSheet() {}

    public static void showHistory(MainActivity a, Theme t) {
        showList(a, t, true, null);
    }

    public static void showBookmarks(MainActivity a, Theme t) {
        showList(a, t, false, null);
    }

    private static void showList(MainActivity a, Theme t, boolean history, String initialFilter) {
        Sheet s = new Sheet(a, t);
        s.title(history ? I18n.s(R.string.list_history_title) : I18n.s(R.string.menu_bookmarks));
        s.maxHeightRatio(0.86f);

        LinearLayout body = s.body();
        body.setPadding(0, 0, 0, Ui.dpi(a, 20));

        LinearLayout searchWrap = new LinearLayout(a);
        searchWrap.setOrientation(LinearLayout.HORIZONTAL);
        searchWrap.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable sbg = Ui.roundStroke(t.dark ? 0x1FFFFFFF : 0x0F000000,
                Ui.dpi(a, 18), t.dark ? 0x22FFFFFF : 0x14000000, Ui.dp(a, 0.8f));
        searchWrap.setBackground(sbg);
        searchWrap.setPadding(Ui.dpi(a, 14), 0, Ui.dpi(a, 14), 0);
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(a, 44));
        swlp.setMargins(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), Ui.dpi(a, 10));
        body.addView(searchWrap, swlp);

        IconView si = new IconView(a, Icons.SEARCH, t.textTertiary);
        searchWrap.addView(si, new LinearLayout.LayoutParams(Ui.dpi(a, 17), Ui.dpi(a, 17)));
        EditText q = new EditText(a);
        q.setBackground(null);
        q.setHint(history ? I18n.s(R.string.list_search_history)
                : I18n.s(R.string.list_search_bookmarks));
        q.setSingleLine(true);
        q.setTextSize(14f);
        q.setTextColor(t.textPrimary);
        q.setHintTextColor(t.textTertiary);
        q.setPadding(Ui.dpi(a, 10), 0, 0, 0);
        if (initialFilter != null) q.setText(initialFilter);
        searchWrap.addView(q, Ui.lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));

        LinearLayout listWrap = Ui.column(a);
        body.addView(listWrap);

        Context app = a.getApplicationContext();
        @SuppressWarnings("unchecked")
        ListQueryOwner<List<Db.Item>>[] owner = new ListQueryOwner[1];
        owner[0] = new ListQueryOwner<>(AppExecutors.single(), AppExecutors::main,
                filter -> history ? Db.get(app).history(300, filter)
                        : Db.get(app).bookmarks(filter),
                () -> s.isShown() && !a.isFinishing() && !a.isDestroyed()
                        && s.overlayView().isAttachedToWindow(), items -> {
            listWrap.removeAllViews();
            if (items.isEmpty()) {
                LinearLayout empty = Ui.column(a);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(0, Ui.dpi(a, 40), 0, Ui.dpi(a, 30));
                IconView ic = new IconView(a, history ? Icons.CLOCK : Icons.STAR, t.textTertiary);
                ic.setLayoutParams(new LinearLayout.LayoutParams(Ui.dpi(a, 30), Ui.dpi(a, 30)));
                empty.addView(ic);
                TextView tv = Ui.text(a, history ? I18n.s(R.string.list_empty_history)
                        : I18n.s(R.string.list_empty_bookmarks), 13f, t.textSecondary);
                tv.setPadding(0, Ui.dpi(a, 10), 0, 0);
                empty.addView(tv);
                listWrap.addView(empty);
                return;
            }
            LinearLayout card = Widgets.card(a, t);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.setMargins(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), 0);
            card.setLayoutParams(clp);
            for (int i = 0; i < items.size(); i++) {
                Db.Item it = items.get(i);
                final String url = it.url;
                final String title = it.title;
                View row = Widgets.row(a, t, history ? Icons.CLOCK : Icons.STAR,
                        title == null || title.isEmpty() ? SearchEngines.pretty(url) : title,
                        SearchEngines.pretty(url) + (history ? " · " + time(it.ts) : ""),
                        null, v -> {
                            if (!owner[0].isActive()) return;
                            s.dismiss();
                            a.postDelayed(() -> {
                                if (!a.isFinishing() && !a.isDestroyed()) a.loadUrl(url);
                            }, 200);
                        });
                row.setOnLongClickListener(v -> {
                    if (!owner[0].isActive()) return true;
                    showActions(a, t, new String[]{history ? I18n.s(R.string.list_delete_record)
                            : I18n.s(R.string.list_delete_bookmark),
                            I18n.s(R.string.list_copy_link)}, idx -> {
                        if (!owner[0].isActive()) return;
                        if (idx == 0) {
                            owner[0].mutate(() -> {
                                if (history) Db.get(app).deleteHistory(url);
                                else Db.get(app).removeBookmark(url);
                            });
                        } else {
                            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                                    a.getSystemService(Context.CLIPBOARD_SERVICE);
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("url", url));
                            a.toast(I18n.s(R.string.common_copied));
                        }
                    });
                    return true;
                });
                card.addView(row);
                if (i < items.size() - 1) card.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
            }
            listWrap.addView(card);
        }, error -> Logs.w("list", "List query or mutation failed", error));
        s.onDismiss(owner[0]::close);
        s.overlayView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {}
            @Override public void onViewDetachedFromWindow(View view) { owner[0].close(); }
        });
        Runnable reload = () -> {
            String filter = q.getText().toString().trim();
            owner[0].query(filter.isEmpty() ? null : filter);
        };
        q.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s2, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s2, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s2) {
                reload.run();
            }
        });

        if (history) {
            TextView clear = Ui.text(a, I18n.s(R.string.list_clear_all), 12.5f, t.danger);
            clear.setGravity(Gravity.CENTER);
            clear.setPadding(0, Ui.dpi(a, 16), 0, Ui.dpi(a, 8));
            clear.setOnClickListener(v -> PromptSheet.confirm(a, t, I18n.s(R.string.list_clear_title),
                    I18n.s(R.string.list_clear_body),
                    I18n.s(R.string.common_clear), () -> {
                // Pending-history invalidation starts when this worker acquires Db's
                // mutation lock, not when the confirmation button was pressed.
                owner[0].mutate(() -> {
                    // Retain the undo stack if the checked SQLite transaction fails.
                    Db.get(app).clearHistoryChecked();
                    com.mica.browser.browser.TabManager.clearRecentlyClosedAfterHistoryClear();
                });
            }));
            body.addView(clear);
        }
        s.show();
        reload.run();
    }

    public static void showDownloads(MainActivity a, Theme t) {
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        showDownloads(a, t, new Sheet(a, t), AppExecutors.io(), DownloadListSource.checkedMain(main::post),
                new DownloadListSource(a.getApplicationContext()), () -> {
                    // Preserve the system-downloads action, only after an explicit active-row tap.
                    try {
                        android.content.Intent intent = new android.content.Intent(
                                DownloadManager.ACTION_VIEW_DOWNLOADS);
                        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                        a.startActivity(intent);
                    } catch (RuntimeException error) {
                        Logs.w("list", "Cannot open downloads", error);
                        a.toast(I18n.s(R.string.list_downloads_open_failed));
                    }
                });
    }

    /** Shared production binding; tests supply only fake data and a non-launching click action. */
    static Sheet showDownloads(Activity a, Theme t, Sheet s, java.util.concurrent.Executor worker,
            java.util.concurrent.Executor main,
            ListQueryOwner.Source<List<DownloadListSource.Item>> source, Runnable openDownloads) {
        s.title(I18n.s(R.string.menu_downloads));
        s.maxHeightRatio(0.84f);
        LinearLayout body = s.body();
        body.setPadding(0, 0, 0, Ui.dpi(a, 20));

        LinearLayout card = Widgets.card(a, t);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(Ui.dpi(a, 16), Ui.dpi(a, 6), Ui.dpi(a, 16), 0);
        card.setLayoutParams(clp);

        TextView loading = Ui.text(a, I18n.s(R.string.list_downloads_loading), 13f, t.textSecondary);
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(0, Ui.dpi(a, 40), 0, Ui.dpi(a, 40));
        body.addView(loading);

        @SuppressWarnings("unchecked")
        ListQueryOwner<List<DownloadListSource.Item>>[] owner = new ListQueryOwner[1];
        owner[0] = new ListQueryOwner<>(worker, main, source,
                () -> s.isShown() && !a.isFinishing() && !a.isDestroyed()
                        && s.overlayView().isAttachedToWindow(), items -> {
            body.removeAllViews();
            card.removeAllViews();
            if (items.isEmpty()) {
                LinearLayout empty = Ui.column(a);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(0, Ui.dpi(a, 40), 0, Ui.dpi(a, 40));
                IconView ic = new IconView(a, Icons.DOWNLOAD, t.textTertiary);
                ic.setLayoutParams(new LinearLayout.LayoutParams(Ui.dpi(a, 30), Ui.dpi(a, 30)));
                empty.addView(ic);
                TextView tv = Ui.text(a, I18n.s(R.string.list_empty_downloads), 13f, t.textSecondary);
                tv.setPadding(0, Ui.dpi(a, 10), 0, 0);
                empty.addView(tv);
                body.addView(empty);
                return;
            }
            for (DownloadListSource.Item item : items) {
                String statusText = item.status == DownloadManager.STATUS_SUCCESSFUL
                        ? I18n.s(R.string.list_dl_done)
                        : item.status == DownloadManager.STATUS_RUNNING
                        ? (item.total > 0 ? (long) (item.done * 100.0 / item.total) + "%"
                        : I18n.s(R.string.list_dl_running))
                        : item.status == DownloadManager.STATUS_FAILED
                        ? I18n.s(R.string.list_dl_failed)
                        : I18n.s(R.string.list_dl_pending);
                String sizeText = item.total > 0 ? human(item.total) : "";
                View row = Widgets.row(a, t, Icons.DOWNLOAD, item.title,
                        statusText + (sizeText.isEmpty() ? "" : " · " + sizeText), null, v -> {
                    if (!owner[0].isActive()) return;
                    openDownloads.run();
                });
                card.addView(row);
                card.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
            }
            body.addView(card);
        }, error -> {
            Logs.w("list", "Download list query failed", error);
            body.removeAllViews();
            TextView failed = Ui.text(a, I18n.s(R.string.list_downloads_load_failed),
                    13f, t.textSecondary);
            failed.setGravity(Gravity.CENTER);
            failed.setPadding(0, Ui.dpi(a, 40), 0, Ui.dpi(a, 40));
            body.addView(failed);
        });
        s.onDismiss(owner[0]::close);
        s.overlayView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {}
            @Override public void onViewDetachedFromWindow(View view) { owner[0].close(); }
        });
        s.show();
        owner[0].query(null);
        return s;
    }

    public static void showActions(Activity a, Theme t, String[] items, ItemCallback cb) {
        actions(a, t, items, cb).show();
    }

    public static Sheet actions(Activity a, Theme t, String[] items, ItemCallback cb) {
        Sheet s = new Sheet(a, t);
        s.title(I18n.s(R.string.list_actions));
        LinearLayout body = s.body();
        body.setPadding(0, 0, 0, Ui.dpi(a, 16));
        LinearLayout card = Widgets.card(a, t);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), 0);
        card.setLayoutParams(clp);
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            TextView tv = Ui.text(a, items[i], 15f, t.textPrimary);
            tv.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 15), Ui.dpi(a, 20), Ui.dpi(a, 15));
            tv.setOnClickListener(v -> {
                s.dismiss();
                // 等面板收起的动画走完再执行，避免动作直接把面板撕掉
                a.getWindow().getDecorView().postDelayed(() -> cb.onSelect(idx), 200);
            });
            GradientDrawable rb = Ui.round(0x00000000, Ui.dpi(a, 14));
            Ui.addRipple(tv, rb, t.dark ? 0x22FFFFFF : 0x14000000);
            card.addView(tv);
            if (i < items.length - 1) card.addView(Ui.divider(a, t.divider, Ui.dpi(a, 20)));
        }
        body.addView(card);
        return s;
    }

    private static String time(long ts) {
        if (ts <= 0) return "";
        long now = System.currentTimeMillis();
        if (now - ts < 86400000L) {
            return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(ts));
        }
        return new SimpleDateFormat("MM-dd", Locale.getDefault()).format(new Date(ts));
    }

    private static String human(long bytes) {
        if (bytes < 1024) return bytes + "B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1fKB", bytes / 1024f);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1fMB", bytes / 1048576f);
        return String.format(Locale.US, "%.2fGB", bytes / 1073741824f);
    }

    private static View spacer(MainActivity a, int h) {
        View v = new View(a);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, Ui.dpi(a, h)));
        return v;
    }
}
