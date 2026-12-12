package com.mica.browser.proxy;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.mica.browser.app.AppExecutors;
import com.mica.browser.app.Logs;
import com.mica.browser.data.Prefs;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/**
 * 内置 Clash.Meta(mihomo) 内核管理。
 *
 * <p>SS / VMess / Trojan / VLESS 等加密协议无法直接交给 WebView，
 * 这里把 mihomo 作为独立进程启动并监听本机混合端口，
 * 再由 {@link ProxyManager} 把 WebView 流量指向 127.0.0.1:端口。</p>
 */
public final class MihomoCore {

    public interface Callback {
        void onDone(boolean ok, String message);
    }

    /** 内核运行状态监听（崩溃重启 / 彻底失败）。 */
    public interface Watcher {
        void onRestarting(int attempt, long delayMs);

        void onRestarted(int newPort);

        void onDead(String reason);
    }

    private static final String TAG = "MihomoCore";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int BASE_PORT = 7899;
    private static final int LOG_LIMIT = 6000;
    private static final int MAX_RESTARTS = 3;

    /** 出口分组名（规则命中后统一走到这里）。 */
    public static final String GROUP = "MICA";
    /** 自动测速分组：内核按间隔持续测速，始终用最快的节点。 */
    public static final String GROUP_AUTO = "自动选择";
    /** 故障转移分组：当前节点探测失败时自动切到下一个可用节点。 */
    public static final String GROUP_FAIL = "故障转移";

    private static final String TEST_URL = "http://www.gstatic.com/generate_204";
    private static volatile String target = GROUP_AUTO;
    private static volatile List<String> cnDomains;

    private static volatile Process process;
    private static Thread reader;
    private static final StringBuilder LOG = new StringBuilder();

    public static volatile boolean running;
    private static volatile int port;

    private static volatile int generation;
    private static volatile boolean userStopped = true;
    private static volatile int restarts;
    private static volatile Watcher watcher;

    private static volatile long routeToken;
    public static long routingToken() { return routeToken; }
    public static void adoptRoutingToken(long token) {
        ProxyManager.commitRouting(token, () -> routeToken = token);
    }
    private static final Object BOOT_LOCK = new Object();
    private static volatile Context appCtx;
    private static volatile ProxyEntry lastEntry;
    private static volatile List<ProxyEntry> lastPeers;

    private MihomoCore() {}

    public static synchronized void setWatcher(Watcher w) {
        watcher = w;
    }

    /** Only the current owner may detach; an old Activity must not clear its replacement. */
    public static synchronized void clearWatcher(Watcher expected) {
        if (expected != null && watcher == expected) watcher = null;
    }

    public static ProxyEntry currentEntry() {
        return lastEntry;
    }

    /** 出口分组当前选中的节点（或分组名）。 */
    public static String target() {
        return target;
    }

    public static void setTarget(String name) {
        if (name != null && !name.isEmpty()) target = name;
    }

    public static boolean isGroupTarget(String name) {
        return GROUP_AUTO.equals(name) || GROUP_FAIL.equals(name);
    }

    /**
     * 在线切换出口节点，不重启内核。
     *
     * @return 成功返回 true（节点不在当前配置里会失败，调用方自行决定是否重启内核）
     */
    public static boolean switchNode(String name) {
        return switchNode(name, ProxyManager.routingEpoch());
    }

    public static boolean switchNode(String name, long token) {
        if (name == null || name.isEmpty() || !running || !ProxyManager.isRoutingCurrent(token)) return false;
        if (!CoreApi.select(GROUP, name)) return false;
        return ProxyManager.commitRouting(token, () -> {
            target = name;
            routeToken = token;
            appendLog("Selected output node: " + name + "\n");
        });
    }

    public static int restartCount() {
        return restarts;
    }

    public static int sessionGeneration() { return generation; }

    public static boolean isRunning() {
        return running;
    }

    public static int port() {
        return port;
    }

    public static String log() {
        synchronized (LOG) {
            return LOG.toString();
        }
    }

    /** 支持的 ABI，没有对应内置二进制时返回空串。 */
    public static String abi() {
        String[] list = Build.SUPPORTED_ABIS;
        if (list == null) return "";
        for (String a : list) {
            if ("arm64-v8a".equals(a) || "x86_64".equals(a)) return a;
        }
        return "";
    }

