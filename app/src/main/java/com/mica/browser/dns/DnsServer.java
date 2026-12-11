package com.mica.browser.dns;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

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

    // Keep the existing field-based API, but resolve preset text when read, not at class loading.
    // No caller mutates this predefined list; each access returns a current-language snapshot.
    public static final List<DnsServer> PRESETS = new java.util.AbstractList<DnsServer>() {
        @Override public DnsServer get(int index) { return localizedPresets().get(index); }
        @Override public int size() { return 10; }
    };

    private static List<DnsServer> localizedPresets() {
        List<DnsServer> presets = new ArrayList<>();
        presets.add(new DnsServer("system", I18n.s(R.string.p34_network_system_name), I18n.s(R.string.p34_network_system_desc), "", ""));
        presets.add(new DnsServer("alidns", I18n.s(R.string.p34_network_ali_name), I18n.s(R.string.p34_network_ali_desc), "223.5.5.5", "https://dns.alidns.com/dns-query"));
        presets.add(new DnsServer("dnspod", I18n.s(R.string.p34_network_tencent_name), I18n.s(R.string.p34_network_tencent_desc), "119.29.29.29", "https://doh.pub/dns-query"));
        presets.add(new DnsServer("114", "114 DNS", I18n.s(R.string.p34_network_114_desc), "114.114.114.114", ""));
        presets.add(new DnsServer("cloudflare", "Cloudflare 1.1.1.1", I18n.s(R.string.p34_network_cf_desc), "1.1.1.1", "https://cloudflare-dns.com/dns-query"));
        presets.add(new DnsServer("google", "Google 8.8.8.8", I18n.s(R.string.p34_network_google_desc), "8.8.8.8", "https://dns.google/dns-query"));
        presets.add(new DnsServer("quad9", "Quad9 9.9.9.9", I18n.s(R.string.p34_network_quad_desc), "9.9.9.9", "https://dns.quad9.net/dns-query"));
        presets.add(new DnsServer("adguard", "AdGuard DNS", I18n.s(R.string.p34_network_adguard_desc), "94.140.14.14", "https://dns.adguard-dns.com/dns-query"));
        presets.add(new DnsServer("opendns", "OpenDNS", I18n.s(R.string.p34_network_open_desc), "208.67.222.222", ""));
        presets.add(new DnsServer("custom", I18n.s(R.string.p34_network_custom_name), I18n.s(R.string.p34_network_custom_desc), "", ""));
        return presets;
    }

    public static DnsServer byId(String id) {
        for (DnsServer d : PRESETS) if (d.id.equals(id)) return d;
        return PRESETS.get(0);
    }
}
