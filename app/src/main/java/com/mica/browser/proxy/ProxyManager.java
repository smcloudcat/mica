package com.mica.browser.proxy;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;

import com.mica.browser.data.Prefs;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Applies the process-wide WebView proxy.
 * Token overloads retain the intent captured before asynchronous startup/core work.
 * Superseded work reports cancellation rather than success, without publishing route state.
 * Already-submitted
 * ProxyController operations cannot be revoked; guards protect subsequent submissions
 * and application state publication, not every in-flight network effect.
 */
public final class ProxyManager {

    public interface Callback {
        void onDone(boolean ok, String message);
    }

    private static final Executor EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final RoutingEpoch ROUTING = new RoutingEpoch();

    /** Begin user intent before scheduling any asynchronous routing work. */
    public static long beginRouting() { return ROUTING.begin(); }
    public static long routingEpoch() { return ROUTING.current(); }
    public static boolean isRoutingCurrent(long token) { return ROUTING.isCurrent(token); }
    public static boolean commitRouting(long token, Runnable effect) { return ROUTING.commit(token, effect); }

    private static final RoutingPersistence PERSISTENCE = new RoutingPersistence(ROUTING,
            Executors.newSingleThreadExecutor(), task -> {
                if (!MAIN.post(task)) throw new java.util.concurrent.RejectedExecutionException("main shutdown");
            }, failure -> com.mica.browser.app.Logs.w("proxy", "Selection result dispatch rejected", failure));

    private static void persistSelected(long token, Context ctx, String id, Callback cb, String message) {
        Context app = ctx.getApplicationContext();
        PERSISTENCE.submit(token, () -> ProxyStore.setSelectedChecked(app, id), (ok, error) -> {
            if (isRoutingCurrent(token)) activeError = ok ? "" : error;
            cb.onDone(ok, ok ? message : error);
        });
    }

    private static void cancelled(Callback cb) {
        MAIN.post(() -> cb.onDone(false, "Routing request superseded"));
    }

    private static final RoutingDispatch DISPATCH = new RoutingDispatch(ROUTING, task -> {
        if (!MAIN.post(task)) throw new java.util.concurrent.RejectedExecutionException("main shutdown");
    }, failure -> com.mica.browser.app.Logs.w("proxy", "Routing result dispatch rejected", failure));

    private static void submitOverride(long token, ProxyConfig config, Runnable completion, Callback cb) {
        DISPATCH.submit(token, done -> ProxyController.getInstance().setProxyOverride(config, EXEC, done),
                completion, () -> cb.onDone(false, "Routing request superseded"));
    }

    public static volatile ProxyEntry active;
    public static volatile String activeError = "";
    /** 当前代理是否经由内置内核（SS/VMess/Trojan 等）。 */
    public static volatile boolean viaCore;

    private ProxyManager() {}

