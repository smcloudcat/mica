package com.mica.browser.ui.sheets;

import com.mica.browser.app.Logs;
import com.mica.browser.app.AppExecutors;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.data.Prefs;
import com.mica.browser.proxy.CoreApi;
import com.mica.browser.proxy.MihomoCore;
import com.mica.browser.proxy.ProxyBrain;
import com.mica.browser.proxy.ProxyEntry;
import com.mica.browser.proxy.ProxyManager;
import com.mica.browser.proxy.ProxyStore;
import com.mica.browser.proxy.ProxySubscriptionName;
import com.mica.browser.proxy.ProxyUpdater;
import com.mica.browser.proxy.SubscriptionFetcher;
import com.mica.browser.ui.IconView;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;

import java.util.ArrayList;
import java.util.List;

/** 代理与 Clash 订阅面板。 */
public final class ProxySheet {

    private ProxySheet() {}

    /** 面板打开时自动更新订阅的节流时间，避免失败后反复重试。 */
    private static long lastAutoAttempt;

    private static String ago(long ts) {
        if (ts <= 0) return I18n.s(R.string.p34_proxy_never_updated);
        long d = System.currentTimeMillis() - ts;
        if (d < 60_000L) return I18n.s(R.string.p34_proxy_updated_now);
        if (d < 3_600_000L) return I18n.s(R.string.p34_proxy_updated_minutes, d / 60_000L);
        if (d < 86_400_000L) return I18n.s(R.string.p34_proxy_updated_hours, d / 3_600_000L);
        return I18n.s(R.string.p34_proxy_updated_days, d / 86_400_000L);
    }

    private static ProxyEntry autoEntry() {
        ProxyEntry e = new ProxyEntry();
        e.name = MihomoCore.GROUP_AUTO;
        e.type = "auto";
        return e;
    }

    private static volatile int cnRuleCount;
    private static java.lang.ref.WeakReference<Sheet> currentPanel = new java.lang.ref.WeakReference<>(null);

