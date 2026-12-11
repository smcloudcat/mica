package com.mica.browser.dns;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import com.mica.browser.app.Logs;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * DNS over HTTPS（RFC 8484）客户端。
 *
 * <p>VPN 开启后，系统解析器已经指向本机 DNS 代理，此时再用域名去解析 DoH 服务器
 * 会形成递归死锁。因此这里改为「候选 IP 直连 + 显式 SNI」：
 * 优先使用预设服务器自带的 IP，其次用硬编码的已知 DoH 端点 IP，
 * 最后才是启动瞬间（VPN 未起时）真正解析到的地址。</p>
 */
public class DohClient {

    /** 常见 DoH 端点的已知 IP，避免依赖域名解析。 */
    private static final Map<String, String[]> KNOWN_IPS = new HashMap<>();

    static {
        KNOWN_IPS.put("dns.alidns.com", new String[]{"223.5.5.5", "223.6.6.6"});
        KNOWN_IPS.put("doh.pub", new String[]{"1.12.12.12", "120.53.53.53"});
        KNOWN_IPS.put("doh.360.cn", new String[]{"101.226.4.6", "218.30.118.6"});
        KNOWN_IPS.put("cloudflare-dns.com", new String[]{"1.1.1.1", "1.0.0.1"});
        KNOWN_IPS.put("dns.google", new String[]{"8.8.8.8", "8.8.4.4"});
        KNOWN_IPS.put("dns.quad9.net", new String[]{"9.9.9.9", "149.112.112.112"});
        KNOWN_IPS.put("dns.adguard-dns.com", new String[]{"94.140.14.14", "94.140.15.15"});
        KNOWN_IPS.put("doh.opendns.com", new String[]{"208.67.222.222", "208.67.220.220"});
    }

    private static final int CONNECT_TIMEOUT = 5000;
    private static final int READ_TIMEOUT = 6000;

    private final String host;
    private final int port;
    private final String path;
    private final String hintIp;

    /** 候选 IP（去重后按优先级排列），建链时逐个尝试。 */
    private final List<String> candidates = new ArrayList<>();
    private volatile int current = 0;
    private volatile long lastAllFailAt = 0L;

    // Query serialization must never prevent another thread from cancelling network I/O.
    private final Object socketLock = new Object();
    private volatile boolean closed;
    private Socket rawSocket;
    private SSLSocket sslSocket;
    private InputStream in;
    private OutputStream out;

    public DohClient(String dohUrl, String hintIp) throws IOException {
        URL u = new URL(dohUrl);
        if (!"https".equalsIgnoreCase(u.getProtocol())) throw new IOException(I18n.s(R.string.p34_network_doh_https));
        this.host = u.getHost();
        this.port = u.getPort() > 0 ? u.getPort() : 443;
        this.hintIp = hintIp == null ? "" : hintIp.trim();
        String p = u.getPath();
        if (p == null || p.isEmpty()) p = "/dns-query";
        if (u.getQuery() != null && !u.getQuery().isEmpty()) p = p + "?" + u.getQuery();
        this.path = p;
        buildCandidates();
    }

    public String host() {
        return host;
    }

    private void buildCandidates() {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        // 1) 预设服务器自带的明文 IP（同一提供方，通常同样提供 DoH）
        if (!hintIp.isEmpty() && isIpLiteral(hintIp)) set.add(hintIp);
        // 2) 已知端点 IP
        String[] known = KNOWN_IPS.get(host.toLowerCase());
        if (known != null) {
            for (String s : known) set.add(s);
        }
        // 3) 启动瞬间（VPN 尚未建立）真正解析出的地址
        for (String s : resolveNow(host)) set.add(s);
        candidates.addAll(set);
    }

    /** 在开启 VPN 之前调用，补全候选 IP。 */
    public void presolve() {
        if (!candidates.isEmpty()) return;
        for (String s : resolveNow(host)) {
            if (!candidates.contains(s)) candidates.add(s);
        }
    }

