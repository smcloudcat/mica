package com.mica.browser.web;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import com.mica.browser.app.Logs;
import android.net.Uri;

import java.net.InetSocketAddress;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 抓取一个 HTTPS 站点的证书链。
 *
 * <p>WebView 不对外暴露服务器证书，所以这里自己开一条 TLS 连接，
 * 握手后把整条链读出来（只读取，不做任何校验，校验失败也要能看到证书）。</p>
 */
public final class CertInfo {

    private CertInfo() {}

    /** 单张证书。 */
    public static final class Node {
        public String subject = "";
        public String issuer = "";
        public String notBefore = "";
        public String notAfter = "";
        public String serial = "";
        public String keyAlg = "";
        public String sigAlg = "";
        public String sha256 = "";
        public String san = "";
        public boolean expired;
    }

    /** 一次抓取的结果。 */
    public static final class Result {
        public String host = "";
        public int port = 443;
        public String protocol = "";
        public String cipher = "";
        public String error = "";
        public final List<Node> chain = new ArrayList<>();

        public boolean ok() {
            return error == null || error.isEmpty();
        }
    }

    /** 阻塞调用，请放在后台线程。 */
    public static Result fetch(String url) {
        CertTask task = new CertTask(null);
        try { return fetch(url, task); } finally { task.finish(); }
    }

    /** The caller owns task cancellation and completion. No HTTP request or credentials are sent. */
    public static Result fetch(String url, CertTask task) {
        Result r = new Result();
        String host;
        int port = 443;
        try {
            Uri u = Uri.parse(url.startsWith("http") ? url : "https://" + url);
            host = u.getHost();
            if (u.getPort() > 0) port = u.getPort();
        } catch (Throwable t) {
            r.error = I18n.s(R.string.p34_module_address_parse_failed);
            return r;
        }
        if (host == null || host.isEmpty()) {
            r.error = I18n.s(R.string.p34_module_no_hostname);
            return r;
        }
        r.host = host;
        r.port = port;

        SSLSocket socket = null;
        try {
            task.check();
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{TRUST_ALL}, new SecureRandom());
            socket = (SSLSocket) ctx.getSocketFactory().createSocket();
            task.attach(socket);
            // Register the socket before hostname resolution; cancellation also interrupts the worker.
            InetSocketAddress address = new InetSocketAddress(host, port);
            task.check();
            socket.connect(address, task.timeout(8000));
            socket.setSoTimeout(task.timeout(8000));
            try {
                SSLParameters p = socket.getSSLParameters();
                p.setServerNames(Collections.singletonList(new SNIHostName(host)));
                socket.setSSLParameters(p);
            } catch (Throwable e) {
                // 忽略：SNI 只接受域名，IP 直连时跳过
                Logs.d("cert", "设置 SNI 失败（IP 直连属正常）", e);
            }
            task.check();
            socket.startHandshake();
            task.check();
            SSLSession session = socket.getSession();
            r.protocol = session.getProtocol();
            r.cipher = session.getCipherSuite();
            Certificate[] chain = session.getPeerCertificates();
            if (chain != null) {
                for (Certificate c : chain) {
                    if (c instanceof X509Certificate) r.chain.add(node((X509Certificate) c));
                }
            }
            if (r.chain.isEmpty()) r.error = I18n.s(R.string.p34_module_no_certificate);
            task.check();
        } catch (Throwable t) {
            r.error = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : "：" + t.getMessage());
        } finally {
            task.detach(socket);
            try {
                if (socket != null) socket.close();
            } catch (Throwable e) {
                Logs.d("cert", "Certificate socket close failed", e);
            }
        }
        return r;
    }

    private static Node node(X509Certificate c) {
        Node n = new Node();
        n.subject = c.getSubjectDN() == null ? "" : c.getSubjectDN().getName();
        n.issuer = c.getIssuerDN() == null ? "" : c.getIssuerDN().getName();
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA);
        try {
            n.notBefore = f.format(c.getNotBefore());
            n.notAfter = f.format(c.getNotAfter());
            n.expired = c.getNotAfter().getTime() < System.currentTimeMillis();
            } catch (Throwable e) {
                Logs.d("cert", "关闭探测 socket 失败", e);
            }
        try {
            n.serial = c.getSerialNumber().toString(16).toUpperCase(Locale.ROOT);
        } catch (Throwable e) {
            Logs.d("cert", "格式化证书有效期失败", e);
        }
        n.sigAlg = c.getSigAlgName() == null ? "" : c.getSigAlgName();
        n.keyAlg = keyLabel(c);
        n.sha256 = sha256(c);
        n.san = san(c);
        return n;
    }

    private static String keyLabel(X509Certificate c) {
        try {
            java.security.PublicKey k = c.getPublicKey();
            String alg = k.getAlgorithm();
            int bits = 0;
            if (k instanceof RSAPublicKey) bits = ((RSAPublicKey) k).getModulus().bitLength();
            else if (k instanceof ECPublicKey) bits = ((ECPublicKey) k).getParams().getCurve().getField().getFieldSize();
            return bits > 0 ? alg + " " + bits + " bit" : alg;
        } catch (Throwable t) {
            return "";
        }
    }

    private static String sha256(X509Certificate c) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(c.getEncoded());
            StringBuilder sb = new StringBuilder(d.length * 3);
            for (int i = 0; i < d.length; i++) {
                if (i > 0) sb.append(':');
                sb.append(String.format(Locale.ROOT, "%02X", d[i]));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String san(X509Certificate c) {
        try {
            Collection<List<?>> names = c.getSubjectAlternativeNames();
            if (names == null || names.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            int shown = 0;
            for (List<?> item : names) {
                if (item.size() < 2) continue;
                Object type = item.get(0);
                Object val = item.get(1);
                if (!(type instanceof Integer) || val == null) continue;
                int t = (Integer) type;
                if (t != 2 && t != 7) continue;       // 2=DNS 7=IP
                if (shown > 0) sb.append("  ");
                sb.append(String.valueOf(val));
                if (++shown >= 6) {
                    sb.append(" …");
                    break;
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static final X509TrustManager TRUST_ALL = new X509TrustManager() {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    };
}
