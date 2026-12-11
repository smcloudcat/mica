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

/** 通过 WebView ProxyController 应用应用级代理。 */
public final class ProxyManager {

    public interface Callback {
        void onDone(boolean ok, String message);
    }

    private static final Executor EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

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
        if (!supported()) {
            cb.onDone(false, I18n.s(R.string.p34_network_unsupported_webview));
            return;
        }
        if (entry == null) {
            clear(ctx, cb);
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
        ProxyController.getInstance().setProxyOverride(config, EXEC, () -> MAIN.post(() -> {
            active = entry;
            activeError = "";
            viaCore = false;
            MihomoCore.stop();
            ProxyBrain.stopWatchdog();
            ProxyStore.setSelected(ctx, entry.id());
            cb.onDone(true, I18n.s(R.string.p34_network_proxy_enabled, entry.displayType(), entry.server, entry.port));
        }));
    }

    /** 把 WebView 指向内置内核的本地混合端口。 */
    public static void applyLocal(Context ctx, int port, ProxyEntry entry, Callback cb) {
        applyLocalActive(ctx, port, entry, entry == null ? "" : entry.id(), cb);
    }

    /**
     * 同 {@link #applyLocal}，但显示用的节点与持久化的选中项可以不同
     * （例如出口是"自动选择"分组，但下次启动仍需记住用的是哪个订阅）。
     */
    public static void applyLocalActive(Context ctx, int port, ProxyEntry activeEntry, String persistId, Callback cb) {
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
        ProxyController.getInstance().setProxyOverride(config, EXEC, () -> MAIN.post(() -> {
            active = activeEntry;
            activeError = "";
            viaCore = true;
            ProxyStore.setSelected(ctx, persistId == null ? "" : persistId);
            if (Prefs.failover(ctx)) ProxyBrain.startWatchdog();
            else ProxyBrain.stopWatchdog();
            cb.onDone(true, activeEntry == null ? I18n.s(R.string.p34_network_core_proxy_enabled)
                    : I18n.s(R.string.p34_network_core_node_enabled, activeEntry.displayType(), activeEntry.name));
        }));
    }

    public static void clear(Context ctx, Callback cb) {
        if (!supported()) {
            cb.onDone(false, I18n.s(R.string.p34_network_unsupported_proxy));
            return;
        }
        ProxyConfig config = new ProxyConfig.Builder().build();
        ProxyController.getInstance().setProxyOverride(config, EXEC, () -> MAIN.post(() -> {
            active = null;
            activeError = "";
            viaCore = false;
            MihomoCore.stop();
            ProxyBrain.stopWatchdog();
            ProxyStore.setSelected(ctx, "");
            cb.onDone(true, I18n.s(R.string.p34_network_proxy_off));
        }));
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
