package com.mica.browser.proxy;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 订阅自动更新。
 *
 * <p>订阅默认 12 小时过期，App 启动或打开代理面板时后台比对时间戳，
 * 到期就重新拉取；节点增删会同步刷新内核用的订阅原文。</p>
 */
public final class ProxyUpdater {

    public interface Callback {
        void onDone(int updated, int changed, String message);
    }

    public static final long INTERVAL_MS = 12L * 60 * 60 * 1000;

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final SubscriptionUpdateRunner<Outcome> RUNNER = new SubscriptionUpdateRunner<>(
            EXEC, command -> {
                if (!MAIN.post(command)) throw new java.util.concurrent.RejectedExecutionException("Main looper stopped");
            }, () -> new Outcome(0, 0, I18n.s(R.string.p34_network_subs_updating)),
            error -> new Outcome(0, 0, I18n.s(R.string.p34_network_update_failed,
                    error.getMessage() == null ? error.toString() : error.getMessage())),
            error -> com.mica.browser.app.Logs.w("proxy", "Subscription update dispatch failed", error));

    private static final class Outcome {
        final int updated, changed;
        final String message;
        Outcome(int updated, int changed, String message) {
            this.updated = updated; this.changed = changed; this.message = message;
        }
    }

    private ProxyUpdater() {}

    public static boolean busy() {
        return RUNNER.busy();
    }

    /** 是否已有订阅过期。 */
    public static boolean hasDue(Context c) {
        long now = System.currentTimeMillis();
        for (ProxyStore.Sub s : ProxyStore.subs(c)) {
            if (s.url == null || s.url.isEmpty()) continue;
            if (now - s.ts >= INTERVAL_MS) return true;
        }
        return false;
    }

    public static long lastUpdate(Context c) {
        long max = 0;
        for (ProxyStore.Sub s : ProxyStore.subs(c)) {
            if (s.ts > max) max = s.ts;
        }
        return max;
    }

    /**
     * 更新到期（或全部）订阅。
     *
     * @param force true 时忽略时间戳，强制刷新全部订阅
     */
    public static void update(Context c, boolean force, Callback cb) {
        final Context app = c.getApplicationContext();
        RUNNER.submit(() -> perform(app, ProxyStore.subs(app), force),
                cb == null ? null : result -> cb.onDone(result.updated, result.changed, result.message));
    }

    /** Reuses one startup read. The queued operation owns a deep metadata copy, never caller objects. */
    public static void updateFromSnapshot(Context c, List<ProxyStore.Sub> subs, boolean force, Callback cb) {
        final Context app = c.getApplicationContext();
        final List<ProxyStore.Sub> snapshot = copySubscriptions(subs);
        RUNNER.submit(() -> perform(app, snapshot, force),
                cb == null ? null : result -> cb.onDone(result.updated, result.changed, result.message));
    }

    static List<ProxyStore.Sub> copySubscriptions(List<ProxyStore.Sub> subs) {
        List<ProxyStore.Sub> result = new ArrayList<>();
        for (ProxyStore.Sub sub : subs) {
            ProxyStore.Sub copy = new ProxyStore.Sub();
            copy.id = sub.id; copy.name = sub.name; copy.url = sub.url;
            copy.ts = sub.ts; copy.count = sub.count;
            result.add(copy);
        }
        return result;
    }

    static boolean shouldUpdate(ProxyStore.Sub sub, boolean force, long now) {
        return sub.url != null && !sub.url.isEmpty() && (force || now - sub.ts >= INTERVAL_MS);
    }

    private static Outcome perform(Context app, List<ProxyStore.Sub> subs, boolean force) {
        if (subs.isEmpty()) return new Outcome(0, 0, I18n.s(R.string.p34_network_no_subs));
        int updated = 0;
        int changed = 0;
        List<String> errors = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (ProxyStore.Sub sub : subs) {
            if (!shouldUpdate(sub, force, now)) continue;
            try {
                String text = SubscriptionFetcher.fetchText(sub.url, "");
                ClashParser.Result r = ClashParser.parse(text, sub.name);
                if (r.entries.isEmpty()) {
                    errors.add(sub.name + "：" + (r.error.isEmpty() ? I18n.s(R.string.p34_network_no_nodes) : r.error));
                    continue;
                }
                Set<String> before = ids(ProxyStore.entries(app), sub.name);
                if (!ProxyStore.mergeSubIfCurrent(app, sub, r.entries,
                        r.source.isEmpty() ? text : r.source)) continue;
                Set<String> after = ids(ProxyStore.entries(app), sub.name);
                updated++;
                if (!before.equals(after)) changed++;
                // 更新后若选中的节点已消失，清掉选中态避免"看着选中其实无效"
                String sel = ProxyStore.selectedId(app);
                if (!sel.isEmpty() && !after.contains(sel) && before.contains(sel)) {
                    ProxyStore.setSelected(app, "");
                }
            } catch (Throwable t) {
                String m = t.getMessage() == null ? t.toString() : t.getMessage();
                errors.add(sub.name + "：" + m);
            }
        }
        final String msg;
        if (updated == 0 && errors.isEmpty()) {
            msg = force ? I18n.s(R.string.p34_network_sub_empty_urls) : I18n.s(R.string.p34_network_subs_current);
        } else if (errors.isEmpty()) {
            msg = I18n.s(R.string.p34_network_subs_updated, updated, I18n.s(changed > 0 ? R.string.p34_network_nodes_changed : R.string.p34_network_nodes_unchanged));
        } else if (updated == 0) {
            msg = I18n.s(R.string.p34_network_update_failed, errors.get(0));
        } else {
            msg = I18n.s(R.string.p34_network_update_partial, updated, errors.size(), errors.get(0));
        }
        return new Outcome(updated, changed, msg);
    }

    private static Set<String> ids(List<ProxyEntry> all, String subName) {
        Set<String> out = new HashSet<>();
        for (ProxyEntry e : all) {
            if (subName.equals(e.subName)) out.add(e.id());
        }
        return out;
    }
}
