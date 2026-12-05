package com.mica.browser.dns;

/** IPv4 / UDP 报文构造与校验和。 */
public final class IpPackets {

    private IpPackets() {}

    public static int u8(byte[] b, int i) { return b[i] & 0xFF; }

    public static int u16(byte[] b, int i) { return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF); }

    public static int srcPort(byte[] p, int ihl) { return u16(p, ihl); }

    public static int dstPort(byte[] p, int ihl) { return u16(p, ihl + 2); }

    public static int protocol(byte[] p) { return p[9] & 0xFF; }

    public static int headerLength(byte[] p) { return (p[0] & 0x0F) * 4; }

    public static int totalLength(byte[] p) { return u16(p, 2); }

    public static byte[] udpPayload(byte[] p) {
        int ihl = headerLength(p);
        int len = totalLength(p);
        if (len <= 0 || len > p.length) len = p.length;
        int udpLen = u16(p, ihl + 4);
        int start = ihl + 8;
        int end = ihl + (udpLen > 8 ? udpLen : (len - ihl));
        if (end > p.length) end = p.length;
        if (start >= end) return new byte[0];
        byte[] out = new byte[end - start];
        System.arraycopy(p, start, out, 0, out.length);
        return out;
    }

    /** 用查询包构造对应的 UDP 应答 IP 包。 */
    public static byte[] buildUdpReply(byte[] query, byte[] payload) {
        int ihl = headerLength(query);
        int total = 20 + 8 + payload.length;
        byte[] out = new byte[total];

        out[0] = 0x45;
        out[1] = 0;
        out[2] = (byte) (total >> 8);
        out[3] = (byte) total;
        out[4] = query[4];
        out[5] = query[5];
        out[6] = 0x40; // DF
        out[7] = 0;
        out[8] = 64;
        out[9] = 17;
        out[10] = 0;
        out[11] = 0;
        // 源/目的互换
        System.arraycopy(query, 16, out, 12, 4);
        System.arraycopy(query, 12, out, 16, 4);
        int sum = checksum(out, 0, 20, 0);
        out[10] = (byte) (sum >> 8);
        out[11] = (byte) sum;

        int sp = u16(query, ihl + 2); // 原目的端口(53)
        int dp = u16(query, ihl);     // 原源端口
        out[20] = (byte) (sp >> 8);
        out[21] = (byte) sp;
        out[22] = (byte) (dp >> 8);
        out[23] = (byte) dp;
        int udpLen = 8 + payload.length;
        out[24] = (byte) (udpLen >> 8);
        out[25] = (byte) udpLen;
        out[26] = 0;
        out[27] = 0;
        System.arraycopy(payload, 0, out, 28, payload.length);

        int csum = udpChecksum(out, 20, udpLen, 12, 16);
        if (csum == 0) csum = 0xFFFF;
        out[26] = (byte) (csum >> 8);
        out[27] = (byte) csum;
        return out;
    }

    /** 构造 SERVFAIL(rcode=2) 应答报文，让调用方立即失败而不是一直等待。 */
    public static byte[] dnsFail(byte[] query) {
        if (query.length < 12) return null;
        byte[] out = query.clone();
        out[2] = (byte) (out[2] | 0x80);          // QR = 1 响应
        out[3] = (byte) ((out[3] & 0xF0) | 0x02); // rcode = SERVFAIL
        out[6] = 0; out[7] = 0;                    // ANCOUNT = 0
        out[8] = 0; out[9] = 0;                    // NSCOUNT = 0
        out[10] = 0; out[11] = 0;                  // ARCOUNT = 0
        return out;
    }

    public static int checksum(byte[] data, int offset, int len, int initial) {
        long sum = acc(initial, data, offset, len);
        while ((sum >> 16) != 0) sum = (sum & 0xFFFF) + (sum >> 16);
        return (int) (~sum & 0xFFFF);
    }

    private static long acc(long sum, byte[] d, int off, int len) {
        int i = off;
        int end = off + len;
        while (i + 1 < end) {
            sum += ((d[i] & 0xFF) << 8) | (d[i + 1] & 0xFF);
            i += 2;
        }
        if (i < end) sum += (d[i] & 0xFF) << 8;
        return sum;
    }

    private static int udpChecksum(byte[] pkt, int udpOffset, int udpLen, int srcOff, int dstOff) {
        long sum = 0;
        sum = acc(sum, pkt, srcOff, 4);
        sum = acc(sum, pkt, dstOff, 4);
        sum += 17;       // protocol
        sum += udpLen;   // UDP 长度
        sum = acc(sum, pkt, udpOffset, udpLen); // 校验和字段此时为 0
        while ((sum >> 16) != 0) sum = (sum & 0xFFFF) + (sum >> 16);
        return (int) (~sum & 0xFFFF);
    }
}
