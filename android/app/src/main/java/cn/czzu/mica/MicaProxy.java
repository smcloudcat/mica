package cn.czzu.mica;

import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;
import java.io.File;
import java.io.FileOutputStream;
import java.io.StringReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.composer.Composer;
import org.yaml.snakeyaml.events.AliasEvent;
import org.yaml.snakeyaml.events.Event;
import org.yaml.snakeyaml.events.NodeEvent;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;
import org.yaml.snakeyaml.parser.ParserImpl;
import org.yaml.snakeyaml.reader.StreamReader;
import org.yaml.snakeyaml.resolver.Resolver;

/** Standalone, loopback-bound mihomo process. Never uses Android VpnService or OS proxy settings. */
final class MicaProxy {
    static final Set<String> TYPES = Set.of("ss", "vmess", "vless", "trojan", "socks5", "http", "hysteria2", "tuic");
    static final Set<String> FIELDS = Set.of("name", "type", "server", "port", "cipher", "password", "uuid", "alterId", "udp", "tls", "servername", "sni", "network", "client-fingerprint", "fingerprint", "alpn", "flow", "username", "obfs", "obfs-password", "up", "down", "congestion-controller", "udp-relay-mode", "reduce-rtt", "disable-sni", "fast-open", "heartbeat-interval", "request-timeout", "max-udp-relay-packet-size");
    private static final Map<String, Set<String>> OPTIONS = Map.of(
        "ws-opts", Set.of("path", "headers", "max-early-data", "early-data-header-name"),
        "grpc-opts", Set.of("grpc-service-name"),
        "http-opts", Set.of("method", "path", "headers"),
        "h2-opts", Set.of("host", "path"),
        "reality-opts", Set.of("public-key", "short-id"));
    static class Profile {
        String id = UUID.randomUUID().toString(), name;
        long updated = System.currentTimeMillis();
        List<Map<String, Object>> nodes = new ArrayList<>();
        int excludedUnsafeTls;
        String selected;
        Map<String, Object> summary() {
            List<String> names = new ArrayList<>(); for (Map<String, Object> node : nodes) names.add((String) node.get("name"));
            Map<String, Object> result = new LinkedHashMap<>(); result.put("id", id); result.put("name", name); result.put("updated", updated); result.put("count", nodes.size()); result.put("excludedUnsafeTls", excludedUnsafeTls); result.put("nodes", names); result.put("selected", selected); return result;
        }
    }
    private final MainActivity owner;
    private final File executable, directory;
    private volatile Process process;
    private final NetworkGuard guard;
    private final ProxyResume resume;
    private final ProxyResume.Intent startupIntent;
    private final ProxyDiagnostics diagnostics = new ProxyDiagnostics();
    // Activity recreation may overlap the predecessor's asynchronous teardown.
    private static final Object RUNTIME_LOCK = new Object();
    private static MicaProxy runtimeOwner;
    private final Object lifetime = new Object();
    private volatile boolean startupAttempted, restoring;
    private volatile long connectionGeneration;
    private volatile long protectedCancellation = -1;
    private int queuedConnections;
    private volatile boolean dnsOnly, closed;
    private volatile String dnsSetting = "", node, status = "未连接";
    private static final int BLOCK_PORT = 1;
    private int mixedPort, controllerPort, webPort;
    private String secret = "";
    private final OkHttpClient controller = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY).followRedirects(false).connectTimeout(2, TimeUnit.SECONDS).readTimeout(3, TimeUnit.SECONDS).callTimeout(4, TimeUnit.SECONDS).build();
    MicaProxy(MainActivity owner, Map<String, Object> settings) {
        this.owner = owner;
        executable = new File(owner.getApplicationInfo().nativeLibraryDir, "libmihomo.so");
        directory = new File(owner.getFilesDir(), "core");
        resume = new ProxyResume(owner.getFilesDir());
        NetworkGuard previous = new NetworkGuard(owner.getFilesDir(), settings);
        startupIntent = resume.read(previous.profileId());
        guard = new NetworkGuard(owner.getFilesDir(), settings, startupIntent.requested);
        settings.put("proxyKillSwitch", guard.killSwitch());
        if (guard.blocked()) {
            dnsSetting = String.valueOf(settings.get("dns"));
            status = startupIntent.requested ? "正在安全恢复上次代理" : "上次代理连接已结束，等待明确恢复网络";
            SafeHttp.blockNetwork();
        } else SafeHttp.outgoingProxy(Proxy.NO_PROXY);
    }
    synchronized void restoreBlock() {
        if (closed || !guard.blocked()) return;
        diagnostics.enter(ProxyDiagnostics.Phase.BLOCK_ROUTE);
        try { applyWebViewProxy(BLOCK_PORT); }
        catch (Exception failed) { diagnostics.failure(failed); status = "无法确认 WebView 路由，继续阻止请求"; }
        owner.changed();
    }
    synchronized void restoreStartup(List<Profile> profiles) {
        synchronized (RUNTIME_LOCK) {
            if (closed || startupAttempted) return;
            startupAttempted = true;
            diagnostics.enter(ProxyDiagnostics.Phase.RUNTIME_OWNER);
            try { claimRuntime(); }
            catch (RuntimeException unavailable) { diagnostics.failure(unavailable); throw unavailable; }
            if (!guard.blocked()) {
                if (!dnsOnly && !enabled()) {
                    diagnostics.enter(ProxyDiagnostics.Phase.DIRECT_ROUTE);
                    try { clearWebViewProxy(); SafeHttp.outgoingProxy(Proxy.NO_PROXY); owner.reloadNetworkPages(); }
                    catch (Exception unavailable) {
                        diagnostics.failure(unavailable);
                        if (closed) return;
                        guard.block(); SafeHttp.blockNetwork(); status = "无法确认启动网络路由，已保持拦截";
                        owner.runOnUiThread(() -> { if (!closed && blocked()) { owner.hideWebPages(); owner.changed(); } });
                    }
                }
                return;
            }
            restoreBlock();
            // Startup belongs to generation zero, even if disconnect was pressed while loading profiles.
            if (!startupIntent.requested || connectionGeneration != 0) return;
            diagnostics.enter(ProxyDiagnostics.Phase.RESTORE_TARGET);
            ProxyResume.Target target = startupIntent.target(profiles);
            if (target == null) {
                diagnostics.failure(new ActionErrors.Failure(ActionErrors.Code.INVALID_INPUT,"恢复目标不可用"));
                status = "上次代理记录损坏或节点已移除，已保持拦截，请手动选择";
                owner.changed(); return;
            }
            restoring = true;
            try { connectLocked(target.profile, target.node, false, 0); }
            catch (Exception unavailable) {
                if (!closed) { status = "上次代理恢复失败，已保持拦截，请手动重连"; owner.changed(); }
            } finally { restoring = false; }
        }
    }
    private void claimRuntime() {
        if (closed) throw new IllegalStateException("应用正在退出");
        if (runtimeOwner != null && runtimeOwner != this) {
            if (!runtimeOwner.closed) throw new IllegalStateException("上个代理会话尚未退出");
            runtimeOwner.stopRuntime();
        }
        runtimeOwner = this;
    }
    long connectionGeneration() { return connectionGeneration; }
    void requireGeneration(long generation) {
        if (closed || generation != connectionGeneration) throw new ActionErrors.Failure(ActionErrors.Code.STALE_DOCUMENT,"代理连接已取消");
    }
    void queueConnection() { synchronized (lifetime) { queuedConnections++; } }
    void finishConnection() { synchronized (lifetime) { queuedConnections--; } }
    boolean cancelPendingConnection() throws Exception {
        synchronized (lifetime) {
            if (closed) throw new ActionErrors.Failure(ActionErrors.Code.BRIDGE_UNAVAILABLE,"应用正在退出");
            if (queuedConnections == 0 && guard.mode() != NetworkGuard.Mode.SWITCHING && !restoring) return false;
            protectedCancellation = ++connectionGeneration;
            SafeHttp.blockNetwork();
            status = "正在取消代理连接";
            try { resume.disconnected(); }
            finally { guard.cancelAndProtect(); }
            return true;
        }
    }
    synchronized void finishCancelledConnection() throws Exception {
        synchronized (RUNTIME_LOCK) {
            if (closed) return;
            claimRuntime();
            guard.block(); status = "已取消连接，保持阻止直连";
            isolate(); stopRuntime(); owner.changed();
        }
    }
    void cancelConnection() throws java.io.IOException {
        synchronized (lifetime) {
            if (closed) throw new IllegalStateException("应用正在退出");
            resume.disconnected();
            connectionGeneration++;
        }
    }
    void configure(boolean killSwitch, boolean dnsProtection) { guard.configure(killSwitch, dnsProtection); }
    boolean blocked() { return closed || guard.blocked(); }
    boolean protectedProfile(String id) { return id.equals(guard.profileId()) && (blocked() || guard.killSwitch()); }
    boolean protectedImport() { return blocked() || enabled() && (guard.killSwitch() || guard.dnsProtection()); }
    boolean available() { return executable.isFile() && executable.canExecute() && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE); }
    boolean enabled() { return guard.mode() == NetworkGuard.Mode.PROXY; }
    private static Proxy loopback(int port) { return new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", port)); }
    Proxy downloadProxy() {
        NetworkGuard.Mode mode = guard.mode();
        if (closed || mode == NetworkGuard.Mode.BLOCKED || mode == NetworkGuard.Mode.SWITCHING)
            throw new IllegalStateException(NetworkGuard.BLOCKED);
        Proxy target = mode == NetworkGuard.Mode.PROXY ? loopback(mixedPort) : Proxy.NO_PROXY;
        if (mode == NetworkGuard.Mode.PROXY && !SafeHttp.routeMatches(target, guard.dnsProtection()))
            throw new IllegalStateException(NetworkGuard.BLOCKED);
        return target;
    }
    Map<String, Object> snapshot() {
        NetworkGuard.Mode mode = guard.mode();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", mode == NetworkGuard.Mode.PROXY); result.put("status", status); result.put("coreAvailable", available());
        result.put("blocked", mode == NetworkGuard.Mode.BLOCKED); result.put("connecting", mode == NetworkGuard.Mode.SWITCHING);
        result.put("killSwitch", guard.killSwitch()); result.put("dnsProtection", guard.dnsProtection());
        result.put("secureDns", mode == NetworkGuard.Mode.PROXY && guard.dnsProtection());
        if (guard.profileId() != null) result.put("profileId", guard.profileId());
        if (mode == NetworkGuard.Mode.PROXY) result.put("node", node);
        return result;
    }
    // AndroidX exposes an acknowledgement, not Chromium's per-URL resolveProxy.
    synchronized Map<String, Object> checkNetworkPrivacy() {
        if (closed || guard.mode() == NetworkGuard.Mode.SWITCHING) throw new IllegalStateException("网络正在切换，请重试");
        boolean active = enabled(), blocked = guard.blocked();
        int expected = blocked ? BLOCK_PORT : active || dnsOnly ? mixedPort : 0;
        boolean strict = active && guard.dnsProtection();
        boolean management = SafeHttp.routeMatches(blocked ? null : expected == 0 ? Proxy.NO_PROXY : loopback(expected), strict);
        String route = blocked ? "blocked" : active ? "proxy" : dnsOnly ? "dnsOnly" : "system";
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("webView", webPort == expected ? route : "failed");
        result.put("management", management ? route : "failed");
        result.put("downloads", !management ? "failed" : blocked ? "blocked" : downloadProxy().equals(Proxy.NO_PROXY) ? "system" : "proxy");
        if (active) result.put("core", nodeMatches(node));
        result.put("armed", guard.armed());
        result.put("secureDns", management && strict);
        result.put("checkedAt", System.currentTimeMillis());
        return result;
    }
    private boolean nodeMatches(String expected) {
        try { return nodeReady(expected); } catch (Exception failure) { return false; }
    }
    private boolean nodeReady(String expected) throws Exception {
        if (process == null || !process.isAlive()) return false;
        Request request = new Request.Builder().url("http://127.0.0.1:" + controllerPort + "/proxies/Mica")
            .header("Authorization", "Bearer " + secret).build();
        try (Response response = controller.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                diagnostics.enter(response.code() == 404 ? ProxyDiagnostics.Phase.CONTROLLER_NOT_FOUND
                    : response.code() == 401 || response.code() == 403 ? ProxyDiagnostics.Phase.CONTROLLER_AUTH_REJECTED
                    : ProxyDiagnostics.Phase.CONTROLLER_HTTP_REJECTED);
                // The owned controller can listen before mihomo registers its proxy groups.
                if (response.code() == 404) return false;
                throw new ActionErrors.Failure(ActionErrors.Code.NETWORK_FAILED,"本地节点确认失败");
            }
            if (response.body() == null) {
                diagnostics.enter(ProxyDiagnostics.Phase.CONTROLLER_BODY_INVALID);
                throw new ActionErrors.Failure(ActionErrors.Code.INVALID_INPUT,"本地节点确认结果无效");
            }
            byte[] body = SafeHttp.limited(response.body().byteStream(), 256 * 1024);
            try {
                com.google.gson.JsonObject result=SafeHttp.JSON.fromJson(SafeHttp.text(body),com.google.gson.JsonObject.class);
                com.google.gson.JsonElement value=result==null?null:result.get("now");
                if(value==null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
                return expected.equals(value.getAsString());
            } catch (RuntimeException invalid) {
                diagnostics.enter(ProxyDiagnostics.Phase.CONTROLLER_BODY_INVALID);
                throw new ActionErrors.Failure(ActionErrors.Code.INVALID_INPUT,"本地节点确认结果无效");
            }
        }
    }
    static Profile parse(String text, String name) throws Exception { return parse(text, name, false); }
    static Profile parseImport(String text, String name) throws Exception { return parse(text, name, true); }
    private static Profile parse(String text, String name, boolean excludeUnsafeTls) throws Exception {
        if (text == null || text.getBytes(StandardCharsets.UTF_8).length > SafeHttp.PROFILE_LIMIT) throw new IllegalArgumentException("订阅须小于 2 MB");
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false); options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(14); options.setCodePointLimit(SafeHttp.PROFILE_LIMIT);
        Object loaded;
        try {
            int count = 0;
            org.yaml.snakeyaml.parser.Parser events = new ParserImpl(new StreamReader(new StringReader(text)), options);
            while (events.peekEvent() != null) {
                Event event = events.getEvent();
                if (++count > 150000) throw new IllegalArgumentException("订阅结构过于复杂");
                if (event instanceof AliasEvent || event instanceof NodeEvent && ((NodeEvent) event).getAnchor() != null)
                    throw new IllegalArgumentException("为防止别名展开，不接受 YAML anchor／alias");
            }
            // SnakeYAML's BaseConstructor/TypeDescription reads Class.getPackage().getName(),
            // which is null on Android DEX. Build a bounded plain-data tree directly from nodes,
            // avoiding arbitrary Java tags and constructor reflection entirely.
            Composer composer = new Composer(new ParserImpl(new StreamReader(new StringReader(text)), options), new Resolver(), options);
            loaded = yamlValue(composer.getSingleNode(), 0);
        } catch (IllegalArgumentException e) { throw e; }
        catch (Exception e) { throw new IllegalArgumentException("Clash YAML 格式不正确或包含不安全结构"); }
        if (!(loaded instanceof Map)) throw new IllegalArgumentException("请提供 Clash YAML 节点订阅");
        Object proxies = ((Map<?, ?>) loaded).get("proxies");
        if (!(proxies instanceof List) || ((List<?>) proxies).isEmpty() || ((List<?>) proxies).size() > 3000) throw new IllegalArgumentException("订阅需包含 1–3000 个 proxies，不支持仅含外部 provider 的订阅");
        Profile profile = new Profile(); profile.name = name == null || name.isBlank() ? "我的订阅" : name.trim().substring(0, Math.min(name.trim().length(), 60));
        Set<String> names = new LinkedHashSet<>(Arrays.asList("DIRECT", "REJECT", "Mica", "GLOBAL"));
        for (Object entry : (List<?>) proxies) {
            if (!(entry instanceof Map)) throw new IllegalArgumentException("节点必须为对象");
            Map<?, ?> raw = (Map<?, ?>) entry;
            if (excludeUnsafeTls && (Boolean.TRUE.equals(raw.get("skip-cert-verify")) || "true".equals(raw.get("skip-cert-verify")))) { profile.excludedUnsafeTls++; continue; }
            String type = String.valueOf(raw.get("type")), title = String.valueOf(raw.getOrDefault("name", null));
            if (!TYPES.contains(type)) throw new IllegalArgumentException("包含暂不支持的节点类型");
            if (title.equals("null") || title.isBlank() || title.length() > 150 || title.matches("(?s).*\\p{Cntrl}.*") || !names.add(title)) throw new IllegalArgumentException("节点名称为空、重复或为保留名称");
            if (!(raw.get("server") instanceof String) || !((String) raw.get("server")).matches("(?i)[a-z0-9.:-]{1,253}")) throw new IllegalArgumentException("节点服务器格式无效");
            String server = (String) raw.get("server"); SafeHttp.requirePublicHostname(server);
            if (server.matches("[0-9.]+") || server.contains(":")) {
                try { SafeHttp.PUBLIC_DNS.lookup(server); }
                catch (java.net.UnknownHostException invalid) { throw new IllegalArgumentException("节点不能指向本地、私有或保留网络"); }
            }
            if (!(raw.get("port") instanceof Number) || ((Number) raw.get("port")).doubleValue() != ((Number) raw.get("port")).intValue() || ((Number) raw.get("port")).intValue() < 1 || ((Number) raw.get("port")).intValue() > 65535) throw new IllegalArgumentException("节点端口无效");
            if (Boolean.TRUE.equals(raw.get("skip-cert-verify")) || "true".equals(raw.get("skip-cert-verify"))) throw new IllegalArgumentException("不接受关闭 TLS 证书校验的节点");
            if (raw.containsKey("skip-cert-verify") && !(raw.get("skip-cert-verify") instanceof Boolean)) throw new IllegalArgumentException("节点证书校验选项必须为布尔值");
            Map<String, Object> clean = new LinkedHashMap<>();
            for (String field : FIELDS) if (raw.containsKey(field)) { Object value = raw.get(field); boundedValue(value, 0); clean.put(field, value); }
            for (Map.Entry<String, Set<String>> option : OPTIONS.entrySet()) if (raw.containsKey(option.getKey())) {
                if (!(raw.get(option.getKey()) instanceof Map)) throw new IllegalArgumentException("节点传输参数格式不正确");
                Map<String, Object> nested = new LinkedHashMap<>();
                for (Map.Entry<?, ?> opt : ((Map<?, ?>) raw.get(option.getKey())).entrySet()) if (option.getValue().contains(String.valueOf(opt.getKey()))) { boundedValue(opt.getValue(), 0); nested.put(String.valueOf(opt.getKey()), opt.getValue()); }
                clean.put(option.getKey(), nested);
            }
            clean.put("port", ((Number) raw.get("port")).intValue()); clean.put("skip-cert-verify", false); profile.nodes.add(clean);
        }
        if (profile.nodes.isEmpty()) throw new IllegalArgumentException("订阅中的节点均要求关闭证书校验，已全部拒绝；请修复节点证书配置");
        profile.selected = String.valueOf(profile.nodes.get(0).get("name")); return profile;
    }
    private static Object yamlValue(Node node, int depth) {
        if (node == null || depth > 14) throw new IllegalArgumentException("Clash YAML 结构过深");
        Tag tag = node.getTag();
        if (node instanceof ScalarNode) {
            String value = ((ScalarNode) node).getValue();
            if (Tag.NULL.equals(tag)) return null;
            if (Tag.BOOL.equals(tag)) {
                if ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)) return Boolean.valueOf(value);
                throw new IllegalArgumentException("Clash YAML 布尔值无效");
            }
            if (Tag.INT.equals(tag)) {
                try { return Integer.valueOf(value.replace("_", "")); }
                catch (NumberFormatException bad) { throw new IllegalArgumentException("Clash YAML 整数无效"); }
            }
            if (Tag.FLOAT.equals(tag)) {
                try { return Double.valueOf(value.replace("_", "")); }
                catch (NumberFormatException bad) { throw new IllegalArgumentException("Clash YAML 数值无效"); }
            }
            if (Tag.STR.equals(tag)) return value;
            throw new IllegalArgumentException("Clash YAML 包含不支持的标签");
        }
        if (node instanceof SequenceNode) {
            if (!Tag.SEQ.equals(tag)) throw new IllegalArgumentException("Clash YAML 包含不支持的标签");
            List<Object> list = new ArrayList<>();
            for (Node item : ((SequenceNode) node).getValue()) list.add(yamlValue(item, depth + 1));
            return list;
        }
        if (node instanceof MappingNode) {
            if (!Tag.MAP.equals(tag)) throw new IllegalArgumentException("Clash YAML 包含不支持的标签");
            Map<String, Object> map = new LinkedHashMap<>();
            for (NodeTuple tuple : ((MappingNode) node).getValue()) {
                if (!(tuple.getKeyNode() instanceof ScalarNode) || !Tag.STR.equals(tuple.getKeyNode().getTag()))
                    throw new IllegalArgumentException("Clash YAML 键必须为字符串");
                String key = ((ScalarNode) tuple.getKeyNode()).getValue();
                if (map.containsKey(key)) throw new IllegalArgumentException("Clash YAML 包含重复键");
                map.put(key, yamlValue(tuple.getValueNode(), depth + 1));
            }
            return map;
        }
        throw new IllegalArgumentException("Clash YAML 包含不支持的结构");
    }
    private static void boundedValue(Object value, int depth) {
        if (depth > 4) throw new IllegalArgumentException("节点参数嵌套过深");
        if (value instanceof String) { if (((String) value).length() > 8192 || ((String) value).contains("\0")) throw new IllegalArgumentException("节点参数过长或无效"); }
        else if (value instanceof Map) { if (((Map<?, ?>) value).size() > 30) throw new IllegalArgumentException("节点参数过多"); for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) { if (!(e.getKey() instanceof String) || ((String) e.getKey()).length() > 100) throw new IllegalArgumentException("参数键无效"); boundedValue(e.getValue(), depth + 1); } }
        else if (value instanceof List) { if (((List<?>) value).size() > 30) throw new IllegalArgumentException("参数列表过长"); for (Object v : (List<?>) value) boundedValue(v, depth + 1); }
        else if (value != null && !(value instanceof Number) && !(value instanceof Boolean)) throw new IllegalArgumentException("节点参数类型无效");
    }
    String currentDns() { return dnsSetting; }
    private boolean verifyDnsResolution(int ctlPort, String token) {
        OkHttpClient verifier = controller.newBuilder().readTimeout(8, TimeUnit.SECONDS).callTimeout(9, TimeUnit.SECONDS).build();
        Request req = new Request.Builder().url("http://127.0.0.1:" + ctlPort + "/dns/query?name=www.baidu.com&type=A")
            .header("Authorization", "Bearer " + token).get().build();
        try (Response response = verifier.newCall(req).execute()) {
            if (!response.isSuccessful() || response.body() == null) return false;
            com.google.gson.JsonObject body = SafeHttp.JSON.fromJson(response.body().string(), com.google.gson.JsonObject.class);
            if (body == null || !body.has("Answer") || !body.get("Answer").isJsonArray()) return false;
            for (com.google.gson.JsonElement el : body.getAsJsonArray("Answer")) {
                if (el.isJsonObject() && el.getAsJsonObject().has("type")) {
                    int type = el.getAsJsonObject().get("type").getAsInt();
                    if (type == 1 || type == 28) return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }
    synchronized void setDns(String value, long generation) throws Exception {
        synchronized (RUNTIME_LOCK) { requireGeneration(generation); claimRuntime(); setDnsLocked(value, generation); }
    }
    private void setDnsLocked(String value, long generation) throws Exception {
        if (blocked()) throw new IllegalStateException(NetworkGuard.BLOCKED);
        List<String> servers = SafeHttp.dnsServers(value);
        if (enabled() && guard.dnsProtection() && servers.stream().anyMatch(server -> !server.startsWith("https://")))
            throw new IllegalArgumentException("DNS 防泄漏已启用，请只使用 HTTPS 加密 DNS 或留空");
        String candidate = servers.isEmpty() ? "" : String.join(",", servers);
        String previous = dnsSetting;
        if (candidate.equals(previous)) {
            if (candidate.isEmpty() || enabled() || (dnsOnly && process != null && process.isAlive())) return;
        }
        if (enabled()) {
            Profile active = owner.activeProfile();
            if (active == null) throw new IllegalStateException("当前没有已连接的代理订阅");
            String selectedNode = node;
            try {
                dnsSetting = candidate;
                connectLocked(active, selectedNode, true, generation);
            } catch (Exception failure) {
                dnsSetting = previous;
                requireGeneration(generation);
                try { connectLocked(active, selectedNode, false, generation); }
                catch (Exception ignored) { throw new IllegalStateException(blocked() ? NetworkGuard.BLOCKED : "原代理网络恢复失败"); }
                throw new IllegalStateException("自定义 DNS 无法启用，已恢复原代理网络。建议改用加密 DNS：https://dns.alidns.com/dns-query");
            }
            return;
        }
        if (candidate.isEmpty()) { stopDnsOnly(); dnsSetting = ""; return; }
        startDnsOnly(candidate);
    }
    private void applyWebViewProxy(int port) throws Exception {
        webPort = -1;
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            if (port != 0) throw new IllegalStateException("系统 WebView 不支持应用内代理");
            webPort = 0; return;
        }
        CountDownLatch applied = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean failed = new java.util.concurrent.atomic.AtomicBoolean();
        owner.runOnUiThread(() -> {
            try {
                if (closed) throw new IllegalStateException();
                ProxyController control = ProxyController.getInstance();
                if (port == 0) control.clearProxyOverride(Runnable::run, applied::countDown);
                else control.setProxyOverride(new ProxyConfig.Builder().addProxyRule("http://127.0.0.1:" + port)
                    .removeImplicitRules().build(), Runnable::run, applied::countDown);
            } catch (RuntimeException error) { failed.set(true); applied.countDown(); }
        });
        if (!applied.await(6, TimeUnit.SECONDS)) throw new IllegalStateException("WebView 应用内代理设置超时");
        if (failed.get() || closed) throw new IllegalStateException("WebView 代理设置失败");
        webPort = port;
    }
    private void clearWebViewProxy() throws Exception { applyWebViewProxy(0); }
    private void localProxy(int port) { SafeHttp.outgoingProxy(loopback(port)); }
    // Transactional DNS-only switch: candidate core is spawned and tested before WebView or
    // app HTTP traffic is moved. A failed candidate is destroyed while old proxy stays intact.
    private synchronized void startDnsOnly(String candidate) throws Exception {
        if (dnsOnly && process != null && process.isAlive() && candidate.equals(dnsSetting)) return;
        if (!available()) throw new IllegalStateException("当前构建未包含 mihomo 内核；自定义 DNS 需要应用内解析核心");
        final int newMixed = freePort();
        int ctl = freePort(); while (ctl == newMixed) ctl = freePort();
        final int newCtl = ctl;
        byte[] random = new byte[24]; new SecureRandom().nextBytes(random);
        StringBuilder token = new StringBuilder(); for (byte b : random) token.append(String.format("%02x", b));
        final String newSecret = token.toString();
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IllegalStateException("无法建立私有内核目录");
        Map<String, Object> direct = new LinkedHashMap<>(); direct.put("name", "DIRECT-DNS"); direct.put("type", "direct");
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("mixed-port", newMixed); config.put("allow-lan", false); config.put("bind-address", "127.0.0.1");
        config.put("mode", "direct"); config.put("log-level", "silent"); config.put("ipv6", false);
        config.put("external-controller", "127.0.0.1:" + newCtl); config.put("secret", newSecret);
        config.put("external-ui", ""); config.put("find-process-mode", "off");
        config.put("tun", Map.of("enable", false));
        config.put("dns", SafeHttp.mihomoDns(SafeHttp.dnsServers(candidate)));
        config.put("profile", Map.of("store-selected", false, "store-fake-ip", false));
        config.put("proxies", List.of(direct));
        config.put("proxy-groups", List.of(Map.of("name", "Mica", "type", "select", "proxies", List.of("DIRECT-DNS"))));
        config.put("rules", List.of("MATCH,DIRECT-DNS"));
        final File nextFile = new File(directory, "dns-runtime-next.yaml");
        try (FileOutputStream stream = new FileOutputStream(nextFile)) { stream.write(SafeHttp.JSON.toJson(config).getBytes(StandardCharsets.UTF_8)); stream.getFD().sync(); }
        nextFile.setReadable(false, false); nextFile.setReadable(true, true); nextFile.setWritable(false, false); nextFile.setWritable(true, true);
        final Process spawned = new ProcessBuilder(executable.getAbsolutePath(), "-d", directory.getAbsolutePath(), "-f", nextFile.getAbsolutePath()).redirectErrorStream(true).start();
        Thread drain = new Thread(() -> { try (java.io.InputStream input = spawned.getInputStream()) { byte[] buffer = new byte[4096]; while (input.read(buffer) != -1) {} } catch (Exception ignored) {} }, "mica-dns-output");
        drain.setDaemon(true); drain.start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12); boolean ready = false;
            while (System.nanoTime() < deadline && spawned.isAlive()) {
                try (Response response = controller.newCall(new Request.Builder().url("http://127.0.0.1:" + newCtl + "/version").header("Authorization", "Bearer " + newSecret).build()).execute()) { if (response.isSuccessful()) { ready = true; break; } } catch (Exception ignored) {}
                new CountDownLatch(1).await(150, TimeUnit.MILLISECONDS);
            }
            if (!ready || !spawned.isAlive()) throw new IllegalStateException("自定义 DNS 内核启动失败或超时，未切换网络");
            if (!verifyDnsResolution(newCtl, newSecret))
                throw new IllegalStateException("自定义 DNS 服务器无法解析域名（当前网络可能限制 53 端口或该地址不可达），已保持原网络不变。建议改用加密 DNS：https://dns.alidns.com/dns-query 或 https://doh.pub/dns-query");

            owner.pauseDownloads();
            applyWebViewProxy(newMixed);
            final Process oldProc;
            synchronized (lifetime) {
                if (closed) throw new IllegalStateException("应用正在退出");
                oldProc = dnsOnly ? process : null;
                localProxy(newMixed);
                process = spawned; dnsOnly = true; dnsSetting = candidate;
                mixedPort = newMixed; controllerPort = newCtl; secret = newSecret;
            }
            if (oldProc != null && oldProc != spawned) {
                try { oldProc.destroy(); if (!oldProc.waitFor(2, TimeUnit.SECONDS)) oldProc.destroyForcibly(); } catch (Exception ignored) {}
            }
            File targetFile = new File(directory, "dns-runtime.yaml");
            targetFile.delete(); nextFile.renameTo(targetFile);
            status = "自定义 DNS 已启用"; owner.reloadNetworkPages(); owner.changed();
            Thread monitor = new Thread(() -> { try { spawned.waitFor(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                synchronized (MicaProxy.this) {
                    if (process != spawned || closed || guard.blocked()) return;
                    process = null; dnsOnly = false; dnsSetting = ""; secret = "";
                    try { clearWebViewProxy(); } catch (Exception ignored) {}
                    SafeHttp.outgoingProxy(java.net.Proxy.NO_PROXY);
                    status = "自定义 DNS 内核已停止，已恢复系统网络";
                    owner.onDnsCoreStopped();
                }
            }, "mica-dns-monitor");
            monitor.setDaemon(true); monitor.start();
        } catch (Exception error) {
            try { spawned.destroy(); if (!spawned.waitFor(2, TimeUnit.SECONDS)) spawned.destroyForcibly(); } catch (Exception ignored) {}
            nextFile.delete();
            if (process != spawned && dnsOnly && process != null && process.isAlive()) {
                try { applyWebViewProxy(mixedPort); localProxy(mixedPort); } catch (Exception ignored) {}
            }
            throw error;
        }
    }
    private synchronized void stopDnsOnly() throws Exception {
        Process old = dnsOnly ? process : null;
        boolean wasRunning = dnsOnly;
        dnsOnly = false;
        if (old == null) { SafeHttp.outgoingProxy(java.net.Proxy.NO_PROXY); return; }
        process = null;
        clearWebViewProxy(); SafeHttp.outgoingProxy(java.net.Proxy.NO_PROXY);
        old.destroy(); if (!old.waitFor(2, TimeUnit.SECONDS)) old.destroyForcibly();
        new File(directory, "dns-runtime.yaml").delete(); secret = "";
        status = "未连接，使用应用直接网络";
        if (wasRunning) { owner.reloadNetworkPages(); owner.changed(); }
    }
    synchronized void connect(Profile profile, String selected, long generation) throws Exception {
        synchronized (RUNTIME_LOCK) { requireGeneration(generation); claimRuntime(); connectLocked(profile, selected, false, generation); }
    }
    private void connectLocked(Profile profile, String selected, boolean verifyDns, long generation) throws Exception {
        requireGeneration(generation);
        if (!ProxyResume.validId(profile.id)) throw new IllegalArgumentException("订阅标识无效");
        Map<String, Object> chosen = null;
        for (Map<String, Object> candidate : profile.nodes) if (String.valueOf(candidate.get("name")).equals(selected == null || selected.isBlank() ? profile.selected : selected)) chosen = candidate;
        if (chosen == null) throw ActionErrors.invalid(ActionErrors.Code.INVALID_INPUT,"节点不存在");
        try {
            diagnostics.enter(ProxyDiagnostics.Phase.ISOLATE);
            guard.begin(profile.id);
            status = "正在启动浏览器专属代理";
            isolate();
            diagnostics.enter(ProxyDiagnostics.Phase.STOP_PREVIOUS);
            stopRuntime();
            requireGeneration(generation);
            diagnostics.enter(ProxyDiagnostics.Phase.CAPABILITY);
            if (!available()) throw new ActionErrors.Failure(ActionErrors.Code.BRIDGE_UNAVAILABLE,"当前构建缺少 arm64 mihomo 内核，或系统 WebView 不支持应用内代理");
            startProxy(profile, chosen, verifyDns, generation);
        } catch (Exception failure) {
            diagnostics.failure(failure);
            proxyLost(protectedCancellation > generation ? "已取消连接，保持阻止直连" : "代理连接失败",protectedCancellation > generation);
            throw failure;
        }
    }
    private void isolate() throws Exception {
        SafeHttp.blockNetwork(); owner.pauseDownloads(); owner.changed();
        owner.pauseNetworkPages();
        applyWebViewProxy(BLOCK_PORT);
    }
    private void startProxy(Profile profile, Map<String, Object> chosen, boolean verifyDns, long generation) throws Exception {
        // Only the selected node enters the runtime. Resolve, validate and pin its public IP so a subscription cannot dial the LAN.
        diagnostics.enter(ProxyDiagnostics.Phase.RESOLVE_NODE);
        String hostname = String.valueOf(chosen.get("server"));
        boolean strict = guard.dnsProtection();
        InetAddress pinned;
        if (strict) {
            OkHttpClient bootstrap = SafeHttp.dnsClient(Proxy.NO_PROXY);
            try { pinned = SafeHttp.lookupPublic(hostname, SafeHttp.encryptedDns(bootstrap)).get(0); }
            finally { bootstrap.dispatcher().cancelAll(); bootstrap.connectionPool().evictAll(); }
        } else pinned = SafeHttp.PUBLIC_DNS.lookup(hostname).get(0);
        requireGeneration(generation);
        Map<String, Object> runtimeNode = new LinkedHashMap<>(chosen); runtimeNode.put("server", pinned.getHostAddress());
        if (!hostname.matches("[0-9.]+") && !hostname.contains(":")) {
            if (!runtimeNode.containsKey("servername")) runtimeNode.put("servername", hostname);
            if (!runtimeNode.containsKey("sni")) runtimeNode.put("sni", hostname);
        }
        diagnostics.enter(ProxyDiagnostics.Phase.WRITE_CONFIG);
        mixedPort = freePort(); controllerPort = freePort(); while (controllerPort == mixedPort) controllerPort = freePort();
        byte[] random = new byte[24]; new SecureRandom().nextBytes(random); StringBuilder token = new StringBuilder(); for (byte b : random) token.append(String.format("%02x", b)); secret = token.toString();
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IllegalStateException("无法建立私有内核目录");
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("mixed-port", mixedPort); config.put("allow-lan", false); config.put("bind-address", "127.0.0.1");
        config.put("mode", "rule"); config.put("log-level", "silent"); config.put("ipv6", false);
        config.put("external-controller", "127.0.0.1:" + controllerPort); config.put("secret", secret);
        config.put("external-ui", ""); config.put("external-ui-url", ""); config.put("geodata-mode", false);
        config.put("geo-auto-update", false); config.put("find-process-mode", "off"); config.put("tun", Map.of("enable", false));
        config.put("dns", SafeHttp.mihomoDns(SafeHttp.proxyDns(dnsSetting, strict)));
        config.put("profile", Map.of("store-selected", false, "store-fake-ip", false)); config.put("proxies", List.of(runtimeNode));
        config.put("proxy-groups", List.of(Map.of("name", "Mica", "type", "select", "proxies", List.of(runtimeNode.get("name")))));
        config.put("rules", List.of("MATCH,Mica"));
        File file = new File(directory, "runtime.yaml");
        try (FileOutputStream stream = new FileOutputStream(file)) { stream.write(SafeHttp.JSON.toJson(config).getBytes(StandardCharsets.UTF_8)); stream.getFD().sync(); }
        file.setReadable(false, false); file.setReadable(true, true); file.setWritable(false, false); file.setWritable(true, true);
        diagnostics.enter(ProxyDiagnostics.Phase.SPAWN_CORE);
        Process spawned = new ProcessBuilder(executable.getAbsolutePath(), "-d", directory.getAbsolutePath(), "-f", file.getAbsolutePath()).redirectErrorStream(true).start(); process = spawned;
        Thread drain = new Thread(() -> { try (java.io.InputStream input = spawned.getInputStream()) { byte[] buffer = new byte[4096]; while (input.read(buffer) != -1) { /* Do not persist secrets or core output. */ } } catch (Exception ignored) {} }, "mica-core-output"); drain.setDaemon(true); drain.start();
        String selected = String.valueOf(chosen.get("name"));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        boolean ready = false;
        diagnostics.enter(ProxyDiagnostics.Phase.WAIT_CONTROLLER);
        while (!closed && generation == connectionGeneration && System.nanoTime() < deadline && spawned.isAlive()) {
            try { if (nodeReady(selected)) { ready = true; break; } }
            catch (java.net.ConnectException starting) { /* The owned listener may not be bound yet. */ }
            Thread.sleep(150);
        }
        requireGeneration(generation);
        if (!ready) {
            boolean alive = spawned.isAlive();
            if (alive) diagnostics.enter(ProxyDiagnostics.Phase.CONTROLLER_TIMEOUT);
            else diagnostics.coreExited(spawned.exitValue());
            throw new ActionErrors.Failure(alive?ActionErrors.Code.TIMEOUT:ActionErrors.Code.NETWORK_FAILED,"mihomo 启动失败或超时；没有修改系统 VPN／代理");
        }
        if (verifyDns && !dnsSetting.isEmpty() && !verifyDnsResolution(controllerPort, secret))
            throw new IllegalStateException("自定义 DNS 服务器无法解析域名");
        requireGeneration(generation);
        diagnostics.enter(ProxyDiagnostics.Phase.CONFIRM_WEBVIEW);
        applyWebViewProxy(mixedPort);
        synchronized (lifetime) {
            if (closed || generation != connectionGeneration || !spawned.isAlive()) throw new IllegalStateException("代理连接已取消或内核已停止");
            diagnostics.enter(ProxyDiagnostics.Phase.SAVE_RESUME);
            resume.connected(profile.id, selected);
            SafeHttp.outgoingProxy(loopback(mixedPort), strict);
            node = selected; profile.selected = node; status = "浏览器专属代理路由已就绪（远端连通性未检测）";
            guard.connected();
        }
        diagnostics.enter(ProxyDiagnostics.Phase.READY);
        owner.reloadNetworkPages(); owner.changed();
        Thread monitor = new Thread(() -> {
            try { spawned.waitFor(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            synchronized (MicaProxy.this) {
                synchronized (RUNTIME_LOCK) { if (!closed && process == spawned) proxyLost("代理内核已停止"); }
            }
        }, "mica-core-monitor");
        monitor.setDaemon(true); monitor.start();
    }
    private void stopRuntime() {
        Process old = process; process = null;
        if (old != null) {
            old.destroy();
            try { if (!old.waitFor(2, TimeUnit.SECONDS)) old.destroyForcibly(); }
            catch (InterruptedException interrupted) { old.destroyForcibly(); Thread.currentThread().interrupt(); }
        }
        new File(directory, dnsOnly ? "dns-runtime.yaml" : "runtime.yaml").delete();
        dnsOnly = false; secret = ""; node = null;
    }
    private void proxyLost(String reason) {
        proxyLost(reason,false);
    }
    private void proxyLost(String reason, boolean keepBlocked) {
        if (closed) { stopRuntime(); return; }
        guard.block(); status = reason;
        SafeHttp.blockNetwork(); owner.pauseDownloads();
        owner.runOnUiThread(() -> { if (blocked() && !closed) { owner.hideWebPages(); owner.changed(); } });
        try { applyWebViewProxy(BLOCK_PORT); } catch (Exception ignored) { }
        stopRuntime();
        if (!guard.killSwitch() && !closed && !restoring && !keepBlocked) {
            try { disconnectRoute(); } catch (Exception ignored) { }
        }
        owner.changed();
    }
    synchronized void disconnect() throws Exception {
        synchronized (RUNTIME_LOCK) {
            claimRuntime();
            resume.disconnected();
            disconnectRoute();
        }
    }
    private void disconnectRoute() throws Exception {
        if (closed || guard.mode() == NetworkGuard.Mode.SYSTEM) return;
        guard.releasing(); status = "正在断开代理";
        try {
            SafeHttp.blockNetwork(); owner.pauseDownloads(); owner.changed(); owner.pauseNetworkPages();
            stopRuntime();
            if (!dnsSetting.isEmpty()) {
                try { startDnsOnly(dnsSetting); }
                catch (Exception failure) { dnsSetting = ""; owner.onDnsCoreStopped(); }
            }
            if (!dnsOnly) {
                clearWebViewProxy();
                SafeHttp.outgoingProxy(Proxy.NO_PROXY);
                status = "未连接，使用应用直接网络";
            }
            guard.release();
            owner.reloadNetworkPages(); owner.changed();
        } catch (Exception failure) {
            guard.block(); status = "恢复网络失败";
            if (!closed) {
                SafeHttp.blockNetwork();
                try { applyWebViewProxy(BLOCK_PORT); } catch (Exception ignored) { }
                owner.runOnUiThread(() -> { if (blocked() && !closed) owner.hideWebPages(); });
                owner.changed();
            }
            stopRuntime(); throw failure;
        }
    }
    void closing() {
        synchronized (lifetime) { closed = true; connectionGeneration++; SafeHttp.blockNetwork(); }
        // Do not asynchronously clear a process-wide override here: its acknowledgement
        // can arrive after a successor Activity has installed a protected route.
    }
    synchronized void shutdown() {
        synchronized (RUNTIME_LOCK) {
            if (runtimeOwner != null && runtimeOwner != this) return;
            stopRuntime();
            if (runtimeOwner == this) runtimeOwner = null;
        }
    }
    private static int freePort() throws Exception { try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) { return socket.getLocalPort(); } }
}
