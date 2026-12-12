package com.mica.browser.proxy;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.mica.browser.app.AppExecutors;
import com.mica.browser.data.Prefs;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 节点智能调度。
 *
 * <ul>
 *   <li>并发测速：内核在线时通过 mihomo 的 /proxies/{name}/delay 走真实代理链路，离线时退化为 TCP 握手时延。</li>
 *   <li>自动选最快：测完立刻把最快的节点设到出口分组，不需要重启内核。</li>
 *   <li>断流看门狗：周期性探测当前节点，连续失败就自动换到可用的最快节点。</li>
 * </ul>
 */
public final class ProxyBrain {

    public interface SpeedCallback {
        void onDone(int tested, int ok, ProxyEntry best, String message);
    }

    public interface Listener {
        /** 看门狗自动切换成功。 */
        void onAutoSwitch(String from, String to, int ms);

        /** 全部节点都不可用。 */
        void onAllDead(String reason);
    }

    private static final String TAG = "ProxyBrain";

    /** 看门狗探测间隔。 */
    private static final long WATCH_MS = 15_000L;
    private static final int PROBE_TIMEOUT = 2600;
    private static final int FAIL_LIMIT = 2;

    private static final ExecutorService POOL =
            Executors.newFixedThreadPool(6, AppExecutors.factory("speed"));

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** 最近一次测速结果：key = ProxyEntry.id()。 */
    private static final Map<String, Integer> LAT = new ConcurrentHashMap<>();

    private static HandlerThread dogThread;
    private static Handler dogHandler;
    private static volatile Listener listener;
    private static volatile Context appCtx;
    private static int fails;
    private static volatile boolean switchedRecently;

    private ProxyBrain() {}

    public static synchronized void setListener(Listener l) {
        listener = l;
    }

    /** Only the current owner may detach; an old Activity must not clear its replacement. */
    public static synchronized void clearListener(Listener expected) {
        if (expected != null && listener == expected) listener = null;
    }

    public static void attach(Context c) {
        appCtx = c.getApplicationContext();
        if (Prefs.failover(appCtx) && MihomoCore.isRunning()) startWatchdog();
    }

    public static int latencyOf(ProxyEntry e) {
        if (e == null) return -1;
        Integer v = LAT.get(e.id());
        return v == null ? e.latencyMs : v;
    }

    // ------------------------------------------------------------ 测速