    /** 内置的国内域名直连规则条数（.cn + 域名表）。 */
    private static String cnCount(android.content.Context a) throws java.io.IOException {
        if (cnRuleCount <= 0) {
            int n = 0;
            try (java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(a.getAssets().open("cn_domains.txt"), "UTF-8"))) {
                String line;
                while ((line = r.readLine()) != null) {
                    String s = line.trim();
                    if (!s.isEmpty() && !s.startsWith("#")) n++;
                }
            }
            cnRuleCount = n + 1;   // +1：DOMAIN-SUFFIX,cn
        }
        return String.valueOf(cnRuleCount);
    }

    private static String currentName() {
        if (MihomoCore.isRunning() && !MihomoCore.target().isEmpty()) return MihomoCore.target();
        return ProxyManager.active == null ? "" : ProxyManager.active.name;
    }

    private static final class PanelSnapshot {
        final List<ProxyStore.Sub> subs;
        final List<ProxyEntry> entries;
        final boolean lite;
        final String cnCount;

        PanelSnapshot(android.content.Context context) throws java.io.IOException {
            ProxyStore.StartupSnapshot store = ProxyStore.startupSnapshotChecked(context);
            subs = store.subs();
            entries = store.entries();
            lite = !MihomoCore.bundled(context);
            cnCount = cnCount(context);
        }
    }

    private static boolean alive(MainActivity a) {
        return !a.isFinishing() && !a.isDestroyed();
    }

    private static boolean visible(MainActivity a, Sheet s) {
        return alive(a) && currentPanel.get() == s && s.isShown()
                && s.overlayView().isAttachedToWindow();
    }

    private static final class PanelSheet extends Sheet {
        ProxyPanelQuery<?> query;
        final ProxyPanelMutation mutation;
        final ProxyPanelFetch fetch = new ProxyPanelFetch();
        PanelSheet(MainActivity a, Theme t) {
            super(a, t);
            android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
            mutation = new ProxyPanelMutation(AppExecutors::runSerial, command -> {
                if (!main.post(command)) throw new java.util.concurrent.RejectedExecutionException("main shutdown");
            }, () -> visible(a, this), error -> Logs.w("proxy", "Proxy panel mutation failed", error));
            overlayView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override public void onViewAttachedToWindow(View view) {}
                @Override public void onViewDetachedFromWindow(View view) {
                    if (query != null) query.close();
                    mutation.close();
                    fetch.close();
                }
            });
            onDismissing(() -> { mutation.close(); fetch.close(); });
        }
    }

    private static <T> void read(MainActivity a, Sheet s, java.util.concurrent.Callable<T> source,
            java.util.function.Consumer<T> result) {
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        ProxyPanelQuery<T> query = new ProxyPanelQuery<>(AppExecutors::run, r -> {
                    if (!main.post(r)) throw new java.util.concurrent.RejectedExecutionException();
                },
                () -> visible(a, s), result, error -> {
                    Logs.w("proxy", "Cannot read proxy panel configuration", error);
                    if (visible(a, s)) {
                        s.body().removeAllViews();
                        s.body().addView(Widgets.label(a, s.theme,
                                I18n.s(R.string.p34_proxy_import_failed, error.getMessage())));
                    }
                });
        if (s instanceof PanelSheet) {
            PanelSheet panel = (PanelSheet) s;
            if (panel.query != null) panel.query.close();
            panel.query = query;
        }
        s.onDismissing(query::close);
        query.load(source);
    }

    public static void show(MainActivity a, Theme t) {
        if (!alive(a)) return;
        Sheet previous = currentPanel.get();
        if (previous != null && previous.isShown()) previous.dismiss();
        Sheet s = new PanelSheet(a, t);
        currentPanel = new java.lang.ref.WeakReference<>(s);
        s.title(I18n.s(R.string.p34_proxy_title));
        s.body().addView(Widgets.label(a, t, I18n.s(R.string.p34_proxy_updating)));
        s.show();
        loadPanel(a, t, s);
    }

    private static void loadPanel(MainActivity a, Theme t, Sheet s) {
        android.content.Context context = a.getApplicationContext();
        read(a, s, () -> new PanelSnapshot(context), snapshot -> render(a, t, s, snapshot));
    }

    private static void render(MainActivity a, Theme t, Sheet s, PanelSnapshot snapshot) {
        s.title(I18n.s(R.string.p34_proxy_title));
        s.subtitle(snapshot.lite
                ? I18n.s(R.string.p34_proxy_lite_subtitle)
                : I18n.s(R.string.p34_proxy_subtitle));

        LinearLayout body = s.body();
        body.removeAllViews();
        body.setPadding(0, 0, 0, Ui.dpi(a, 24));

        // 精简版：先插一条提示，说明哪些协议要完整版，点击直达下载面板
        if (snapshot.lite) {
            body.addView(LiteSheet.banner(a, t, v -> {
                s.dismiss();
                a.postDelayed(a::openLite, 130);
            }));
        }

        // ---------------- 状态卡
        ProxyEntry active = ProxyManager.active;
        String nowName = currentName();
        LinearLayout card = Ui.column(a);
        GradientDrawable bg = Ui.gradient(active != null
                        ? new int[]{Ui.blend(t.accent3, 0xFF000000, 0.12f), t.accent2}
                        : new int[]{Ui.blend(t.accent, 0xFF000000, 0.2f), t.accent2},
                Ui.dpi(a, 22));
        card.setBackground(bg);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(Ui.dpi(a, 16), Ui.dpi(a, 6), Ui.dpi(a, 16), Ui.dpi(a, 10));
        card.setLayoutParams(clp);
        card.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 16), Ui.dpi(a, 20), Ui.dpi(a, 16));

        LinearLayout head = Ui.row(a);
        IconView ic = new IconView(a, Icons.PROXY, 0xFFFFFFFF);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dpi(a, 26), Ui.dpi(a, 26));
        ilp.rightMargin = Ui.dpi(a, 12);
        head.addView(ic, ilp);
        LinearLayout col = Ui.column(a);
        col.addView(Ui.boldText(a, active != null ? I18n.s(R.string.p34_proxy_enabled) : I18n.s(R.string.p34_proxy_disabled), 16f, 0xFFFFFFFF));
        String sub;
        if (active != null) {
            String exit = nowName.isEmpty() ? active.name : nowName;
            sub = ProxyManager.viaCore
                    ? I18n.s(R.string.p34_proxy_exit_core, exit, MihomoCore.port())
                    : I18n.s(R.string.p34_proxy_exit_direct, exit);
        } else {
            sub = ProxyManager.supported() ? I18n.s(R.string.p34_proxy_direct_traffic) : I18n.s(R.string.p34_proxy_unsupported);
        }
        col.addView(Ui.text(a, sub, 11.5f, 0xCCFFFFFF));
        head.addView(col, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.addView(head);

        LinearLayout acts = Ui.row(a);
        acts.setPadding(0, Ui.dpi(a, 14), 0, 0);
        TextView offBtn = miniBtn(a, t, I18n.s(R.string.p34_proxy_turn_off), 0x33FFFFFF, 0xFFFFFFFF);
        offBtn.setOnClickListener(v -> ProxyManager.clear(a, (ok, msg) -> {
            a.toast(msg);
            refresh(a, t, s);
        }));
        acts.addView(offBtn);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp2.leftMargin = Ui.dpi(a, 8);
        TextView importBtn = miniBtn(a, t, I18n.s(R.string.p34_proxy_import_subscription), 0xFFFFFFFF, t.accent);
        importBtn.setOnClickListener(v -> importSub(a, t, s));
        acts.addView(importBtn, blp2);
        card.addView(acts);
        body.addView(card);

        // ---------------- 智能分流
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_proxy_smart_routing), null, null));
        LinearLayout smart = Widgets.card(a, t);
        LinearLayout.LayoutParams smp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        smp.setMargins(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), 0);
        smart.setLayoutParams(smp);

        smart.addView(switchRow(a, t, Icons.BOLT, I18n.s(R.string.p34_proxy_auto_fastest),
                I18n.s(R.string.p34_proxy_auto_fastest_desc), Prefs.autoBest(a), v -> {
                    Prefs.setAutoBest(a, v);
                    if (MihomoCore.isRunning() && ProxyManager.viaCore) {
                        switchAsync(a, t, s, v ? MihomoCore.GROUP_AUTO : currentName(), null);
                    }
                }));
        smart.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
        smart.addView(switchRow(a, t, Icons.REFRESH, I18n.s(R.string.p34_proxy_failover),
                I18n.s(R.string.p34_proxy_failover_desc), Prefs.failover(a), v -> {
                    Prefs.setFailover(a, v);
                    if (v && MihomoCore.isRunning() && ProxyManager.viaCore) {
                        ProxyBrain.startWatchdog();
                        a.toast(I18n.s(R.string.p34_proxy_watchdog_on));
                    } else {
                        ProxyBrain.stopWatchdog();
                        if (!v) a.toast(I18n.s(R.string.p34_proxy_failover_off));
                    }
                }));
        smart.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));

        LinearLayout routeRow = Ui.column(a);
        routeRow.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 12), Ui.dpi(a, 20), Ui.dpi(a, 14));
        LinearLayout routeHead = Ui.row(a);
        routeHead.addView(Ui.text(a, I18n.s(R.string.p34_proxy_routing_rules), 15f, t.textPrimary),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final boolean global = "global".equals(Prefs.routeMode(a));
        routeHead.addView(Ui.text(a, global ? I18n.s(R.string.p34_proxy_global_proxy) : I18n.s(R.string.p34_proxy_china_direct), 12f, t.accent));
        routeRow.addView(routeHead);
        TextView routeSub = Ui.text(a,
                global ? I18n.s(R.string.p34_proxy_global_desc) : I18n.s(R.string.p34_proxy_rules_desc, snapshot.cnCount),
                12f, t.textSecondary);
        routeSub.setPadding(0, Ui.dpi(a, 2), 0, 0);
        routeRow.addView(routeSub);

        LinearLayout routeChips = Ui.row(a);
        routeChips.setPadding(0, Ui.dpi(a, 10), 0, 0);
        routeChips.addView(routeChip(a, t, I18n.s(R.string.p34_proxy_rule_routing), !global, v -> setRoute(a, t, s, "rule")),
                Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        rlp.leftMargin = Ui.dpi(a, 8);
        routeChips.addView(routeChip(a, t, I18n.s(R.string.p34_proxy_global_proxy), global, v -> setRoute(a, t, s, "global")), rlp);
        routeRow.addView(routeChips);
        smart.addView(routeRow);
        body.addView(smart);

        body.addView(Widgets.label(a, t,
                I18n.s(R.string.p34_proxy_protocol_help)));

        // ---------------- 内核信息
        if (MihomoCore.isRunning()) {
            body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_proxy_core), null, null));
            LinearLayout coreCard = Widgets.card(a, t);
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            klp.setMargins(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), 0);
            coreCard.setLayoutParams(klp);
            LinearLayout box = Ui.column(a);
            box.setPadding(Ui.dpi(a, 18), Ui.dpi(a, 14), Ui.dpi(a, 18), Ui.dpi(a, 14));
            box.addView(Ui.boldText(a, "Clash.Meta · " + MihomoCore.abi()
                    + " · 127.0.0.1:" + MihomoCore.port(), 12.5f, t.textPrimary));
            box.addView(Ui.text(a, I18n.s(ProxyBrain.watchdogRunning()
                            ? R.string.p34_proxy_core_status_watchdog : R.string.p34_proxy_core_status,
                    currentName(), I18n.s(global ? R.string.p34_proxy_global : R.string.p34_proxy_rule_routing)),
                    11f, t.textSecondary));
            String lg = MihomoCore.log();
            if (lg.length() > 600) lg = "…" + lg.substring(lg.length() - 600);
            TextView logTv = Ui.text(a, lg.trim().isEmpty() ? I18n.s(R.string.p34_proxy_no_output) : lg.trim(), 10f, t.textTertiary);
            logTv.setTypeface(android.graphics.Typeface.MONOSPACE);
            logTv.setPadding(0, Ui.dpi(a, 8), 0, 0);
            box.addView(logTv);
            coreCard.addView(box);
            body.addView(coreCard);
        }

        // ---------------- 本机 Clash 快捷
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_proxy_local_core), null, null));
        LinearLayout quick = Widgets.card(a, t);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qlp.setMargins(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), 0);
        quick.setLayoutParams(qlp);
        quick.addView(localRow(a, t, s, I18n.s(R.string.p34_proxy_local_mixed), "127.0.0.1", 7890, "http"));
        quick.addView(Ui.divider(a, t.divider, Ui.dpi(a, 18)));
        quick.addView(localRow(a, t, s, I18n.s(R.string.p34_proxy_local_socks), "127.0.0.1", 7891, "socks5"));
        quick.addView(Ui.divider(a, t.divider, Ui.dpi(a, 18)));
        quick.addView(localRow(a, t, s, I18n.s(R.string.p34_proxy_local_verge), "127.0.0.1", 7897, "http"));
        body.addView(quick);

        // ---------------- 订阅
        List<ProxyStore.Sub> subs = snapshot.subs;
        List<ProxyEntry> entries = snapshot.entries;
        if (!subs.isEmpty()) {
            String subAction = ProxyUpdater.busy() ? I18n.s(R.string.p34_proxy_updating) : I18n.s(R.string.p34_proxy_update_all);
            android.view.View.OnClickListener subClick = v -> {
                a.toast(I18n.s(R.string.p34_proxy_updating_subs));
                ProxyUpdater.update(a, true, (n, changed, msg) -> {
                    a.toast(msg);
                    refresh(a, t, s);
                });
            };
            body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_proxy_subscriptions), subAction, subClick));
            LinearLayout subCard = Widgets.card(a, t);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.setMargins(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), 0);
            subCard.setLayoutParams(slp);
            for (int i = 0; i < subs.size(); i++) {
                ProxyStore.Sub sb = subs.get(i);
                final String subName = sb.name;
                LinearLayout row = Widgets.row(a, t, Icons.DNS, sb.name,
                        I18n.s(R.string.p34_proxy_subscription_summary, sb.count, ago(sb.ts)), null, v -> {
                            a.promptUrl(I18n.s(R.string.p34_proxy_refresh_subscription), I18n.s(R.string.p34_proxy_subscription_url_hint), sb.url, (value, ok) -> {
                                if (!ok || value.isEmpty()) return;
                                fetchSub(a, t, subName, value, s);
                            });
                        });
                row.setOnLongClickListener(v -> {
                    PromptSheet.confirm(a, t, I18n.s(R.string.p34_proxy_delete_subscription), I18n.s(R.string.p34_proxy_delete_subscription_confirm, subName), I18n.s(R.string.p34_proxy_delete), () -> {
                        removeSub(a, s, subName);
                    });
                    return true;
                });
                subCard.addView(row);
                if (i < subs.size() - 1) subCard.addView(Ui.divider(a, t.divider, Ui.dpi(a, 64)));
            }
            body.addView(subCard);
        }
        showNodes(a, t, s, entries, global);
        autoRefresh(a, t, s);
    }

    /** 节点区：自动选择入口 + 按订阅分组的节点列表。 */
    private static void showNodes(MainActivity a, Theme t, Sheet s, List<ProxyEntry> entries, boolean global) {
        LinearLayout body = s.body();
        boolean coreOn = MihomoCore.isRunning();
        String speedAction = entries.isEmpty() ? null : (coreOn ? I18n.s(R.string.p34_proxy_test_pick_fastest) : I18n.s(R.string.p34_proxy_test_latency));
        android.view.View.OnClickListener speedClick = entries.isEmpty() ? null : v -> {
            a.toast(I18n.s(R.string.p34_proxy_testing_route));
            ProxyBrain.pickFastest(entries, (tested, ok, best, msg) -> {
                a.toast(msg);
                if (coreOn) a.updateHomeStatus();
                refresh(a, t, s);
            });
        };
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_proxy_nodes), speedAction, speedClick));

        if (entries.isEmpty()) {
            LinearLayout empty = Widgets.card(a, t);
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.setMargins(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), 0);
            empty.setLayoutParams(elp);
            LinearLayout box = Ui.column(a);
            box.setGravity(Gravity.CENTER);
            box.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 26), Ui.dpi(a, 20), Ui.dpi(a, 26));
            IconView emptyIc = new IconView(a, Icons.PROXY, t.textTertiary);
            emptyIc.setLayoutParams(new LinearLayout.LayoutParams(Ui.dpi(a, 34), Ui.dpi(a, 34)));
            box.addView(emptyIc);
            TextView tv = Ui.text(a, I18n.s(R.string.p34_proxy_no_subscriptions), 13f, t.textSecondary);
            tv.setPadding(0, Ui.dpi(a, 10), 0, 0);
            box.addView(tv);
            TextView hint = Ui.text(a, I18n.s(R.string.p34_proxy_import_hint), 11.5f, t.textTertiary);
            hint.setPadding(0, Ui.dpi(a, 4), 0, 0);
            box.addView(hint);
            empty.addView(box);
            body.addView(empty);
            return;
        }

        LinearLayout nodeCard = Widgets.card(a, t);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.setMargins(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), 0);
        nodeCard.setLayoutParams(nlp);
        if (coreOn) {
            nodeCard.addView(nodeRow(a, t, s, autoEntry(), true));
            nodeCard.addView(Ui.divider(a, t.divider, Ui.dpi(a, 18)));
        }
        String lastSub = null;
        for (int i = 0; i < entries.size(); i++) {
            ProxyEntry e = entries.get(i);
            if (e.subName != null && !e.subName.isEmpty() && !e.subName.equals(lastSub)) {
                lastSub = e.subName;
                TextView gh = Ui.boldText(a, I18n.s(R.string.p34_proxy_subscription_group, lastSub), 11f, t.textTertiary);
                gh.setPadding(Ui.dpi(a, 18), Ui.dpi(a, 12), 0, Ui.dpi(a, 4));
                nodeCard.addView(gh);
            }
            nodeCard.addView(nodeRow(a, t, s, e, false));
            if (i < entries.size() - 1) nodeCard.addView(Ui.divider(a, t.divider, Ui.dpi(a, 18)));
        }
        body.addView(nodeCard);
    }

    /** 面板每 10 分钟最多发起一次后台到期检查（订阅仍为 12 小时过期）。 */
    private static void autoRefresh(MainActivity a, Theme t, Sheet s) {
        long now = System.currentTimeMillis();
        if (now - lastAutoAttempt > 10 * 60 * 1000L) {
            lastAutoAttempt = now;
            java.lang.ref.WeakReference<MainActivity> activity = new java.lang.ref.WeakReference<>(a);
            java.lang.ref.WeakReference<Sheet> panel = new java.lang.ref.WeakReference<>(s);
            ProxyUpdater.update(a.getApplicationContext(), false, (n, changed, msg) -> {
                MainActivity owner = activity.get();
                Sheet sheet = panel.get();
                if (n > 0 && owner != null && sheet != null && visible(owner, sheet))
                    refresh(owner, sheet.theme, sheet);
            });
        }
    }

    private static void setRoute(MainActivity a, Theme t, Sheet s, final String mode) {
        final long token = ProxyManager.beginRouting();
        Prefs.setRouteMode(a, mode);
        if (!MihomoCore.isRunning()) {
            a.toast("global".equals(mode) ? I18n.s(R.string.p34_proxy_global_pending) : I18n.s(R.string.p34_proxy_rules_pending));
            refresh(a, t, s);
            return;
        }
        a.toast(I18n.s(R.string.p34_proxy_switching_routing));
        // 控制接口要走网络，必须离开主线程
        AppExecutors.run(() -> {
            if (!ProxyManager.isRoutingCurrent(token)) return;
            final boolean ok = CoreApi.setMode(mode);
            a.post(() -> {
                if (!visible(a, s) || !ProxyManager.isRoutingCurrent(token)) return;
                if (ok) MihomoCore.adoptRoutingToken(token);
                a.toast(ok
                        ? ("global".equals(mode) ? I18n.s(R.string.p34_proxy_global_switched) : I18n.s(R.string.p34_proxy_rules_switched))
                        : I18n.s(R.string.p34_proxy_switch_retry));
                a.updateHomeStatus();
                refresh(a, t, s);
            });
        });
    }

    private static void importSub(MainActivity a, Theme t, Sheet old) {
        PromptSheet.show(a, t, I18n.s(R.string.p34_proxy_import_clash), I18n.s(R.string.p34_proxy_import_url_hint), "", I18n.s(R.string.p34_proxy_import),
                android.text.InputType.TYPE_TEXT_VARIATION_URI, (value, ok) -> {
                    if (!ok || value.isEmpty()) return;
                    android.content.Context context = a.getApplicationContext();
                    read(a, old, () -> ProxyStore.startupSnapshotChecked(context).subs(), subs -> {
                        List<String> existingNames = new ArrayList<>();
                        for (ProxyStore.Sub sub : subs) existingNames.add(sub.name);
                        String name = ProxySubscriptionName.reserve(subs.size() + 1L, existingNames,
                                ordinal -> I18n.s(R.string.p34_proxy_subscription_default_name, ordinal));
                        fetchSub(a, t, name, value, old);
                    });
                });
    }

    private static void removeSub(MainActivity a, Sheet sheet, String subName) {
        if (!(sheet instanceof PanelSheet) || !visible(a, sheet)) return;
        PanelSheet s = (PanelSheet) sheet;
        s.fetch.invalidate();
        final ProxyEntry active = ProxyManager.active;
        final String activeSubName = active == null ? null : active.subName;
        final long token = ProxyManager.routingEpoch();
        android.content.Context app = a.getApplicationContext();
        s.mutation.submit(() -> ProxyStore.removeSubChecked(app, subName), error -> {
            if (error != null) { a.toast(I18n.s(R.string.p34_proxy_import_failed, error.getMessage())); return; }
            if (ProxyManager.isRoutingCurrent(token) && ProxyManager.active == active
                    && subName.equals(activeSubName)) {
                java.lang.ref.WeakReference<MainActivity> activity = new java.lang.ref.WeakReference<>(a);
                java.lang.ref.WeakReference<Sheet> panel = new java.lang.ref.WeakReference<>(s);
                ProxyManager.clear(app, token, (ok, msg) -> {
                    MainActivity owner = activity.get();
                    Sheet current = panel.get();
                    if (owner != null && current != null && visible(owner, current)
                            && ProxyManager.isRoutingCurrent(token)) owner.updateHomeStatus();
                });
            }
            refresh(a, s.theme, s);
        });
    }

    private static void fetchSub(MainActivity a, Theme t, String name, String url, Sheet old) {
        if (!(old instanceof PanelSheet) || !visible(a, old)) return;
        PanelSheet requestOwner = (PanelSheet) old;
        final long fetchGeneration = requestOwner.fetch.begin();
        if (fetchGeneration < 0) return;
        a.toast(I18n.s(R.string.p34_proxy_fetching_subscription));
        java.lang.ref.WeakReference<MainActivity> activity = new java.lang.ref.WeakReference<>(a);
        java.lang.ref.WeakReference<PanelSheet> panel = new java.lang.ref.WeakReference<>(requestOwner);
        SubscriptionFetcher.fetch(url, name, BrowserFactoryUA(), (result, error) -> {
            MainActivity owner = activity.get();
            PanelSheet sheet = panel.get();
            if (owner == null || sheet == null || !visible(owner, sheet)
                    || !sheet.fetch.isCurrent(fetchGeneration)) return;
            if (error != null && !error.isEmpty()) {
                owner.toast(I18n.s(R.string.p34_proxy_import_failed, error));
                return;
            }
            ProxyStore.Sub sub = new ProxyStore.Sub();
            sub.id = "sub_" + System.currentTimeMillis();
            sub.name = name;
            sub.url = url;
            sub.ts = System.currentTimeMillis();
            List<ProxyEntry> entries = copyEntries(result.entries);
            sub.count = entries.size();
            String yaml = result.source;
            android.content.Context app = owner.getApplicationContext();
            sheet.mutation.submit(() -> ProxyStore.importSubChecked(app, sub, entries, yaml), failure -> {
                if (failure != null) {
                    owner.toast(I18n.s(R.string.p34_proxy_import_failed, failure.getMessage()));
                    return;
                }
                owner.toast(I18n.s(R.string.p34_proxy_nodes_imported, entries.size()));
                refresh(owner, sheet.theme, sheet);
            });
        });
    }

    /** Own every field and the raw map; queued writes must not observe caller mutations. */
    private static List<ProxyEntry> copyEntries(List<ProxyEntry> source) {
        List<ProxyEntry> copies = new ArrayList<>();
        for (ProxyEntry original : source) {
            ProxyEntry copy = new ProxyEntry();
            copy.name = original.name; copy.type = original.type; copy.server = original.server;
            copy.port = original.port; copy.cipher = original.cipher; copy.password = original.password;
            copy.uuid = original.uuid; copy.network = original.network; copy.tls = original.tls;
            copy.sni = original.sni; copy.subName = original.subName;
            copy.latencyMs = original.latencyMs; copy.testing = original.testing; copy.testError = original.testError;
            copy.raw.putAll(original.raw);
            copies.add(copy);
        }
        return copies;
    }

    private static String BrowserFactoryUA() {
        return "MicaBrowser/1.0 (Android) ClashforWindows/0.20.39";
    }

    private static View localRow(MainActivity a, Theme t, Sheet s, String name, String host, int port, String type) {
        ProxyEntry e = new ProxyEntry();
        e.name = name;
        e.server = host;
        e.port = port;
        e.type = type;
        return nodeRow(a, t, s, e, false);
    }

    private static View nodeRow(MainActivity a, Theme t, Sheet s, final ProxyEntry e, final boolean isAuto) {
        LinearLayout row = Ui.row(a);
        row.setPadding(Ui.dpi(a, 18), Ui.dpi(a, 12), Ui.dpi(a, 16), Ui.dpi(a, 12));

        String cur = currentName();
        boolean isActive = MihomoCore.isRunning()
                ? (isAuto ? MihomoCore.GROUP_AUTO.equals(cur) : e.name.equals(cur))
                : (ProxyManager.active != null && ProxyManager.active.id().equals(e.id()));

        LinearLayout txt = Ui.column(a);
        LinearLayout nameRow = Ui.row(a);
        TextView name = Ui.ellipsize(Ui.text(a, isAuto ? I18n.s(R.string.p34_proxy_auto_select) : e.name, 14f, t.textPrimary));
        nameRow.addView(name, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView typeChip = Widgets.chip(a, t, isAuto ? I18n.s(R.string.p34_proxy_smart) : e.displayType(),
                e.directlyUsable() ? t.accent3 : t.accent2);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = Ui.dpi(a, 6);
        nameRow.addView(typeChip, tlp);
        txt.addView(nameRow);

        int ms = ProxyBrain.latencyOf(e);
        String lat;
        if (isAuto) lat = I18n.s(R.string.p34_proxy_auto_latency_desc);
        else if (e.testing) lat = I18n.s(R.string.p34_proxy_testing);
        else lat = ms > 0 ? (ms + " ms") : (e.testError.isEmpty() ? I18n.s(R.string.p34_proxy_untested) : I18n.s(R.string.p34_proxy_unreachable));
        TextView sub = Ui.text(a, (isAuto ? "" : e.server + ":" + e.port + " · ") + lat, 11f,
                (isAuto || ms > 0) ? t.accent3 : t.textTertiary);
        sub.setPadding(0, Ui.dpi(a, 3), 0, 0);
        txt.addView(sub);
        row.addView(txt, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        Widgets.Radio r = new Widgets.Radio(a).colors(t.accent, t.dark ? 0x44FFFFFF : 0x33000000);
        r.setChecked(isActive);
        row.addView(r);

        row.setOnClickListener(v -> {
            if (isAuto) {
                if (MihomoCore.isRunning()) switchAsync(a, t, s, MihomoCore.GROUP_AUTO, null);
                else startCoreAuto(a, t, s);
                return;
            }
            if (e.directlyUsable()) {
                if (MihomoCore.isRunning()) switchAsync(a, t, s, e.name, e);
                else applyDirect(a, s, e);
                return;
            }
            if (MihomoCore.isRunning()) switchAsync(a, t, s, e.name, e);
            else startCore(a, t, s, e);
        });
        row.setOnLongClickListener(v -> {
            if (isAuto) return true;
            ProxyBrain.testAll(java.util.Collections.singletonList(e), (tested, ok, best, msg) -> {
                int v2 = ProxyBrain.latencyOf(e);
                a.toast(v2 > 0 ? (e.name + " · " + v2 + " ms") : (I18n.s(R.string.p34_proxy_node_unreachable, e.name)));
                refresh(a, t, s);
            });
            return true;
        });
        GradientDrawable rb = Ui.round(0x00000000, Ui.dpi(a, 14));
        Ui.addRipple(row, rb, t.dark ? 0x22FFFFFF : 0x12000000);
        return row;
    }

    private static void applyDirect(MainActivity a, Sheet s, ProxyEntry e) {
        ProxyManager.apply(a, e, (ok, msg) -> {
            if (!visible(a, s)) return;
            a.toast(msg);
            a.updateHomeStatus();
            a.applyWebSettings();
            refresh(a, s.theme, s);
        });
    }

    /** 内核已运行时在线切换节点（毫秒级，不重启进程）。 */
    private static void switchAsync(MainActivity a, Theme t, Sheet s, final String name, final ProxyEntry fallback) {
        if (name == null || name.isEmpty()) return;
        final long token = ProxyManager.beginRouting();
        a.toast(I18n.s(R.string.p34_proxy_switching));
        AppExecutors.run(() -> {
            final boolean ok = MihomoCore.switchNode(name, token);
            a.post(() -> {
                if (!visible(a, s) || !ProxyManager.isRoutingCurrent(token)) return;
                if (ok) {
                    a.toast(I18n.s(R.string.p34_proxy_node_switched, name));
                    a.updateHomeStatus();
                    refresh(a, t, s);
                } else if (fallback != null) {
                    startCore(a, t, s, fallback, token);
                } else {
                    a.toast(I18n.s(R.string.p34_proxy_switch_select_again));
                }
            });
        });
    }

    private static void refresh(MainActivity a, Theme t, Sheet old) {
        if (visible(a, old)) loadPanel(a, t, old);
    }

    /** 用内置 mihomo 内核启用 SS / VMess / Trojan 等节点。 */
    private static void startCore(MainActivity a, Theme t, Sheet s, final ProxyEntry e) {
        startCore(a, t, s, e, ProxyManager.beginRouting());
    }

    private static void startCore(MainActivity a, Theme t, Sheet s, final ProxyEntry e, long token) {
        if (!visible(a, s) || !ProxyManager.isRoutingCurrent(token)) return;
        android.content.Context context = a.getApplicationContext();
        read(a, s, () -> siblings(ProxyStore.startupSnapshotChecked(context).entries(), e), peers -> {
            if (!visible(a, s) || !ProxyManager.isRoutingCurrent(token)) return;
            startCoreWithPeers(a, t, s, e, peers, token);
        });
    }

    private static void startCoreWithPeers(MainActivity a, Theme t, Sheet s, ProxyEntry e,
            List<ProxyEntry> peers, long token) {
        a.toast(I18n.s(R.string.p34_proxy_starting_protocol_core, e.displayType()));
        MihomoCore.start(a, e, peers, token, (ok, msg) -> {
            if (!visible(a, s) || !ProxyManager.isRoutingCurrent(token)) return;
            if (!ok) {
                a.toast(I18n.s(R.string.p34_proxy_core_start_failed, msg));
                refresh(a, t, s);
                return;
            }
            if (!visible(a, s)) return;
            ProxyManager.applyLocal(a, MihomoCore.port(), e, token, (ok2, msg2) -> {
                if (!visible(a, s) || !ProxyManager.isRoutingCurrent(token)) return;
                a.toast(msg2);
                a.updateHomeStatus();
                a.applyWebSettings();
                refresh(a, t, s);
            });
        });
    }

    /** 以"自动选择"方式启动内核：节点集合取自最近一次订阅。 */
    private static void startCoreAuto(MainActivity a, Theme t, Sheet s) {
        final long token = ProxyManager.beginRouting();
        android.content.Context context = a.getApplicationContext();
        read(a, s, () -> ProxyStore.startupSnapshotChecked(context).entries(), all -> {
            if (!visible(a, s) || !ProxyManager.isRoutingCurrent(token)) return;
            startCoreAutoWithEntries(a, t, s, token, all);
        });
    }

    private static void startCoreAutoWithEntries(MainActivity a, Theme t, Sheet s,
            long token, List<ProxyEntry> all) {
        if (all.isEmpty()) {
            a.toast(I18n.s(R.string.p34_proxy_import_first));
            return;
        }
        ProxyEntry seed = all.get(0);
        List<ProxyEntry> peers = siblings(all, seed);
        a.toast(I18n.s(R.string.p34_proxy_starting_core));
        MihomoCore.start(a, seed, peers, token, (ok, msg) -> {
            if (!visible(a, s) || !ProxyManager.isRoutingCurrent(token)) return;
            if (!ok) {
                a.toast(I18n.s(R.string.p34_proxy_core_start_failed, msg));
                refresh(a, t, s);
                return;
            }
            // 内核刚起来时默认可能停在具体节点上，这里显式切到自动分组（网络调用放到子线程）
            AppExecutors.run(() -> {
                if (!MihomoCore.switchNode(MihomoCore.GROUP_AUTO, token)) {
                    a.post(() -> {
                        if (ProxyManager.isRoutingCurrent(token))
                            a.toast(I18n.s(R.string.p34_proxy_core_start_failed, MihomoCore.GROUP_AUTO));
                    });
                    return;
                }
                ProxyEntry display = autoEntry();
                a.post(() -> ProxyManager.applyLocalActive(a, MihomoCore.port(), display, seed.id(), token, (ok2, msg2) -> {
                    if (!visible(a, s) || !ProxyManager.isRoutingCurrent(token)) return;
                    a.toast(ok2 ? I18n.s(R.string.p34_proxy_auto_enabled) : msg2);
                    a.updateHomeStatus();
                    a.applyWebSettings();
                    refresh(a, t, s);
                }));
            });
        });
    }

    /** 同一订阅下的节点（内核配置里只会包含这些）。 */
    private static List<ProxyEntry> siblings(List<ProxyEntry> entries, ProxyEntry e) {
        List<ProxyEntry> peers = new ArrayList<>();
        String sub = e == null || e.subName == null ? "" : e.subName;
        for (ProxyEntry x : entries) {
            String xs = x.subName == null ? "" : x.subName;
            if (xs.equals(sub)) peers.add(x);
        }
        return peers;
    }

    private static TextView miniBtn(MainActivity a, Theme t, String text, int bg, int fg) {
        TextView tv = Ui.boldText(a, text, 12.5f, fg);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 8), Ui.dpi(a, 16), Ui.dpi(a, 8));
        tv.setBackground(Ui.round(bg, Ui.dpi(a, 16)));
        return tv;
    }

    private static TextView routeChip(MainActivity a, Theme t, String text, boolean on,
                                      View.OnClickListener l) {
        TextView tv = Ui.boldText(a, text, 12.5f, on ? 0xFFFFFFFF : t.textSecondary);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dpi(a, 12), Ui.dpi(a, 8), Ui.dpi(a, 12), Ui.dpi(a, 8));
        GradientDrawable bg = on ? Ui.gradient(new int[]{t.accent, t.accent2}, Ui.dpi(a, 18))
                : Ui.round(t.dark ? 0x1AFFFFFF : 0x0F000000, Ui.dpi(a, 18));
        tv.setBackground(bg);
        tv.setOnClickListener(l);
        return tv;
    }

    private interface BoolConsumer {
        void accept(boolean v);
    }

    private static View switchRow(MainActivity a, Theme t, int icon, String title, String sub,
                                  boolean value, BoolConsumer onChange) {
        Widgets.Toggle tg = new Widgets.Toggle(a)
                .colors(t.accent, t.dark ? 0x33FFFFFF : 0x22000000, 0xFFFFFFFF)
                .checked(value)
                .label(title);
        LinearLayout row = Widgets.row(a, t, icon, title, sub, tg, null);
        row.setOnClickListener(v -> {
            tg.set(!tg.isChecked());
            onChange.accept(tg.isChecked());
        });
        Ui.addRipple(row, Ui.round(0x00000000, Ui.dpi(a, 14)),
                t.dark ? 0x18FFFFFF : 0x0D000000);
        return row;
    }
}