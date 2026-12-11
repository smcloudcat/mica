package com.mica.browser.vpn;

/** Immutable native/Android configuration. No fake-IP DNS or direct DNS escape path. */
public final class TunConfig {
    public static final int MTU = 1500;
    public static final String IPV4 = "10.112.0.1";
    public static final String IPV6 = "fdfe:dcba:9876::1";
    // Real upstream IP: port 53 packets are forwarded by the native SOCKS5 UDP relay.
    public static final String DNS = "223.5.5.5";
    public final int socksPort;

    public TunConfig(int socksPort) {
        if (socksPort < 1 || socksPort > 65535) {
            throw new IllegalArgumentException("Invalid running core SOCKS5 port");
        }
        this.socksPort = socksPort;
    }

    /** hev 2.19.3: udp: udp selects RFC1928 UDP ASSOCIATE, NOT hev UDP-over-TCP. */
    public String yaml() {
        return "tunnel:\n"
                + "  mtu: " + MTU + "\n"
                + "  ipv4: " + IPV4 + "\n"
                + "  ipv6: '" + IPV6 + "'\n"
                + "socks5:\n"
                + "  address: 127.0.0.1\n"
                + "  port: " + socksPort + "\n"
                + "  udp: udp\n"
                + "misc:\n"
                + "  log-level: warn\n";
    }
}
