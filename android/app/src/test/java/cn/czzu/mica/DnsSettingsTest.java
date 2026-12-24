package cn.czzu.mica;

import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class DnsSettingsTest {
    @Test public void acceptsOnlyOneToThreeUniquePublicLiteralIps() {
        assertEquals(List.of(), SafeHttp.dnsServers(""));
        assertEquals(List.of(), SafeHttp.dnsServers(null));
        assertEquals(List.of("1.1.1.1"), SafeHttp.dnsServers("1.1.1.1"));
        assertEquals(List.of("1.1.1.1","8.8.8.8","223.5.5.5"), SafeHttp.dnsServers(" 1.1.1.1, 8.8.8.8，223.5.5.5 "));
        assertEquals(List.of("2606:4700:4700::1111"), SafeHttp.dnsServers("[2606:4700:4700::1111]"));
        for (String bad : new String[]{"1.1.1.1,1.1.1.1","1.1.1.1,8.8.8.8,9.9.9.9,223.5.5.5",
            "127.0.0.1","10.0.0.1","192.168.1.1","169.254.169.254","100.64.0.1","0.0.0.0",
            "::1","fc00::1","::ffff:127.0.0.1","dns.example.com","https://1.1.1.1/dns-query","1.1.1.1:53","a".repeat(201)})
            assertThrows(bad, IllegalArgumentException.class, () -> SafeHttp.dnsServers(bad));
    }
    @Test public void mihomoDnsConfigIsDisabledByDefaultAndUsesValidatedNameservers() {
        assertEquals(Map.of("enable",false), SafeHttp.mihomoDns(List.of()));
        Map<String,Object> config = SafeHttp.mihomoDns(SafeHttp.dnsServers("1.1.1.1,[2606:4700:4700::1111]"));
        assertEquals(Boolean.TRUE, config.get("enable"));
        assertEquals("normal", config.get("enhanced-mode"));
        assertEquals(List.of("1.1.1.1","[2606:4700:4700::1111]"), config.get("nameserver"));
        assertEquals(List.of("1.1.1.1","[2606:4700:4700::1111]"), config.get("direct-nameserver"));
        assertEquals(List.of(), config.get("fallback"));
    }
}
