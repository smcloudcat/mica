package com.mica.browser.net;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.app.Activity;

import com.mica.browser.proxy.MihomoCore;
import com.mica.browser.proxy.ProxyBrain;
import com.mica.browser.proxy.ProxyEntry;
import com.mica.browser.proxy.ProxyManager;
import com.mica.browser.proxy.ProxyStore;
import com.mica.browser.proxy.ProxyUpdater;

import java.util.ArrayList;
import java.util.List;
import java.lang.ref.WeakReference;
import java.util.concurrent.RejectedExecutionException;
import com.mica.browser.app.AppExecutors;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

/**
 * 代理子系统与界面的粘合层：内核看门狗、断流自动切换、订阅自动更新、冷启动恢复节点。
 *
 * <p>这四件事原来都写在 Activity.onCreate 附近，回调里直接调 toast / 刷新首页状态，
 * 想让 Activity 只负责装配，就得把它们挪出来。
 */
public final class ProxyCoordinator {

    public interface Host {
        void toast(String msg);

        /** 代理状态或分流模式变了：刷新首页摘要，并把新设置应用到所有 WebView。 */
        void onProxyChanged();
    }

    private final Activity activity;
    private final Host host;
    private volatile boolean disposed;
    private ProxyBrain.Listener brainListener;
    private MihomoCore.Watcher coreWatcher;
    private long startupRoutingToken;
    private boolean startupRequested;
    private final ProxyStartupOwner<StartupPlan> startupOwner;

    private static final class StartupPlan {
        final ProxyEntry selected;
        final List<ProxyEntry> peers;
        final List<ProxyStore.Sub> subs;

        StartupPlan(ProxyStore.StartupSnapshot snapshot) {
            String id = snapshot.selectedId();
            List<ProxyEntry> entries = snapshot.entries();
            ProxyEntry found = null;
            for (ProxyEntry entry : entries) if (id.equals(entry.id())) { found = entry; break; }
            selected = found;
            peers = new ArrayList<>();
            if (found != null) {
                String group = found.subName == null ? "" : found.subName;
                for (ProxyEntry entry : entries) {
                    if (group.equals(entry.subName == null ? "" : entry.subName)) peers.add(entry);
                }
            }
            subs = snapshot.subs(); // Fresh copies; transferred exclusively to the update worker.
        }
    }

    public ProxyCoordinator(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
        Handler main = new Handler(Looper.getMainLooper());
        startupOwner = new ProxyStartupOwner<>(AppExecutors.io(), task -> {
            if (!main.post(task)) throw new RejectedExecutionException("main shutdown");
        }, new ProxyStartupOwner.Delivery<StartupPlan>() {
            @Override public void restore(StartupPlan plan) { ProxyCoordinator.this.restore(plan); }
            @Override public void update(StartupPlan plan) { deliverStartupUpdate(plan); }
        }, failure -> com.mica.browser.app.Logs.w("proxy", "Startup snapshot rejected", failure));
    }

    private boolean startupCurrent() {
        return !disposed && startupOwner.current() && !activity.isFinishing() && !activity.isDestroyed();
    }

    /** One background JSON read, retaining the routing epoch captured before scheduling. */
    public void startup() {
        if (!startupCurrent() || startupRequested) return;
        startupRequested = true;
        Context app = activity.getApplicationContext();
        startupRoutingToken = ProxyManager.routingEpoch();
        startupOwner.request(() -> {
            try { return new StartupPlan(ProxyStore.startupSnapshotChecked(app)); }
            catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
        });
    }

    private void deliverStartupUpdate(StartupPlan plan) {
        if (!startupCurrent()) return;
        Context app = activity.getApplicationContext();
        WeakReference<ProxyCoordinator> target = new WeakReference<>(this);
        try {
            AppExecutors.io().execute(() -> {
                ProxyCoordinator owner = target.get();
                if (owner == null || !owner.startupOwner.current() || owner.disposed) return;
                owner = null;
                ProxyUpdater.updateFromSnapshot(app, plan.subs, false, (n, changed, msg) -> {
                    ProxyCoordinator current = target.get();
                    if (current != null && current.startupCurrent() && n > 0 && changed > 0)
                        current.host.onProxyChanged();
                });
            });
        } catch (RejectedExecutionException failure) {
            com.mica.browser.app.Logs.w("proxy", "Startup subscription scheduling rejected", failure);
        }
    }

