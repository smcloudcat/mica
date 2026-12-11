package com.mica.tunprobe;

import android.app.Instrumentation;
import android.os.Bundle;
import android.os.Process;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

/** Independent UID; plain sockets intentionally do not bind/protect/bypass VPN. */
public final class ProbeInstrumentation extends Instrumentation {
    private Bundle args;
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        args = arguments == null ? new Bundle() : arguments;
        start();
    }
    @Override public void onStart() {
        Bundle summary = new Bundle();
        summary.putInt("uid", Process.myUid());
        int passed = 0;
        try {
            int port = number("port", 18777, 1, 65535);
            int tcpPort = number("tcpPort", port, 1, 65535);
            int udpPort = number("udpPort", port, 1, 65535);
            int timeout = number("timeoutMs", 5000, 100, 60000);
            // Post-failure direct control: same separate UID, host echo without SOCKS.
            boolean direct = "true".equals(args.getString("direct"));
            String[] targets = direct ? new String[]{"10.0.2.2"}
                    : new String[]{"192.0.2.2", "2001:db8::2"};
            boolean dns = "true".equals(args.getString("dns"));
            if (dns && direct) throw new IllegalArgumentException("dns requires VPN mode, not direct");
            summary.putString("dnsEvidence", dns ? "raw_udp_dns_not_android_system_resolver" : "disabled");
            int repeats = number("repeats", 1, 1, 10000);
            int total = targets.length * 2 * repeats + (dns ? 2 : 0);
            summary.putInt("total", total);
            if (dns) {
                targets[0] = resolveFixture(1, timeout);
                passed++;
                targets[1] = resolveFixture(28, timeout);
                passed++;
            }
            for (int iteration = 0; iteration < repeats; iteration++) {
            for (String address : targets) {
                for (boolean udp : new boolean[]{false, true}) {
                    String name = (udp ? "udp" : "tcp") + (address.indexOf(':') >= 0 ? "6" : "4");
                    String nonce = "tunprobe/" + Process.myUid() + "/" + name + "/" + UUID.randomUUID();
                    byte[] payload = nonce.getBytes(StandardCharsets.UTF_8);
                    long started = System.nanoTime();
                    Bundle item = new Bundle();
                    item.putInt("uid", Process.myUid());
                    item.putString("probe", name);
                    item.putString("targetSource", dns ? "validated_raw_udp_dns" : "literal");
                    item.putInt("iteration", iteration);
                    item.putString("target", address);
                    item.putInt("port", udp ? udpPort : tcpPort);
                    item.putString("nonce", nonce);
                    try {
                        InetSocketAddress target = new InetSocketAddress(InetAddress.getByName(address), udp ? udpPort : tcpPort);
                        if (udp) udp(target, payload, timeout); else tcp(target, payload, timeout);
                        item.putString("result", "PASS");
                        passed++;
                    } catch (Exception e) {
                        item.putString("result", "FAIL");
                        item.putString("error", e.getClass().getSimpleName() + ": " + e.getMessage());
                    }
                    item.putLong("elapsedMs", (System.nanoTime() - started) / 1000000);
                    item.putString("stream", name + " " + item.getString("result") + " uid=" + Process.myUid() + " target=" + address + " nonce=" + nonce + "\n");
                    sendStatus(0, item);
                }
            }
            }
            summary.putInt("passed", passed);
            summary.putInt("total", total);
            summary.putString("stream", "TUN probe uid=" + Process.myUid() + " passed=" + passed + "/" + total + "\n");
            finish(passed == total ? -1 : 0, summary);
        } catch (Exception e) {
            summary.putInt("passed", passed);
            summary.putString("error", e.toString());
            finish(0, summary);
        }
    }
    // Must match TunConfig.DNS. This sends DNS datagrams through the independent
    // UID's VPN sockets; it deliberately makes NO claim about Android/netd DNS.
    private String resolveFixture(int type, int timeout) throws Exception {
        Bundle item = new Bundle();
        item.putInt("uid", Process.myUid());
        item.putString("probe", type == 1 ? "dnsA" : "dnsAAAA");
        item.putString("evidence", "raw_udp_dns_not_android_system_resolver");
        item.putString("server", "223.5.5.5:53");
        item.putString("domain", "tun-fixture.invalid");
        int id = UUID.randomUUID().hashCode() & 0xffff;
        item.putInt("transactionId", id);
        long started = System.nanoTime();
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            out.writeShort(id); out.writeShort(0x0100); out.writeShort(1);
            out.writeShort(0); out.writeShort(0); out.writeShort(0);
            for (String label : new String[]{"tun-fixture", "invalid"}) {
                byte[] encoded = label.getBytes(StandardCharsets.US_ASCII);
                out.writeByte(encoded.length); out.write(encoded);
            }
            out.writeByte(0); out.writeShort(type); out.writeShort(1);
            byte[] query = bytes.toByteArray();
            byte[] buffer = new byte[512];
            int length;
            try (DatagramSocket socket = new DatagramSocket()) {
                socket.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{(byte)223, 5, 5, 5}), 53));
                socket.setSoTimeout(timeout);
                socket.send(new DatagramPacket(query, query.length));
                DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
                socket.receive(reply);
                length = reply.getLength();
            }
            int size = type == 1 ? 4 : 16;
            int offset = query.length;
            if (length != offset + 12 + size || word(buffer, 0) != id
                    || word(buffer, 2) != 0x8180 || word(buffer, 4) != 1
                    || word(buffer, 6) != 1 || word(buffer, 8) != 0 || word(buffer, 10) != 0
                    || !Arrays.equals(Arrays.copyOfRange(buffer, 12, offset), Arrays.copyOfRange(query, 12, offset))
                    || word(buffer, offset) != 0xc00c || word(buffer, offset + 2) != type
                    || word(buffer, offset + 4) != 1 || word(buffer, offset + 10) != size)
                throw new IllegalStateException("DNS transaction/header/question/answer mismatch");
            byte[] resolved = Arrays.copyOfRange(buffer, offset + 12, length);
            byte[] expected = type == 1 ? new byte[]{(byte)192, 0, 2, 2}
                    : new byte[]{0x20, 1, 0x0d, (byte)0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2};
            if (!Arrays.equals(resolved, expected)) throw new IllegalStateException("DNS reserved target mismatch");
            String address = InetAddress.getByAddress(resolved).getHostAddress();
            item.putString("target", address);
            item.putString("result", "PASS");
            return address;
        } catch (Exception error) {
            item.putString("result", "FAIL");
            item.putString("error", error.toString());
            throw error;
        } finally {
            item.putLong("elapsedMs", (System.nanoTime() - started) / 1000000);
            item.putString("stream", item.getString("probe") + " " + item.getString("result")
                    + " evidence=raw_udp_dns_not_android_system_resolver uid=" + Process.myUid()
                    + " transactionId=" + id + " target=" + item.getString("target") + "\n");
            sendStatus(0, item);
        }
    }
    private static int word(byte[] data, int offset) {
        return ((data[offset] & 255) << 8) | (data[offset + 1] & 255);
    }
    private int number(String key, int fallback, int min, int max) {
        String text = args.getString(key);
        int value = text == null ? fallback : Integer.parseInt(text);
        if (value < min || value > max) throw new IllegalArgumentException(key + " must be " + min + ".." + max);
        return value;
    }
    private static void tcp(InetSocketAddress target, byte[] payload, int timeout) throws Exception {
        try (Socket socket = new Socket()) {
            long deadline = System.nanoTime() + timeout * 1000000L;
            socket.connect(target, timeout);
            socket.getOutputStream().write(payload);
            socket.getOutputStream().flush();
            byte[] reply = new byte[payload.length];
            InputStream input = socket.getInputStream();
            int offset = 0;
            while (offset < reply.length) {
                long remaining = (deadline - System.nanoTime()) / 1000000L;
                if (remaining <= 0) throw new java.net.SocketTimeoutException("TCP echo deadline");
                socket.setSoTimeout((int) Math.max(1, remaining));
                int n = input.read(reply, offset, reply.length - offset);
                if (n < 0) throw new EOFException("Short echo: " + offset);
                offset += n;
            }
            if (!Arrays.equals(payload, reply)) throw new IllegalStateException("TCP nonce mismatch");
        }
    }
    private static void udp(InetSocketAddress target, byte[] payload, int timeout) throws Exception {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.connect(target);
            socket.setSoTimeout(timeout);
            socket.send(new DatagramPacket(payload, payload.length));
            byte[] buffer = new byte[payload.length + 1];
            DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
            socket.receive(reply);
            if (reply.getLength() != payload.length || !Arrays.equals(payload, Arrays.copyOf(buffer, reply.getLength())))
                throw new IllegalStateException("UDP nonce mismatch");
        }
    }
}
