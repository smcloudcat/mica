package cn.czzu.mica;

import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class DnsSettingsTest {
    @Test public void acceptsPublicIpsTcpAndHttpsDohOnly() {
        assertEquals(List.of(), SafeHttp.dnsServers(""));
        assertEquals(List.of(), SafeHttp.dnsServers(null));
        assertEquals(List.of("1.1.1.1"), SafeHttp.dnsServers("1.1.1.1"));
        assertEquals(List.of("1.1.1.1","8.8.8.8","223.5.5.5"), SafeHttp.dnsServers(" 1.1.1.1, 8.8.8.8，223.5.5.5 "));
        assertEquals(List.of("2606:4700:4700::1111"), SafeHttp.dnsServers("[2606:4700:4700::1111]"));
        assertEquals(List.of("https://dns.alidns.com/dns-query"), SafeHttp.dnsServers("https://dns.alidns.com/dns-query"));
        assertEquals(List.of("https://doh.pub/dns-query"), SafeHttp.dnsServers("https://doh.pub"));
        assertEquals(List.of("https://223.5.5.5:8443/dns-query"), SafeHttp.dnsServers("https://223.5.5.5:8443/dns-query"));
        assertEquals(List.of("tcp://223.5.5.5:53"), SafeHttp.dnsServers("tcp://223.5.5.5"));
        for (String bad : new String[]{"1.1.1.1,1.1.1.1","1.1.1.1,8.8.8.8,9.9.9.9,223.5.5.5",
            "127.0.0.1","10.0.0.1","192.168.1.1","169.254.169.254","100.64.0.1","0.0.0.0",
            "::1","fc00::1","::ffff:127.0.0.1","dns.example.com",
            "http://1.1.1.1/dns-query","https://127.0.0.1/dns-query","https://user:pw@dns.alidns.com/dns-query",
            "https://dns.alidns.com/dns-query?x=1","tcp://127.0.0.1","1.1.1.1:53","a".repeat(501)})
            assertThrows(bad, IllegalArgumentException.class, () -> SafeHttp.dnsServers(bad));
    }
    @Test public void mihomoDnsConfigIsDisabledByDefaultAndUsesDohBootstrap() {
        assertEquals(Map.of("enable",false), SafeHttp.mihomoDns(List.of()));
        Map<String,Object> config = SafeHttp.mihomoDns(SafeHttp.dnsServers("https://dns.alidns.com/dns-query,1.1.1.1"));
        assertEquals(Boolean.TRUE, config.get("enable"));
        assertEquals("normal", config.get("enhanced-mode"));
        assertEquals(Boolean.TRUE, config.get("respect-rules"));
        assertEquals(List.of("https://dns.alidns.com/dns-query","1.1.1.1"), config.get("nameserver"));
        assertEquals(List.of("https://223.5.5.5/dns-query","https://1.12.12.12/dns-query"), config.get("default-nameserver"));
        assertEquals(List.of("https://223.5.5.5/dns-query","https://1.12.12.12/dns-query"), config.get("proxy-server-nameserver"));
        assertEquals(List.of(), config.get("fallback"));
    }
}
