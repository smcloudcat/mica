package com.mica.browser.dns;

import java.util.ArrayList;
import java.util.List;

/** DNS 服务预设。 */
public class DnsServer {

    public final String id;
    public final String name;
    public final String desc;
    public final String ip;
    public final String doh;

    public DnsServer(String id, String name, String desc, String ip, String doh) {
        this.id = id;
        this.name = name;
        this.desc = desc;
        this.ip = ip;
        this.doh = doh;
    }

    public boolean hasDoh() {
        return doh != null && !doh.isEmpty();
    }

    public static final List<DnsServer> PRESETS = new ArrayList<>();

    static {
        PRESETS.add(new DnsServer("system", "系统默认", "跟随网络分配，不启用本地 DNS 代理", "", ""));
        PRESETS.add(new DnsServer("alidns", "阿里 AliDNS", "国内速度稳定，支持加密解析", "223.5.5.5", "https://dns.alidns.com/dns-query"));
        PRESETS.add(new DnsServer("dnspod", "腾讯 DNSPod", "低延迟，国内线路友好", "119.29.29.29", "https://doh.pub/dns-query"));
        PRESETS.add(new DnsServer("114", "114 DNS", "老牌公共解析，响应快", "114.114.114.114", ""));
        PRESETS.add(new DnsServer("cloudflare", "Cloudflare 1.1.1.1", "隐私优先，全球任播", "1.1.1.1", "https://cloudflare-dns.com/dns-query"));
        PRESETS.add(new DnsServer("google", "Google 8.8.8.8", "全球覆盖，结果中立", "8.8.8.8", "https://dns.google/dns-query"));
        PRESETS.add(new DnsServer("quad9", "Quad9 9.9.9.9", "内置恶意域名拦截", "9.9.9.9", "https://dns.quad9.net/dns-query"));
        PRESETS.add(new DnsServer("adguard", "AdGuard DNS", "广告与追踪拦截", "94.140.14.14", "https://dns.adguard-dns.com/dns-query"));
        PRESETS.add(new DnsServer("opendns", "OpenDNS", "家长控制与统计", "208.67.222.222", ""));
        PRESETS.add(new DnsServer("custom", "自定义", "使用下方地址（明文 IP 或 DoH 地址）", "", ""));
    }

    public static DnsServer byId(String id) {
        for (DnsServer d : PRESETS) if (d.id.equals(id)) return d;
        return PRESETS.get(0);
    }
}
