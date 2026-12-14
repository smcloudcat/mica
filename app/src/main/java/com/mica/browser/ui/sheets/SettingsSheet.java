package com.mica.browser.ui.sheets;

import android.content.Context;
import com.mica.browser.app.AppExecutors;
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
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.settings_section_look), null, null));
        LinearLayout card1 = Widgets.card(a, t);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = Ui.dpi(a, 16);
        clp.rightMargin = Ui.dpi(a, 16);
        card1.setLayoutParams(clp);
        body.addView(card1);

        LinearLayout themeRow = Ui.column(a);
        themeRow.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 14), Ui.dpi(a, 20), Ui.dpi(a, 14));
        TextView tl = Ui.text(a, I18n.s(R.string.settings_theme), 14f, t.textPrimary);
        themeRow.addView(tl);
        LinearLayout chips = Ui.row(a);
        chips.setPadding(0, Ui.dpi(a, 10), 0, 0);
        int cur = Prefs.theme(a);
        chips.addView(chip(a, t, I18n.s(R.string.common_follow_system), cur == 0, v -> {
            Prefs.setTheme(a, 0);
            a.recreate();
        }), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        chips.addView(chip(a, t, I18n.s(R.string.settings_theme_light), cur == 1, v -> {
            Prefs.setTheme(a, 1);
            a.recreate();
        }), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        chips.addView(chip(a, t, I18n.s(R.string.settings_theme_dark), cur == 2, v -> {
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
        langChips.addView(chip(a, t, I18n.s(R.string.common_follow_system),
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
        fontHead.addView(Ui.text(a, I18n.s(R.string.settings_font_size), 14f, t.textPrimary), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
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
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.settings_section_search), null, null));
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
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.settings_section_browse), null, null));
        LinearLayout card3 = Widgets.card(a, t);
        card3.setLayoutParams(copyOf(clp));
        body.addView(card3);
        card3.addView(switchRow(a, t, Icons.BOLT, I18n.s(R.string.settings_js), I18n.s(R.string.settings_js_sub),
                Prefs.javascript(a), v -> {
                    Prefs.setJavascript(a, v);
                    a.applyWebSettings();
                    a.reload();
                }));
        card3.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card3.addView(switchRow(a, t, Icons.DESKTOP, I18n.s(R.string.settings_desktop), I18n.s(R.string.settings_desktop_sub),
                Prefs.desktopMode(a), v -> {
                    Prefs.setDesktopMode(a, v);
                    a.applyWebSettings();
                    a.reload();
                }));
        card3.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card3.addView(Widgets.row(a, t, Icons.MOON, I18n.s(R.string.settings_night), nightSummary(a),
                chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(a::openNight, 130);
                }));
        card3.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card3.addView(Widgets.row(a, t, Icons.SHIELD, I18n.s(R.string.settings_adblock), adblockSummary(a),
                chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(a::openAdBlock, 130);
                }));
        card3.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card3.addView(switchRow(a, t, Icons.IMAGE, I18n.s(R.string.settings_no_image), I18n.s(R.string.settings_no_image_sub),
                Prefs.imageBlock(a), v -> {
                    Prefs.setImageBlock(a, v);
                    a.applyWebSettings();
                    a.reload();
                }));
        card3.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card3.addView(switchRow(a, t, Icons.CHEVRON_UP, I18n.s(R.string.settings_hide_bars), I18n.s(R.string.settings_hide_bars_sub),
                Prefs.gestureHide(a), v -> Prefs.setGestureHide(a, v)));

        // ---------------- 网络
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.settings_section_network), null, null));
        LinearLayout card4 = Widgets.card(a, t);
        card4.setLayoutParams(copyOf(clp));
        body.addView(card4);
        String dnsSub = DnsState.running
                ? I18n.s(R.string.settings_dns_running, DnsState.label)
                : I18n.s(R.string.common_disabled);
        card4.addView(Widgets.row(a, t, Icons.DNS, I18n.s(R.string.settings_dns), dnsSub, chevron(a, t), v -> {
            s.dismiss();
            a.postDelayed(a::openDns, 130);
        }));
        card4.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        String proxySub = ProxyManager.active != null
                ? I18n.s(R.string.settings_proxy_on, ProxyManager.active.name)
                : I18n.s(R.string.common_disabled);
        card4.addView(Widgets.row(a, t, Icons.PROXY, I18n.s(R.string.settings_proxy), proxySub, chevron(a, t), v -> {
            s.dismiss();
            a.postDelayed(a::openProxy, 130);
        }));
        card4.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card4.addView(Widgets.row(a, t, Icons.SHIELD, I18n.s(R.string.tun_title),
                com.mica.browser.net.TunCoordinator.statusText(), chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(a::openTun, 130);
                }));
        card4.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card4.addView(Widgets.row(a, t, Icons.REFRESH, I18n.s(R.string.sync_title),
                I18n.s(R.string.sync_entry), chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(() -> SyncSheet.show(a, t), 130);
                }));

        // ---------------- 隐私
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.settings_section_privacy), null, null));
        LinearLayout card5 = Widgets.card(a, t);
        card5.setLayoutParams(copyOf(clp));
        body.addView(card5);
        Context app = a.getApplicationContext();
        LinearLayout historyRow = Ui.row(a);
        historyRow.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 11), Ui.dpi(a, 16), Ui.dpi(a, 11));
        IconView historyIcon = new IconView(a, Icons.TRASH, t.textSecondary);
        LinearLayout.LayoutParams historyIconLp = Ui.lp(Ui.dpi(a, 34), Ui.dpi(a, 34));
        historyIconLp.rightMargin = Ui.dpi(a, 14);
        historyRow.addView(historyIcon, historyIconLp);
        LinearLayout historyText = Ui.column(a);
        historyText.addView(Ui.text(a, I18n.s(R.string.settings_clear_history), 15f, t.textPrimary));
        TextView historySummary = Ui.text(a, I18n.s(R.string.settings_history_loading), 12f, t.textSecondary);
        historySummary.setPadding(0, Ui.dpi(a, 2), 0, 0);
        historyText.addView(historySummary);
        historyRow.addView(historyText, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        android.os.Handler historyMain = new android.os.Handler(android.os.Looper.getMainLooper());
        SettingsHistoryOwner historyOwner = new SettingsHistoryOwner(AppExecutors.single(),
                job -> {
                    if (!historyMain.post(job)) {
                        throw new java.util.concurrent.RejectedExecutionException("Main looper stopped");
                    }
                }, new SettingsHistoryOwner.Source() {
                    @Override public int count() { return Db.get(app).historyCountChecked(); }
                    @Override public void clear() {
                        // Clear's linearization point is worker acquisition of Db's mutation lock,
                        // not this panel's confirmation click. New visits after it may remain.
                        Db.get(app).clearHistoryChecked();
                        com.mica.browser.browser.TabManager.clearRecentlyClosedAfterHistoryClear();
                    }
                }, () -> s.isShown() && !a.isFinishing() && !a.isDestroyed()
                        && s.overlayView().isAttachedToWindow(), (count, cleared) -> {
                    historySummary.setText(I18n.quantity(R.plurals.settings_history_count, count, count));
                    if (cleared) a.toast(I18n.s(R.string.settings_history_cleared));
                }, error -> {
                    Logs.w("settings", "History operation failed", error);
                    historySummary.setText(I18n.s(R.string.settings_history_error));
                    a.toast(I18n.s(R.string.settings_history_error));
                }, error -> Logs.w("settings", "History result delivery rejected", error));
        s.overlayView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {}
            @Override public void onViewDetachedFromWindow(View view) { historyOwner.close(); }
        });
        Ui.addRipple(historyRow, Ui.round(0x00000000, Ui.dpi(a, 14)),
                t.dark ? 0x22FFFFFF : 0x14000000);
        card5.addView(historyRow);
        bindHistoryConfirmation(a, t, card5, historyRow, historySummary, historyOwner);
        card5.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card5.addView(Widgets.row(a, t, Icons.CLOSE, I18n.s(R.string.settings_clear_cookies), null, null,
                v -> PromptSheet.confirm(a, t, I18n.s(R.string.settings_clear_cookies_title),
                        I18n.s(R.string.settings_clear_cookies_msg),
                        I18n.s(R.string.settings_clear), () -> {
                    CookieManager.getInstance().removeAllCookies(null);
                    CookieManager.getInstance().flush();
                    WebStorage.getInstance().deleteAllData();
                    a.toast(I18n.s(R.string.settings_cleared));
                })));

        // ---------------- 高级
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.settings_section_advanced), null, null));
        LinearLayout card7 = Widgets.card(a, t);
        card7.setLayoutParams(copyOf(clp));
        body.addView(card7);
        SettingsSummaryBinding<Integer> pluginSummary = new SettingsSummaryBinding<>(a, t,
                Icons.PUZZLE, I18n.s(R.string.settings_plugins),
                I18n.s(R.string.settings_plugins_loading), I18n.s(R.string.settings_plugins_error),
                chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(a::openPlugins, 130);
                }, s.overlayView(), () -> s.isShown() && !a.isFinishing() && !a.isDestroyed()
                        && s.overlayView().isAttachedToWindow(), AppExecutors.single(),
                job -> {
                    if (!historyMain.post(job)) {
                        throw new java.util.concurrent.RejectedExecutionException("Main looper stopped");
                    }
                }, filter -> {
                    try {
                        return PluginStore.countChecked(app);
                    } catch (java.io.IOException error) {
                        throw new java.io.UncheckedIOException(error);
                    }
                },
                count -> I18n.s(R.string.settings_plugins_count, count));
        card7.addView(pluginSummary.row);
        card7.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        card7.addView(switchRow(a, t, Icons.CODE, I18n.s(R.string.settings_dev),
                I18n.s(R.string.settings_dev_sub), Prefs.devMode(a), v -> {
                    Prefs.setDevMode(a, v);
                    a.toast(I18n.s(v ? R.string.settings_dev_on : R.string.settings_dev_off));
                }));

        // ---------------- 关于
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.settings_section_about), null, null));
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
        names.addView(Ui.boldText(a, I18n.s(R.string.settings_about_name), 15f, t.textPrimary));
        names.addView(Ui.text(a, I18n.s(R.string.settings_about_version,
                com.mica.browser.update.UpdateChecker.currentVersion(a)), 11.5f, t.textTertiary));
        brand.addView(names);
        about.addView(brand);
        TextView desc = Ui.text(a,
                I18n.s(R.string.settings_about_tagline),
                12f, t.textSecondary);
        desc.setPadding(0, Ui.dpi(a, 12), 0, 0);
        desc.setLineSpacing(Ui.dp(a, 3), 1f);
        about.addView(desc);
        card6.addView(about);
        card6.addView(Ui.divider(a, t.divider, Ui.dpi(a, 20)));
        card6.addView(Widgets.row(a, t, Icons.REFRESH, I18n.s(R.string.settings_update),
                I18n.s(R.string.settings_update_sub,
                        com.mica.browser.update.UpdateChecker.currentVersion(a)),
                chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(a::checkUpdate, 130);
                }));
        card6.addView(Ui.divider(a, t.divider, Ui.dpi(a, 20)));
        card6.addView(switchRow(a, t, Icons.DOWNLOAD, I18n.s(R.string.settings_update_auto),
                I18n.s(R.string.settings_update_auto_sub), Prefs.autoUpdate(a), v -> {
                    Prefs.setAutoUpdate(a, v);
                    if (v) {
                        com.mica.browser.update.UpdateScheduler.markChecked(a);
                        requestNotifyPermission(a);
                    } else {
                        com.mica.browser.update.UpdateScheduler.cancel(a);
                    }
                    a.toast(I18n.s(v ? R.string.settings_update_auto_on : R.string.settings_update_auto_off));
                }));
        card6.addView(Ui.divider(a, t.divider, Ui.dpi(a, 20)));
        card6.addView(Widgets.row(a, t, Icons.DOWNLOAD, I18n.s(R.string.extdl_settings_entry),
                extdlSummary(a), chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(() -> ExternalDownloadSheet.show(a, t), 130);
                }));
        card6.addView(Ui.divider(a, t.divider, Ui.dpi(a, 20)));
        card6.addView(Widgets.row(a, t, Icons.STAR, I18n.s(R.string.settings_license), "MIT License",
                chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(() -> a.loadUrlInNewTab(
                            "https://github.com/smcloudcat/mica/blob/main/LICENSE"), 130);
                }));
        card6.addView(Ui.divider(a, t.divider, Ui.dpi(a, 20)));
        SettingsSummaryBinding<com.mica.browser.app.CrashLog.Snapshot> crashSummary =
                new SettingsSummaryBinding<>(a, t, Icons.TERMINAL, I18n.s(R.string.settings_crash),
                I18n.s(R.string.settings_crash_loading), I18n.s(R.string.settings_crash_error),
                chevron(a, t), v -> {
                    s.dismiss();
                    a.postDelayed(a::openCrash, 130);
                }, s.overlayView(), () -> s.isShown() && !a.isFinishing() && !a.isDestroyed()
                        && s.overlayView().isAttachedToWindow(), AppExecutors.single(),
                job -> {
                    if (!historyMain.post(job)) {
                        throw new java.util.concurrent.RejectedExecutionException("Main looper stopped");
                    }
                }, filter -> {
                    try {
                        return com.mica.browser.app.CrashLog.snapshot(app);
                    } catch (java.io.IOException error) {
                        throw new java.io.UncheckedIOException(error);
                    }
                }, snapshot -> snapshot.count == 0 ? I18n.s(R.string.settings_crash_empty)
                        : I18n.s(R.string.settings_crash_latest,
                        new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                                .format(new java.util.Date(snapshot.latestTime))));
        card6.addView(crashSummary.row);
        s.onDismissing(() -> {
            historyOwner.close();
            pluginSummary.close();
            crashSummary.close();
        });

        s.show();
        historyOwner.refresh();
        pluginSummary.refresh();
        crashSummary.refresh();
    }

    /** Inline confirmation keeps operation and UI scoped to one Sheet. */
    static void bindHistoryConfirmation(Context context, Theme theme, LinearLayout card,
            View row, TextView summary, SettingsHistoryOwner owner) {
        LinearLayout confirmation = Ui.column(context);
        confirmation.setPadding(Ui.dpi(context, 20), 0, Ui.dpi(context, 20), Ui.dpi(context, 12));
        confirmation.setVisibility(View.GONE);
        confirmation.addView(Ui.boldText(context, I18n.s(R.string.settings_clear_history_title),
                14f, theme.textPrimary));
        confirmation.addView(Ui.text(context, I18n.s(R.string.settings_clear_history_msg),
                13f, theme.textSecondary));
        LinearLayout actions = Ui.row(context);
        TextView cancel = Ui.text(context, I18n.s(R.string.common_cancel), 14f, theme.textSecondary);
        TextView confirm = Ui.text(context, I18n.s(R.string.settings_clear), 14f, theme.danger);
        cancel.setGravity(Gravity.CENTER);
        confirm.setGravity(Gravity.CENTER);
        cancel.setMinHeight(Ui.dpi(context, 48));
        confirm.setMinHeight(Ui.dpi(context, 48));
        actions.addView(cancel, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        actions.addView(confirm, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        confirmation.addView(actions);
        card.addView(confirmation);
        row.setOnClickListener(view -> {
            if (owner.isActive()) confirmation.setVisibility(View.VISIBLE);
        });
        cancel.setOnClickListener(view -> confirmation.setVisibility(View.GONE));
        confirm.setOnClickListener(view -> {
            if (confirmation.getVisibility() != View.VISIBLE || !owner.isActive()) return;
            confirmation.setVisibility(View.GONE);
            summary.setText(I18n.s(R.string.settings_history_clearing));
            owner.clear();
        });
    }

    /** 外部下载器入口的副标题：开没开 + 当前目标端口。 */
    private static String extdlSummary(MainActivity a) {
        boolean on = com.mica.browser.download.ExternalDownloader.enabled(a);
        int port = com.mica.browser.download.ExternalDownloader.port(a);
        return I18n.s(on ? R.string.extdl_summary_on : R.string.extdl_summary_off,
                String.valueOf(port));
    }

    /** 夜间入口的副标题：模式 + 当前是否生效。 */
    private static String nightSummary(MainActivity a) {
        int mode = Prefs.nightMode(a);
        String name;
        switch (mode) {
            case Prefs.NIGHT_ALWAYS:
                name = I18n.s(R.string.night_always);
                break;
            case Prefs.NIGHT_SCHEDULE:
                name = I18n.s(R.string.night_schedule_label,
                        com.mica.browser.web.NightMode.scheduleLabel(a));
                break;
            case Prefs.NIGHT_OFF:
                return I18n.s(R.string.night_summary_off);
            default:
                name = I18n.s(R.string.common_follow_system);
                break;
        }
        return I18n.s(com.mica.browser.web.NightMode.active(a)
                ? R.string.night_summary_active : R.string.night_summary_inactive, name);
    }

    /** 广告拦截入口的副标题：开关 + 规则数。 */
    private static String adblockSummary(MainActivity a) {
        int n = com.mica.browser.web.AdBlocker.ruleCount();
        return I18n.s(Prefs.adblock(a) ? R.string.adblock_summary_on
                : R.string.adblock_summary_off, n);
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
