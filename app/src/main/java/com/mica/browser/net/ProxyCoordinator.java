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

    public ProxyCoordinator(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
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
                ProxyEntry e = MihomoCore.currentEntry();
                if (e == null) return;
                ProxyManager.applyLocal(activity, newPort, e, (ok, msg) -> {
                    if (disposed) return;
                    host.onProxyChanged();
                    host.toast(ok ? I18n.s(R.string.p34_module_core_recovered, e.name) : I18n.s(R.string.p34_module_recovery_failed, msg));
                });
            }

            @Override
            public void onDead(String reason) {
                if (disposed) return;
                ProxyManager.clear(activity, (ok, msg) -> {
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
        ProxyBrain.clearListener(brainListener);
        MihomoCore.clearWatcher(coreWatcher);
        brainListener = null;
        coreWatcher = null;
    }

    /** 启动时按需刷新过期订阅（12 小时一次，失败不打扰用户）。 */
    public void autoUpdateSubs() {
        if (disposed) return;
        if (!ProxyUpdater.hasDue(activity)) return;
        ProxyUpdater.update(activity, false, (n, changed, msg) -> {
            if (!disposed && n > 0 && changed > 0) host.onProxyChanged();
        });
    }

    /** 冷启动时恢复上次选中的代理节点（进程重启后 WebView 的代理覆盖会丢失）。 */
    public void restore() {
        if (disposed) return;
        if (!ProxyManager.supported()) return;
        final String id = ProxyStore.selectedId(activity);
        if (id == null || id.isEmpty()) return;

        ProxyEntry found = null;
        for (ProxyEntry x : ProxyStore.entries(activity)) {
            if (id.equals(x.id())) {
                found = x;
                break;
            }
        }
        if (found == null) return;
        final ProxyEntry entry = found;

        // 直连型节点（如 clash 的 DIRECT / 本地 socks）不需要起内核
        if (entry.directlyUsable()) {
            ProxyManager.apply(activity, entry, (ok, msg) -> {
                if (!disposed && ok) host.onProxyChanged();
            });
            return;
        }
        if (!MihomoCore.supported(activity)) return;

        // 同一订阅下的节点一起喂给内核，切节点时不用重启进程
        List<ProxyEntry> peers = new ArrayList<>();
        for (ProxyEntry x : ProxyStore.entries(activity)) {
            boolean same = entry.subName == null || entry.subName.isEmpty()
                    ? (x.subName == null || x.subName.isEmpty())
                    : entry.subName.equals(x.subName);
            if (same) peers.add(x);
        }
        MihomoCore.start(activity, entry, peers, (ok, msg) -> {
            if (disposed || !ok) return;
            ProxyManager.applyLocal(activity, MihomoCore.port(), entry, (ok2, m2) -> {
                if (!disposed) host.onProxyChanged();
            });
        });
    }
}