    /** 并发测速；内核在线走代理链路，否则退回 TCP。 */
    public static void testAll(final List<ProxyEntry> list, final SpeedCallback cb) {
        if (list == null || list.isEmpty()) {
            if (cb != null) cb.onDone(0, 0, null, I18n.s(R.string.p34_network_no_test_nodes));
            return;
        }
        final List<ProxyEntry> targets = new ArrayList<>(list);
        POOL.execute(() -> {
            final boolean viaCore = CoreApi.available();
            final CountDownLatch latch = new CountDownLatch(targets.size());
            final AtomicInteger ok = new AtomicInteger();
            for (ProxyEntry e : targets) {
                POOL.execute(() -> {
                    int ms = viaCore ? CoreApi.delay(e.name, PROBE_TIMEOUT) : tcpProbe(e);
                    if (ms > 0) {
                        LAT.put(e.id(), ms);
                        e.latencyMs = ms;
                        e.testError = "";
                        ok.incrementAndGet();
                    } else {
                        LAT.remove(e.id());
                        e.latencyMs = -1;
                        e.testError = "timeout";
                    }
                    latch.countDown();
                });
            }
            try {
                latch.await(25, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                // 忽略：测速被取消（切换节点/退出）时提前结束，结果按已完成的算
                Thread.currentThread().interrupt();
            }
            ProxyEntry best = fastestOf(targets);
            final int okCount = ok.get();
            final ProxyEntry fBest = best;
            String msg;
            if (okCount == 0) {
                msg = I18n.s(R.string.p34_network_all_unavailable);
            } else {
                msg = best == null ? I18n.s(R.string.p34_network_test_summary, targets.size(), okCount)
                        : I18n.s(R.string.p34_network_test_best, targets.size(), okCount, best.name, best.latencyMs);
            }
            final String fm = msg;
            MAIN.post(() -> {
                if (cb != null) cb.onDone(targets.size(), okCount, fBest, fm);
            });
        });
    }

    /** 测速并切换到最快节点。 */
    public static void pickFastest(final List<ProxyEntry> list, final SpeedCallback cb) {
        final long token = ProxyManager.beginRouting();
        testAll(list, (tested, ok, best, msg) -> {
            if (!ProxyManager.isRoutingCurrent(token)) {
                if (cb != null) cb.onDone(tested, ok, null, "Routing request superseded");
                return;
            }
            if (best == null) {
                if (cb != null) cb.onDone(tested, ok, null, msg);
                return;
            }
            final ProxyEntry target = best;
            POOL.execute(() -> {
                boolean done = MihomoCore.switchNode(target.name, token);
                MAIN.post(() -> {
                    if (!ProxyManager.isRoutingCurrent(token)) {
                        if (cb != null) cb.onDone(tested, ok, null, "Routing request superseded");
                        return;
                    }
                    if (cb != null) {
                        cb.onDone(tested, ok, target, done
                                ? I18n.s(R.string.p34_network_picked_fastest, tested, target.name, target.latencyMs)
                                : msg);
                    }
                });
            });
        });
    }

    private static boolean viaTarget(String name) {
        if (!MihomoCore.isRunning()) return false;
        return MihomoCore.switchNode(name);
    }

    private static ProxyEntry fastestOf(List<ProxyEntry> list) {
        ProxyEntry best = null;
        for (ProxyEntry e : list) {
            int ms = latencyOf(e);
            if (ms <= 0) continue;
            if (best == null || ms < latencyOf(best)) best = e;
        }
        return best;
    }

    private static int tcpProbe(ProxyEntry e) {
        if (e == null || e.server == null || e.server.isEmpty() || e.port <= 0) return -1;
        long start = SystemClock.elapsedRealtime();
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new java.net.InetSocketAddress(e.server, e.port), 3500);
            return (int) (SystemClock.elapsedRealtime() - start);
        } catch (Throwable t) {
            return -1;
        }
    }

    // ------------------------------------------------------------ 断流看门狗

    public static void startWatchdog() {
        if (dogHandler != null) return;
        dogThread = new HandlerThread("mica-watchdog");
        dogThread.start();
        dogHandler = new Handler(dogThread.getLooper());
        fails = 0;
        dogHandler.postDelayed(TICK, 6000);
        Log.i(TAG, "watchdog started");
    }

    public static void stopWatchdog() {
        if (dogHandler != null) {
            dogHandler.removeCallbacksAndMessages(null);
            dogHandler = null;
        }
        if (dogThread != null) {
            dogThread.quitSafely();
            dogThread = null;
        }
        fails = 0;
        Log.i(TAG, "watchdog stopped");
    }

    public static boolean watchdogRunning() {
        return dogHandler != null;
    }

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            try {
                probeOnce();
            } catch (Throwable t) {
                Log.w(TAG, "probe fail", t);
            }
            Handler h = dogHandler;
            if (h != null) h.postDelayed(this, WATCH_MS);
        }
    };

    private static void probeOnce() {
        final long token = MihomoCore.routingToken();
        if (!ProxyManager.isRoutingCurrent(token)) return;
        Context c = appCtx;
        if (c == null || !MihomoCore.isRunning() || !ProxyManager.viaCore) return;
        if (!Prefs.failover(c)) return;

        String cur = MihomoCore.target();
        if (cur.isEmpty() || MihomoCore.isGroupTarget(cur)) {
            // 出口是 url-test / fallback 组时由内核自己保活，这里只做兜底检查
            String now = CoreApi.now(MihomoCore.GROUP);
            if (now.isEmpty()) return;
            cur = now;
        }
        int ms = CoreApi.delay(cur, PROBE_TIMEOUT);
        if (!ProxyManager.isRoutingCurrent(token)) return;
        if (ms > 0) {
            fails = 0;
            switchedRecently = false;
            return;
        }
        fails++;
        Log.i(TAG, "probe failed for " + cur + " (" + fails + "/" + FAIL_LIMIT + ")");
        if (fails < FAIL_LIMIT) return;
        fails = 0;
        failover(c, cur, token);
    }

    private static void failover(Context c, String from, long token) {
        if (!ProxyManager.isRoutingCurrent(token)) return;
        List<ProxyEntry> all = candidates(c);
        if (all.isEmpty()) return;
        List<ProxyEntry> pool = new ArrayList<>();
        for (ProxyEntry e : all) {
            if (!e.name.equals(from)) pool.add(e);
        }
        if (pool.isEmpty()) pool = all;

        List<ProxyEntry> targets = pool;
        final CountDownLatch latch = new CountDownLatch(targets.size());
        for (ProxyEntry e : targets) {
            POOL.execute(() -> {
                int ms = CoreApi.delay(e.name, PROBE_TIMEOUT);
                if (ms > 0) {
                    LAT.put(e.id(), ms);
                    e.latencyMs = ms;
                }
                latch.countDown();
            });
        }
        try {
            latch.await(20, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            // 忽略：同上，批量测速被取消
            Thread.currentThread().interrupt();
        }
        if (!ProxyManager.isRoutingCurrent(token)) return;
        ProxyEntry best = fastestOf(targets);
        if (best == null) {
            Listener l = listener;
            if (l != null && !switchedRecently) {
                switchedRecently = true;
                MAIN.post(() -> {
                    if (listener == l && ProxyManager.isRoutingCurrent(token)) l.onAllDead(I18n.s(R.string.p34_network_network_unavailable));
                });
            }
            return;
        }
        if (MihomoCore.switchNode(best.name, token)) {
            final ProxyEntry nb = best;
            final String nf = from;
            Log.i(TAG, "failover " + from + " -> " + best.name);
            Listener l = listener;
            if (l != null) MAIN.post(() -> {
                if (listener == l && ProxyManager.isRoutingCurrent(token)) l.onAutoSwitch(nf, nb.name, nb.latencyMs);
            });
        }
    }

    /** 当前内核配置里存在的候选节点（同订阅）。 */
    private static List<ProxyEntry> candidates(Context c) {
        ProxyEntry cur = MihomoCore.currentEntry();
        String sub = cur == null || cur.subName == null ? "" : cur.subName;
        List<ProxyEntry> out = new ArrayList<>();
        for (ProxyEntry e : ProxyStore.entries(c)) {
            String es = e.subName == null ? "" : e.subName;
            if (es.equals(sub)) out.add(e);
        }
        if (out.isEmpty()) out.addAll(ProxyStore.entries(c));
        return out;
    }
}