    /** 接上断流自动切换到提示与状态刷新。 */
    public synchronized void bindBrain() {
        if (disposed || brainListener != null) return;
        brainListener = new ProxyBrain.Listener() {
            @Override
            public void onAutoSwitch(String from, String to, int ms) {
                if (disposed) return;
                host.onProxyChanged();
                host.toast(I18n.s(R.string.p34_module_auto_switched, from, to)
                        + (ms > 0 ? " · " + ms + " ms" : ""));
            }

            @Override
            public void onAllDead(String reason) {
                if (disposed) return;
                host.toast(I18n.s(R.string.p34_module_all_nodes_dead, reason));
            }
        };
        ProxyBrain.setListener(brainListener);
        ProxyBrain.attach(activity);
    }

    /** 内核崩溃自动重启 / 彻底失败后回退直连。 */
    public synchronized void bindCoreWatcher() {
        if (disposed || coreWatcher != null) return;
        coreWatcher = new MihomoCore.Watcher() {
            @Override
            public void onRestarting(int attempt, long delayMs) {
                if (disposed) return;
                host.toast(I18n.s(R.string.p34_module_core_retry, attempt));
            }

            @Override
            public void onRestarted(int newPort) {
                if (disposed) return;
                long token = MihomoCore.routingToken();
                if (!ProxyManager.isRoutingCurrent(token)) return;
                ProxyEntry e = MihomoCore.currentEntry();
                if (e == null) return;
                ProxyManager.applyLocal(activity, newPort, e, token, (ok, msg) -> {
                    if (disposed) return;
                    host.onProxyChanged();
                    host.toast(ok ? I18n.s(R.string.p34_module_core_recovered, e.name) : I18n.s(R.string.p34_module_recovery_failed, msg));
                });
            }

            @Override
            public void onDead(String reason) {
                if (disposed) return;
                long token = MihomoCore.routingToken();
                if (!ProxyManager.isRoutingCurrent(token)) return;
                ProxyManager.clear(activity, token, (ok, msg) -> {
                    if (disposed) return;
                    host.onProxyChanged();
                    host.toast(I18n.s(R.string.p34_module_proxy_direct_fallback, reason));
                });
            }
        };
        MihomoCore.setWatcher(coreWatcher);
    }

    /** Detach UI callbacks without stopping the process-wide proxy or watchdog. */
    public synchronized void dispose() {
        if (disposed) return;
        disposed = true;
        startupOwner.dispose();
        ProxyBrain.clearListener(brainListener);
        MihomoCore.clearWatcher(coreWatcher);
        brainListener = null;
        coreWatcher = null;
    }

    /** Compatibility callers now share the one-shot background startup request. */
    public void autoUpdateSubs() { startup(); }
    public void restore() { startup(); }

    private void restore(StartupPlan plan) {
        final long token = startupRoutingToken;
        if (!startupCurrent() || !ProxyManager.isRoutingCurrent(token) || plan.selected == null || !ProxyManager.supported()) return;
        final ProxyEntry entry = plan.selected;
        WeakReference<ProxyCoordinator> target = new WeakReference<>(this);
        if (entry.directlyUsable()) {
            ProxyManager.apply(activity, entry, token, (ok, msg) -> {
                ProxyCoordinator current = target.get();
                if (current != null && current.startupCurrent() && ok) current.host.onProxyChanged();
            });
            return;
        }
        // Core binary validation is performed by start() on its background worker.
        MihomoCore.start(activity, entry, plan.peers, token, (ok, msg) -> {
            ProxyCoordinator current = target.get();
            if (current == null || !current.startupCurrent() || !ok) return;
            ProxyManager.applyLocal(current.activity, MihomoCore.port(), entry, token, (ok2, m2) -> {
                ProxyCoordinator owner = target.get();
                if (owner != null && owner.startupCurrent()) owner.host.onProxyChanged();
            });
        });
    }
}