    public static boolean supported() {
        try {
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void apply(Context ctx, ProxyEntry entry, Callback cb) {
        apply(ctx, entry, beginRouting(), cb);
    }

    public static void apply(Context ctx, ProxyEntry entry, long token, Callback cb) {
        if (!isRoutingCurrent(token)) { cancelled(cb); return; }
        if (!supported()) {
            cb.onDone(false, I18n.s(R.string.p34_network_unsupported_webview));
            return;
        }
        if (entry == null) {
            clear(ctx, token, cb);
            return;
        }
        if (!entry.directlyUsable()) {
            cb.onDone(false, I18n.s(R.string.p34_network_requires_core, entry.displayType()));
            return;
        }
        ProxyConfig config = new ProxyConfig.Builder()
                .addProxyRule(entry.proxyUrl())
                .addBypassRule("localhost")
                .addBypassRule("127.0.0.1")
                .addBypassRule("*.local")
                .build();
        submitOverride(token, config, () -> {
            active = entry;
            activeError = "";
            viaCore = false;
            MihomoCore.stop();
            ProxyBrain.stopWatchdog();
            persistSelected(token, ctx, entry.id(), cb,
                    I18n.s(R.string.p34_network_proxy_enabled, entry.displayType(), entry.server, entry.port));
        }, cb);
    }

    /** 把 WebView 指向内置内核的本地混合端口。 */
    public static void applyLocal(Context ctx, int port, ProxyEntry entry, Callback cb) {
        applyLocal(ctx, port, entry, beginRouting(), cb);
    }

    public static void applyLocal(Context ctx, int port, ProxyEntry entry, long token, Callback cb) {
        applyLocalActive(ctx, port, entry, entry == null ? "" : entry.id(), token, cb);
    }

    /**
     * 同 {@link #applyLocal}，但显示用的节点与持久化的选中项可以不同
     * （例如出口是"自动选择"分组，但下次启动仍需记住用的是哪个订阅）。
     */
    public static void applyLocalActive(Context ctx, int port, ProxyEntry activeEntry, String persistId, Callback cb) {
        applyLocalActive(ctx, port, activeEntry, persistId, beginRouting(), cb);
    }

    public static void applyLocalActive(Context ctx, int port, ProxyEntry activeEntry, String persistId, long token, Callback cb) {
        if (!isRoutingCurrent(token)) { cancelled(cb); return; }
        if (!supported()) {
            cb.onDone(false, I18n.s(R.string.p34_network_unsupported_webview));
            return;
        }
        ProxyConfig config = new ProxyConfig.Builder()
                .addProxyRule("http://127.0.0.1:" + port)
                .addBypassRule("localhost")
                .addBypassRule("127.0.0.1")
                .addBypassRule("*.local")
                .build();
        submitOverride(token, config, () -> {
            active = activeEntry;
            activeError = "";
            viaCore = true;
            if (Prefs.failover(ctx)) ProxyBrain.startWatchdog();
            else ProxyBrain.stopWatchdog();
            persistSelected(token, ctx, persistId == null ? "" : persistId, cb,
                    activeEntry == null ? I18n.s(R.string.p34_network_core_proxy_enabled)
                    : I18n.s(R.string.p34_network_core_node_enabled, activeEntry.displayType(), activeEntry.name));
        }, cb);
    }

    public static void clear(Context ctx, Callback cb) {
        clear(ctx, beginRouting(), cb);
    }

    public static void clear(Context ctx, long token, Callback cb) {
        if (!isRoutingCurrent(token)) { cancelled(cb); return; }
        if (!supported()) {
            cb.onDone(false, I18n.s(R.string.p34_network_unsupported_proxy));
            return;
        }
        ProxyConfig config = new ProxyConfig.Builder().build();
        submitOverride(token, config, () -> {
            active = null;
            activeError = "";
            viaCore = false;
            MihomoCore.stop();
            ProxyBrain.stopWatchdog();
            persistSelected(token, ctx, "", cb, I18n.s(R.string.p34_network_proxy_off));
        }, cb);
    }

    /** TCP 连接测试（适用于任意节点，判断服务器端口是否可达）。 */
    public static void testLatency(ProxyEntry e, LatencyCallback cb) {
        if (e == null || e.server == null || e.server.isEmpty() || e.port <= 0) {
            MAIN.post(() -> cb.onResult(e, -1, I18n.s(R.string.p34_network_invalid_address)));
            return;
        }
        e.testing = true;
        EXEC.execute(() -> {
            long start = System.currentTimeMillis();
            int result = -1;
            String err = "";
            try (java.net.Socket s = new java.net.Socket()) {
                s.connect(new java.net.InetSocketAddress(e.server, e.port), 3500);
                result = (int) (System.currentTimeMillis() - start);
            } catch (Exception ex) {
                err = ex.getClass().getSimpleName();
            }
            final int r = result;
            final String fe = err;
            MAIN.post(() -> {
                e.testing = false;
                e.latencyMs = r;
                e.testError = fe;
                cb.onResult(e, r, fe);
            });
        });
    }

    public interface LatencyCallback {
        void onResult(ProxyEntry e, int ms, String error);
    }
}