    /**
     * 本安装包是否内置了内核二进制。
     *
     * <p>精简版（构建时 {@code -Plite} 排除了 libmihomo.so）恒为 false；
     * 判定依据是文件真实存在，所以内核被意外破坏时也不会误判成「有」。</p>
     */
    public static boolean bundled(Context c) {
        File bin = binary(c);
        return bin != null && bin.length() > 40L * 1024 * 1024;
    }

    public static boolean supported(Context c) {
        return bundled(c);
    }

    /**
     * 内置内核路径。
     * mihomo 以 libmihomo.so 打包，安装后位于 nativeLibraryDir，
     * 只有该目录下的文件才允许被 app 直接执行（Android 10+ W^X 限制）。
     */
    private static File binary(Context c) {
        if (abi().isEmpty()) return null;
        File f = new File(c.getApplicationInfo().nativeLibraryDir, "libmihomo.so");
        return f.exists() ? f : null;
    }

    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), "core");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** 启动内核并把回调抛到主线程。 */
    public static void start(Context ctx, ProxyEntry selected, List<ProxyEntry> peers, Callback cb) {
        start(ctx, selected, peers, ProxyManager.beginRouting(), cb);
    }

    public static void start(Context ctx, ProxyEntry selected, List<ProxyEntry> peers, long token, Callback cb) {
        if (!ProxyManager.isRoutingCurrent(token)) {
            MAIN.post(() -> cb.onDone(false, "Routing request superseded"));
            return;
        }
        if (selected == null && (peers == null || peers.isEmpty())) {
            cb.onDone(false, I18n.s(R.string.p34_network_node_empty));
            return;
        }
        Context app = ctx.getApplicationContext();
        AppExecutors.run(() -> {
            String err;
            synchronized (BOOT_LOCK) {
                if (!ProxyManager.isRoutingCurrent(token)) err = "Routing request superseded";
                else if (!supported(app)) err = bundled(app)
                        ? I18n.s(R.string.p34_network_core_incomplete)
                        : I18n.s(R.string.p34_network_lite_core);
                else {
                    appCtx = app;
                    lastEntry = selected;
                    lastPeers = peers;
                    routeToken = token;
                    err = boot(token);
                }
            }
            final String e = err;
            MAIN.post(() -> {
                if (!ProxyManager.isRoutingCurrent(token)) cb.onDone(false, "Routing request superseded");
                else cb.onDone(e.isEmpty(), e.isEmpty() ? I18n.s(R.string.p34_network_core_ready, port) : e);
            });
        });
    }

    /** 真正拉起内核并等到端口就绪，返回错误描述（空串=成功）。 */
    private static String boot(long token) {
        if (!ProxyManager.isRoutingCurrent(token)) return "Routing request superseded";
        Context app = appCtx;
        ProxyEntry selected = lastEntry;
        List<ProxyEntry> peers = lastPeers;
        if (app == null || (selected == null && (peers == null || peers.isEmpty()))) return I18n.s(R.string.p34_network_node_empty);
        String err = "";
        try {
            stopInternal();
            prepareBinary(app);
            int p = pickPort();
            File cfg = new File(dir(app), "config.yaml");
            writeText(cfg, buildConfig(app, selected, peers, p));
            if (!ProxyManager.isRoutingCurrent(token)) return "Routing request superseded";
            launch(app, cfg, p);
            if (!waitPort(p, 9000)) {
                String tail = tailError();
                err = tail.isEmpty() ? I18n.s(R.string.p34_network_core_start_failed)
                        : I18n.s(R.string.p34_network_core_start_detail, tail);
                stopInternal();
            } else if (!ProxyManager.isRoutingCurrent(token)) {
                stopInternal();
                return "Routing request superseded";
            } else {
                if (!ProxyManager.commitRouting(token, () -> {
                    port = p;
                    running = true;
                    restarts = 0;
                    userStopped = false;
                })) {
                    stopInternal();
                    return "Routing request superseded";
                }
                String want = (selected != null && !Prefs.autoBest(app)) ? selected.name : GROUP_AUTO;
                if (!ProxyManager.isRoutingCurrent(token)) return "Routing request superseded";
                boolean selectedOk = CoreApi.select(GROUP, want);
                if (!selectedOk && ProxyManager.isRoutingCurrent(token)) CoreApi.select(GROUP, GROUP_AUTO);
                final String actual = selectedOk ? want : GROUP_AUTO;
                ProxyManager.commitRouting(token, () -> target = actual);
                // 全局模式下 GLOBAL 组默认是 DIRECT，需要指到出口组
                if (ProxyManager.isRoutingCurrent(token) && "global".equals(Prefs.routeMode(app))) {
                    CoreApi.select("GLOBAL", GROUP);
                }
            }
        } catch (Throwable t) {
            err = t.getMessage() == null ? t.toString() : t.getMessage();
            stopInternal();
        }
        return err;
    }

    /** 看门狗检测到内核非预期退出后重启，成功后通知外部重新指向新端口。 */
    private static void restartAsync(int attempt) {
        final long token = routeToken;
        if (!ProxyManager.isRoutingCurrent(token)) return;
        long delay = 700L * (1L << (attempt - 1));
        restarts = attempt;
        appendLog("内核异常退出，第 " + attempt + " 次自动重启（" + delay + "ms 后）\n");
        Watcher w = watcher;
        if (w != null) MAIN.post(() -> {
            if (watcher == w && ProxyManager.isRoutingCurrent(token)) w.onRestarting(attempt, delay);
        });
        MAIN.postDelayed(() -> AppExecutors.run(() -> {
            String err;
            synchronized (BOOT_LOCK) {
                if (!ProxyManager.isRoutingCurrent(token)) return;
                err = boot(token);
            }
            if (!ProxyManager.isRoutingCurrent(token)) return;
            if (err.isEmpty()) {
                appendLog("内核已自动恢复 · 端口 " + port + "\n");
                Watcher w2 = watcher;
                final int np = port;
                if (w2 != null) MAIN.post(() -> {
                    if (watcher == w2 && ProxyManager.isRoutingCurrent(token)) w2.onRestarted(np);
                });
            } else if (attempt < MAX_RESTARTS) {
                restartAsync(attempt + 1);
            } else {
                giveUp(err);
            }
        }), delay);
    }

    private static void giveUp(String reason) {
        final long token = routeToken;
        if (!ProxyManager.isRoutingCurrent(token)) return;
        running = false;
        userStopped = true;
        appendLog("内核重启失败，代理已回退直连：" + reason + "\n");
        Watcher w = watcher;
        if (w != null) MAIN.post(() -> {
            if (watcher == w && ProxyManager.isRoutingCurrent(token)) w.onDead(reason);
        });
    }

    private static void appendLog(String s) {
        synchronized (LOG) {
            LOG.append(s);
            if (LOG.length() > LOG_LIMIT) LOG.delete(0, LOG.length() - LOG_LIMIT);
        }
        Log.i(TAG, s.trim());
    }

    public static void stop() {
        stopInternal();
        restarts = 0;
    }

    private static void stopInternal() {
        running = false;
        userStopped = true;
        generation++;
        Process p = process;
        process = null;
        if (p != null) {
            try {
                final Process fp = p;
                fp.destroy();
                // 独立线程等待退出后强杀：不能进 IO 池，池满时会延迟强杀导致内核僵尸残留
                AppExecutors.daemon("mihomo-stop", () -> {
                    try {
                        if (!fp.waitFor(1200, TimeUnit.MILLISECONDS)) fp.destroyForcibly();
                    } catch (Throwable e) {
                        // 忽略：进程可能已自己退出，waitFor 抛异常说明目标已不存在
                    }
                });
            } catch (Throwable e) {
                Logs.w("mihomo", "结束内核进程失败", e);
            }
        }
        Thread r = reader;
        reader = null;
        if (r != null) r.interrupt();
    }

    // ------------------------------------------------------------ 配置生成

    private static final class Cfg {
        String yaml = "";
        String target = "";
        final List<String> names = new ArrayList<>();
    }

    private static String buildConfig(Context c, ProxyEntry sel, List<ProxyEntry> peers, int p)
            throws java.io.IOException {
        boolean autoBest = Prefs.autoBest(c);
        boolean global = "global".equals(Prefs.routeMode(c));
        StringBuilder sb = new StringBuilder(16384);
        sb.append("# generated by Mica browser\n");
        sb.append("mixed-port: ").append(p).append('\n');
        sb.append("allow-lan: false\n");
        sb.append("bind-address: 127.0.0.1\n");
        sb.append("mode: ").append(global ? "global" : "rule").append('\n');
        sb.append("log-level: warning\n");
        sb.append("ipv6: false\n");
        sb.append("unified-delay: true\n");
        sb.append("tcp-concurrent: true\n");
        sb.append("find-process-mode: off\n");
        sb.append("external-controller: 127.0.0.1:").append(p + 100).append('\n');
        // fake-ip：域名在本地直接命中规则，避免 DNS 泄漏，规则分流才准
        sb.append("dns:\n");
        sb.append("  enable: true\n");
        sb.append("  ipv6: false\n");
        sb.append("  enhanced-mode: fake-ip\n");
        sb.append("  fake-ip-range: 198.18.0.1/16\n");
        sb.append("  default-nameserver:\n");
        sb.append("    - 223.5.5.5\n");
        sb.append("    - 119.29.29.29\n");
        sb.append("  fake-ip-filter:\n");
        sb.append("    - '*.lan'\n");
        sb.append("    - '*.local'\n");
        sb.append("    - 'localhost.ptlogin2.qq.com'\n");
        sb.append("  nameserver:\n");
        sb.append("    - 223.5.5.5\n");
        sb.append("    - 119.29.29.29\n");
        sb.append("    - https://dns.alidns.com/dns-query\n");
        sb.append("  fallback:\n");
        sb.append("    - https://1.1.1.1/dns-query\n");
        sb.append("    - https://dns.google/dns-query\n");
        sb.append("  fallback-filter:\n");
        sb.append("    geoip: false\n");
        sb.append("    ipcidr:\n");
        sb.append("      - 240.0.0.0/4\n");

        String subYaml = sel == null || sel.subName == null || sel.subName.isEmpty()
                ? "" : ProxyStore.subYamlChecked(c, sel.subName);
        Cfg cfg = new Cfg();
        if (!subYaml.isEmpty()) {
            String block = extractProxies(subYaml);
            if (!block.isEmpty()) {
                cfg.yaml = block;
                cfg.target = sel.name;
                cfg.names.addAll(namesFrom(block));
            }
        }
        if (cfg.yaml.isEmpty()) {
            Cfg g = generateProxies(peers, sel);
            cfg.yaml = g.yaml;
            cfg.target = g.target;
            cfg.names.addAll(g.names);
        }
        sb.append(cfg.yaml);

        if (cfg.names.isEmpty()) {
            sb.append("rules:\n  - MATCH,DIRECT\n");
            return sb.toString();
        }

        // 节点顺序：显式选中的排在最前（select 组默认项优先）
        List<String> ordered = new ArrayList<>();
        if (!autoBest && cfg.target != null && cfg.names.contains(cfg.target)) ordered.add(cfg.target);
        for (String n : cfg.names) if (!ordered.contains(n)) ordered.add(n);

        sb.append("proxy-groups:\n");
        // 自动测速组：内核按 interval 持续测速，始终用最快的节点
        sb.append("  - name: ").append(quote(GROUP_AUTO)).append('\n');
        sb.append("    type: url-test\n");
        sb.append("    url: ").append(quote(TEST_URL)).append('\n');
        sb.append("    interval: 300\n");
        sb.append("    tolerance: 50\n");
        sb.append("    lazy: false\n");
        sb.append("    proxies:\n");
        for (String n : ordered) sb.append("      - ").append(quote(n)).append('\n');
        // 故障转移组：当前节点探测失败时自动换下一个
        sb.append("  - name: ").append(quote(GROUP_FAIL)).append('\n');
        sb.append("    type: fallback\n");
        sb.append("    url: ").append(quote(TEST_URL)).append('\n');
        sb.append("    interval: 120\n");
        sb.append("    proxies:\n");
        for (String n : ordered) sb.append("      - ").append(quote(n)).append('\n');
        // 出口组：规则命中后走这里
        sb.append("  - name: ").append(quote(GROUP)).append('\n');
        sb.append("    type: select\n");
        sb.append("    proxies:\n");
        if (autoBest) sb.append("      - ").append(quote(GROUP_AUTO)).append('\n');
        sb.append("      - ").append(quote(GROUP_FAIL)).append('\n');
        sb.append("      - \"DIRECT\"\n");
        for (String n : ordered) sb.append("      - ").append(quote(n)).append('\n');
        if (!autoBest) sb.append("      - ").append(quote(GROUP_AUTO)).append('\n');

        // 规则：国内直连、国外走代理
        sb.append("rules:\n");
        sb.append("  - DOMAIN-SUFFIX,cn,DIRECT\n");
        for (String d : cnDomains(c)) {
            sb.append("  - DOMAIN-SUFFIX,").append(d).append(",DIRECT\n");
        }
        sb.append("  - IP-CIDR,127.0.0.0/8,DIRECT,no-resolve\n");
        sb.append("  - IP-CIDR,10.0.0.0/8,DIRECT,no-resolve\n");
        sb.append("  - IP-CIDR,172.16.0.0/12,DIRECT,no-resolve\n");
        sb.append("  - IP-CIDR,192.168.0.0/16,DIRECT,no-resolve\n");
        sb.append("  - IP-CIDR,100.64.0.0/10,DIRECT,no-resolve\n");
        sb.append("  - IP-CIDR,169.254.0.0/16,DIRECT,no-resolve\n");
        sb.append("  - MATCH,").append(GROUP).append('\n');
        return sb.toString();
    }

    /** 内置的国内常见域名表（资产 cn_domains.txt），只读一次。 */
    private static List<String> cnDomains(Context c) {
        List<String> cached = cnDomains;
        if (cached != null) return cached;
        List<String> out = new ArrayList<>();
        try (InputStream in = c.getAssets().open("cn_domains.txt")) {
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(in, "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                String s = line.trim();
                if (s.isEmpty() || s.startsWith("#")) continue;
                if (s.startsWith("+.")) s = s.substring(2);
                if (s.startsWith(".")) s = s.substring(1);
                if (!s.isEmpty()) out.add(s);
            }
        } catch (Throwable t) {
            Log.w(TAG, "load cn_domains fail", t);
        }
        cnDomains = out;
        return out;
    }

    /** 从 proxies 段里抓出节点名，供 select 组引用。 */
    private static List<String> namesFrom(String block) {
        List<String> out = new ArrayList<>();
        for (String line : block.replace("\r", "").split("\n")) {
            String t = line.trim();
            String v = null;
            if (t.startsWith("- name:")) {
                v = t.substring("- name:".length()).trim();
            } else if (t.startsWith("- {") && t.contains("name:")) {
                v = t.substring(t.indexOf("name:") + 5).trim();
                int comma = v.indexOf(',');
                if (comma > 0) v = v.substring(0, comma).trim();
                if (v.endsWith("}")) v = v.substring(0, v.length() - 1).trim();
            }
            if (v == null || v.isEmpty()) continue;
            if (v.length() >= 2 && (v.charAt(0) == '"' || v.charAt(0) == '\'')) {
                char q = v.charAt(0);
                if (v.charAt(v.length() - 1) == q) v = v.substring(1, v.length() - 1);
            }
            if (!v.isEmpty()) out.add(v);
        }
        return out;
    }

    /** 从订阅原文里只取出 proxies 段，其余配置由我们接管。 */
    private static String extractProxies(String yaml) {
        String[] lines = yaml.replace("\r", "").split("\n");
        StringBuilder sb = new StringBuilder();
        boolean in = false;
        for (String line : lines) {
            if (!in) {
                String trim = line.trim();
                if (indentOf(line) == 0 && trim.startsWith("proxies:")) {
                    String rest = trim.substring("proxies:".length()).trim();
                    if (rest.isEmpty()) {
                        in = true;
                        sb.append("proxies:\n");
                    }
                }
                continue;
            }
            if (line.trim().isEmpty()) {
                sb.append(line).append('\n');
                continue;
            }
            if (indentOf(line) == 0) break;
            sb.append(line).append('\n');
        }
        // 至少要有一个节点
        return sb.indexOf("- ") >= 0 ? sb.toString() : "";
    }

    /** 订阅原文不可用时的兜底：用解析后的节点字段拼配置。 */
    private static Cfg generateProxies(List<ProxyEntry> peers, ProxyEntry sel) {
        Cfg out = new Cfg();
        List<ProxyEntry> all = new ArrayList<>();
        if (sel != null) all.add(sel);
        if (peers != null) {
            for (ProxyEntry e : peers) {
                if (e == null || e == sel) continue;
                all.add(e);
            }
        }
        Set<String> used = new HashSet<>();
        Set<String> seen = new HashSet<>();
        StringBuilder sb = new StringBuilder("proxies:\n");
        for (int i = 0; i < all.size(); i++) {
            ProxyEntry e = all.get(i);
            String t = e.type == null ? "" : e.type.toLowerCase(Locale.ROOT);
            if (t.equals("socks")) t = "socks5";
            if (!coreType(t)) continue;
            if (e.server == null || e.server.isEmpty() || e.port <= 0) continue;
            if (!seen.add(e.id())) continue;   // 同一个节点可能同时出现在 selected 与 peers 里
            String name = e.name == null || e.name.isEmpty() ? ("节点" + i) : e.name;
            if (used.isEmpty()) {
                out.target = name;
            } else if (used.contains(name)) {
                name = unique(used, name);
            }
            used.add(name);
            out.names.add(name);
            sb.append("  - name: ").append(quote(name)).append('\n');
            sb.append("    type: ").append(t).append('\n');
            sb.append("    server: ").append(quote(e.server)).append('\n');
            sb.append("    port: ").append(e.port).append('\n');
            appendParams(sb, t, e);
        }
        if (used.isEmpty()) {
            // 一个节点都拼不出来：给个哑节点占位，避免内核因缺少 proxies 起不来
            sb.append("  - name: \"直连\"\n    type: socks5\n    server: 127.0.0.1\n    port: 1\n");
            out.target = "直连";
            out.names.add("直连");
        }
        out.yaml = sb.toString();
        return out;
    }

    private static void appendParams(StringBuilder sb, String t, ProxyEntry e) {
        switch (t) {
            case "socks5":
                // Standard UDP relay is required by the system TUN; servers must support it.
                sb.append("    udp: true\n");
                if (!or(e.password, "").isEmpty()) {
                    sb.append("    password: ").append(quote(e.password)).append('\n');
                }
                break;
            case "ss":
                sb.append("    cipher: ").append(quote(or(e.cipher, "aes-256-gcm"))).append('\n');
                sb.append("    password: ").append(quote(e.password)).append('\n');
                sb.append("    udp: true\n");
                break;
            case "ssr":
                sb.append("    cipher: ").append(quote(or(e.cipher, "aes-256-cfb"))).append('\n');
                sb.append("    password: ").append(quote(e.password)).append('\n');
                sb.append("    protocol: origin\n    obfs: plain\n");
                break;
            case "vmess":
                sb.append("    uuid: ").append(quote(e.uuid)).append('\n');
                sb.append("    alterId: 0\n    cipher: auto\n    udp: true\n");
                if (e.tls) sb.append("    tls: true\n");
                if (!or(e.sni, "").isEmpty()) sb.append("    servername: ").append(quote(e.sni)).append('\n');
                sb.append("    network: ").append(quote(or(e.network, "tcp"))).append('\n');
                break;
            case "vless":
                sb.append("    uuid: ").append(quote(e.uuid)).append('\n');
                sb.append("    udp: true\n");
                if (e.tls) sb.append("    tls: true\n");
                if (!or(e.sni, "").isEmpty()) sb.append("    servername: ").append(quote(e.sni)).append('\n');
                sb.append("    network: ").append(quote(or(e.network, "tcp"))).append('\n');
                break;
            case "trojan":
                sb.append("    password: ").append(quote(e.password)).append('\n');
                sb.append("    udp: true\n    skip-cert-verify: true\n");
                if (!or(e.sni, "").isEmpty()) sb.append("    sni: ").append(quote(e.sni)).append('\n');
                break;
            case "hysteria2":
                sb.append("    password: ").append(quote(e.password)).append('\n');
                sb.append("    skip-cert-verify: true\n");
                if (!or(e.sni, "").isEmpty()) sb.append("    sni: ").append(quote(e.sni)).append('\n');
                break;
            default:
                if (!or(e.password, "").isEmpty()) {
                    sb.append("    password: ").append(quote(e.password)).append('\n');
                }
                break;
        }
    }

    private static boolean coreType(String t) {
        switch (t) {
            case "ss": case "ssr": case "vmess": case "vless": case "trojan":
            case "hysteria": case "hysteria2": case "tuic": case "http":
            case "https": case "socks5": case "wireguard": case "anytls":
                return true;
            default:
                return false;
        }
    }

    private static int indentOf(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        return i;
    }

    private static String quote(String s) {
        String v = s == null ? "" : s;
        v = v.replace("\\", "\\\\").replace("\"", "\\\"");
        return "\"" + v + "\"";
    }

    private static String or(String v, String def) {
        return v == null || v.isEmpty() ? def : v;
    }

    private static String unique(Set<String> used, String name) {
        String n = name;
        int i = 2;
        while (used.contains(n)) n = name + "-" + i++;
        return n;
    }

    private static void writeText(File f, String s) throws Exception {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes("UTF-8"));
        }
    }

    private static void prepareBinary(Context c) throws Exception {
        File bin = binary(c);
        if (bin == null) throw new Exception(I18n.s(R.string.p34_network_core_missing_abi, abi()));
        bin.setExecutable(true, false);
        synchronized (LOG) {
            LOG.setLength(0);
            LOG.append("内置内核：").append(bin.getAbsolutePath())
                    .append("（").append(bin.length() / 1024 / 1024).append(" MB）\n");
        }
    }

    private static int pickPort() {
        for (int i = 0; i < 16; i++) {
            int p = BASE_PORT + i;
            try (ServerSocket ss = new ServerSocket()) {
                ss.setReuseAddress(false);
                ss.bind(new InetSocketAddress("127.0.0.1", p));
                return p;
            } catch (Throwable e) {
                // 忽略：端口被占用说明要换下一个，属探测流程本身
                Logs.d("mihomo", "端口 " + p + " 不可用", e);
            }
        }
        return BASE_PORT;
    }

    private static void launch(Context c, File cfg, int p) throws Exception {
        File bin = binary(c);
        if (bin == null) throw new Exception(I18n.s(R.string.p34_network_core_missing));
        bin.setExecutable(true, false);
        ProcessBuilder pb = new ProcessBuilder(bin.getAbsolutePath(),
                "-d", dir(c).getAbsolutePath(), "-f", cfg.getAbsolutePath());
        pb.directory(dir(c));
        pb.redirectErrorStream(true);
        pb.environment().put("HOME", dir(c).getAbsolutePath());
        final int g = ++generation;
        final Process proc = pb.start();
        process = proc;
        // 看门狗：进程非预期退出时自动重启；外部主动 stop() 时 generation 变化，不再介入
        // 生命周期等于内核进程本身（阻塞在 waitFor），必须独占线程而不是占池位
        AppExecutors.daemon("mihomo-watchdog", () -> {
            int code = -1;
            try {
                code = proc.waitFor();
            } catch (Throwable e) {
                // 忽略：waitFor 被中断时拿不到退出码，下面按「非预期退出」处理
                Logs.w("mihomo", "等待内核退出被中断", e);
            }
            if (g != generation || userStopped || !running) return;
            running = false;
            appendLog("内核进程退出（code=" + code + "）\n");
            restartAsync(1);
        });
        final InputStream in = proc.getInputStream();
        reader = AppExecutors.daemon("mihomo-log", () -> {
            byte[] buf = new byte[4096];
            try {
                int n;
                while ((n = in.read(buf)) > 0) {
                    String s = new String(buf, 0, n, "UTF-8");
                    synchronized (LOG) {
                        LOG.append(s);
                        if (LOG.length() > LOG_LIMIT) LOG.delete(0, LOG.length() - LOG_LIMIT);
                    }
                    Log.i(TAG, s.trim());
                }
            } catch (Throwable e) {
                // 内核被 stop() 时管道关闭，read 必然抛 —— 属正常收尾，不记
            }
        });
    }

    private static boolean waitPort(int p, int timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            Process pr = process;
            if (pr != null && !pr.isAlive()) return false;
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("127.0.0.1", p), 300);
                return true;
            } catch (Throwable e) {
                // 忽略：端口还没起来，waitPort 会继续轮询
                Logs.d("mihomo", "探测端口 " + p + " 未就绪", e);
            }
            try {
                Thread.sleep(160);
            } catch (InterruptedException e) {
                return false;
            }
        }
        return false;
    }

    private static String tailError() {
        String all = log();
        if (all.isEmpty()) return "";
        String[] lines = all.split("\r?\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String l = lines[i].trim();
            if (l.isEmpty()) continue;
            String low = l.toLowerCase(Locale.ROOT);
            if (low.contains("error") || low.contains("fatal") || low.contains("invalid")
                    || low.contains("failed")) {
                return l.length() > 160 ? l.substring(0, 160) : l;
            }
        }
        String last = lines[lines.length - 1].trim();
        return last.length() > 160 ? last.substring(0, 160) : last;
    }
}
