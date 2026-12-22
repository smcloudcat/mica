package cn.czzu.mica;

import org.junit.Test;
import java.net.InetAddress;
import java.util.Map;
import static org.junit.Assert.*;

public class SafeProfileTest {
    private static final String VALID = "proxies:\n  - name: demo\n    type: trojan\n    server: example.com\n    port: 443\n    password: dummy-test-only\n    sni: example.com\n";
    private void reject(String yaml) throws Exception { try { MicaProxy.parse(yaml,"test"); fail("Unsafe YAML was accepted"); } catch (IllegalArgumentException expected) {} }
    @Test public void acceptsNodesAndDropsExternalConfiguration() throws Exception {
        MicaProxy.Profile parsed = MicaProxy.parse(VALID + "tun: {enable: true}\nexternal-controller: 0.0.0.0:9090\nproxy-providers: {remote: {url: 'http://127.0.0.1/x'}}\n", "test");
        assertEquals(1,parsed.nodes.size()); assertEquals(Boolean.FALSE,parsed.nodes.get(0).get("skip-cert-verify"));
        assertFalse(parsed.nodes.get(0).containsKey("tun"));
    }
    @Test public void rejectsAliasesAnchorsAndDuplicateKeys() throws Exception {
        reject("proxies: &nodes []\ncopy: *nodes\n");
        reject(VALID.replace("password: dummy-test-only","password: x\n    password: y"));
    }
    @Test public void rejectsPrivateNodesAndCertificateBypass() throws Exception {
        reject(VALID.replace("example.com","127.0.0.1")); reject(VALID.replace("example.com","192.168.1.1"));
        reject(VALID + "    skip-cert-verify: true\n");
    }
    @Test public void rejectsOversizedAndUnsupportedNodes() throws Exception {
        reject("x".repeat(SafeHttp.PROFILE_LIMIT + 1)); reject(VALID.replace("trojan","direct"));
        reject("proxies: !!java.net.URL ['https://example.com']");
    }
    @Test public void localNetworkPolicyCoversMappedAndReservedAddresses() throws Exception {
        for (String host : new String[]{"127.0.0.1","10.0.0.1","172.31.1.1","192.168.1.1","100.64.0.1","169.254.169.254","::1","fc00::1","::ffff:127.0.0.1","198.18.0.1","2001:db8::1"}) assertFalse(host,SafeHttp.isPublic(InetAddress.getByName(host)));
        assertTrue(SafeHttp.isPublic(InetAddress.getByName("8.8.8.8")));
    }
    @Test public void rejectsDangerousUrlsAndSanitizesFilenames() {
        for (String url : new String[]{"file:///sdcard/a","javascript:alert(1)","content://media/a","https://user:pass@example.com/"}) { try { SafeHttp.url(url,false); fail(url); } catch (IllegalArgumentException expected) {} }
        assertEquals("secret.txt",SafeHttp.filename("../../secret.txt"));
        assertEquals("some_name",SafeHttp.filename("some:name"));
    }
    @Test public void comparesSemanticVersions() { assertTrue(MainActivity.compareVersions("v1.2.3","1.2.2") > 0); assertTrue(MainActivity.compareVersions("1.2.3","1.2.3-rc.1") > 0); assertTrue(MainActivity.compareVersions("1.2.3-rc.10","1.2.3-rc.2") > 0); }
}