    private static boolean isIpLiteral(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(Character.isDigit(c) || c == '.' || c == ':')) return false;
        }
        return true;
    }

    private static List<String> resolveNow(String host) {
        List<String> out = new ArrayList<>();
        try {
            InetAddress[] all = InetAddress.getAllByName(host);
            if (all != null) {
                for (InetAddress a : all) {
                    String s = a.getHostAddress();
                    if (s != null && !out.contains(s)) out.add(s);
                }
            }
        } catch (Throwable e) {
            // 可降级：拿不到系统 DNS 结果就用传入的候选 IP
            Logs.w("doh", "解析 DoH 域名的候选 IP 失败", e);
        }
        return out;
    }

    private static final class ConnectUnavailableException extends IOException {
        ConnectUnavailableException(String message) { super(message); }
    }

    private void connect() throws IOException {
        checkOpen();
        if (candidates.isEmpty()) throw new ConnectUnavailableException(I18n.s(R.string.p34_network_doh_no_ip, host));
        // 刚刚全部失败过，短时间内直接让调用方回退，避免每次查询都卡住
        if (System.currentTimeMillis() - lastAllFailAt < 30000) {
            throw new ConnectUnavailableException(I18n.s(R.string.p34_network_doh_unavailable));
        }
        IOException last = null;
        int n = candidates.size();
        for (int k = 0; k < n; k++) {
            int idx = (current + k) % n;
            String ip = candidates.get(idx);
            try {
                open(ip);
                current = idx; // 记住可用节点
                return;
            } catch (IOException e) {
                last = e;
                disconnect();
                checkOpen();
            }
        }
        lastAllFailAt = System.currentTimeMillis();
        throw last != null ? last : new ConnectUnavailableException(I18n.s(R.string.p34_network_doh_connect, host));
    }

    private void open(String ip) throws IOException {
        disconnect();
        Socket s = new Socket();
        synchronized (socketLock) {
            if (closed) {
                s.close();
                checkOpen();
            }
            // Publish before connect so stop can cancel even connection establishment.
            rawSocket = s;
        }
        s.setTcpNoDelay(true);
        s.connect(new InetSocketAddress(ip, port), CONNECT_TIMEOUT);
        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket ssl = (SSLSocket) factory.createSocket(s, host, port, true);
        synchronized (socketLock) {
            if (closed) {
                ssl.close();
                checkOpen();
            }
            sslSocket = ssl;
        }
        ssl.setSoTimeout(READ_TIMEOUT);
        ssl.startHandshake();
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.getSession())) {
            disconnect();
            throw new IOException(I18n.s(R.string.p34_network_doh_certificate));
        }
        in = ssl.getInputStream();
        out = ssl.getOutputStream();
        checkOpen();
    }

    public synchronized byte[] query(byte[] dnsMessage) throws IOException {
        checkOpen();
        if (dnsMessage.length < 12) throw new IOException(I18n.s(R.string.p34_network_dns_short));
        byte[] body = dnsMessage.clone();
        body[0] = 0;
        body[1] = 0;
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                checkOpen();
                SSLSocket connection;
                synchronized (socketLock) { connection = sslSocket; }
                if (connection == null || connection.isClosed() || !connection.isConnected()) connect();
                checkOpen();
                writeRequest(body);
                byte[] resp = readResponse();
                checkOpen();
                if (resp.length >= 2) {
                    resp[0] = dnsMessage[0];
                    resp[1] = dnsMessage[1];
                }
                return resp;
            } catch (IOException e) {
                last = e;
                disconnect();
                checkOpen();
                // 连接阶段就失败（候选 IP 全挂），没必要再试一次
                if (e instanceof ConnectUnavailableException) break;
            }
        }
        throw last != null ? last : new IOException(I18n.s(R.string.p34_network_doh_failed));
    }

    private void writeRequest(byte[] body) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("POST ").append(path).append(" HTTP/1.1\r\n");
        sb.append("Host: ").append(host).append("\r\n");
        sb.append("Accept: application/dns-message\r\n");
        sb.append("Content-Type: application/dns-message\r\n");
        sb.append("Content-Length: ").append(body.length).append("\r\n");
        sb.append("Connection: keep-alive\r\n\r\n");
        out.write(sb.toString().getBytes("UTF-8"));
        out.write(body);
        out.flush();
    }

    private byte[] readResponse() throws IOException {
        String statusLine = readLine(in);
        if (statusLine == null) throw new IOException(I18n.s(R.string.p34_network_doh_no_response));
        if (!statusLine.contains(" 200")) throw new IOException(I18n.s(R.string.p34_network_doh_status, statusLine));
        int contentLength = -1;
        boolean chunked = false;
        String line;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            String lower = line.toLowerCase();
            if (lower.startsWith("content-length:")) {
                contentLength = Integer.parseInt(line.substring(15).trim());
            } else if (lower.startsWith("transfer-encoding:") && lower.contains("chunked")) {
                chunked = true;
            }
        }
        if (chunked) return readChunked(in);
        if (contentLength <= 0) throw new IOException(I18n.s(R.string.p34_network_doh_length));
        byte[] data = new byte[contentLength];
        int read = 0;
        while (read < contentLength) {
            int n = in.read(data, read, contentLength - read);
            if (n < 0) throw new IOException(I18n.s(R.string.p34_network_doh_truncated));
            read += n;
        }
        return data;
    }

    private byte[] readChunked(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        while (true) {
            String sizeLine = readLine(is);
            if (sizeLine == null) break;
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
            int size = Integer.parseInt(sizeLine.trim(), 16);
            if (size == 0) {
                readLine(is);
                break;
            }
            byte[] chunk = new byte[size];
            int read = 0;
            while (read < size) {
                int n = is.read(chunk, read, size - read);
                if (n < 0) break;
                read += n;
            }
            bos.write(chunk, 0, read);
            readLine(is);
        }
        return bos.toByteArray();
    }

    private static String readLine(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int c;
        while ((c = is.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') bos.write(c);
            if (bos.size() > 8192) break;
        }
        if (c == -1 && bos.size() == 0) return null;
        return bos.toString("UTF-8");
    }

    private void checkOpen() throws IOException {
        if (closed || Thread.currentThread().isInterrupted()) throw new IOException("DoH client closed");
    }

    /** Terminal cancellation, independent of the query monitor. Idempotent. */
    public void closeQuietly() {
        synchronized (socketLock) {
            closed = true;
        }
        disconnect();
    }

    private void disconnect() {
        final Socket raw;
        final SSLSocket ssl;
        synchronized (socketLock) {
            raw = rawSocket;
            ssl = sslSocket;
            rawSocket = null;
            sslSocket = null;
        }
        // Close the transport first: TLS close_notify must not wait behind a blocked TLS read/write.
        try {
            if (raw != null) raw.close();
        } catch (Exception e) {
            Logs.d("doh", "关闭 rawSocket 失败", e);
        }
        try {
            if (ssl != null) ssl.close();
        } catch (Exception e) {
            Logs.d("doh", "关闭 sslSocket 失败", e);
        }
        // Streams are query-thread confined; do not null them while readResponse is using them.
    }
}
