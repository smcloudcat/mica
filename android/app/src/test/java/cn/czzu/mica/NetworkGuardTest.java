package cn.czzu.mica;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.Dns;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class NetworkGuardTest {
    @Rule public final TemporaryFolder files = new TemporaryFolder();
    private final String id = UUID.randomUUID().toString();

    @Test public void armsBeforeConnectingAndOnlyExplicitReleaseSurvivesRestart() throws Exception {
        NetworkGuard guard = new NetworkGuard(files.getRoot(), Map.of());
        assertTrue(guard.killSwitch() && guard.dnsProtection());
        assertFalse(guard.blocked() || guard.armed());
        guard.begin(id);
        assertTrue(guard.armed() && guard.blocked());
        assertEquals(id, SafeHttp.text(Files.readAllBytes(new File(files.getRoot(), "proxy-lock").toPath())));
        assertThrows(IllegalStateException.class, () -> guard.configure(false, true));
        guard.connected();
        assertFalse(guard.blocked());
        assertThrows(IllegalStateException.class, () -> guard.configure(true, false));
        NetworkGuard restored = new NetworkGuard(files.getRoot(), Map.of("proxyKillSwitch", false));
        assertEquals(id, restored.profileId());
        assertTrue(restored.killSwitch() && restored.blocked());
        restored.releasing();
        assertTrue(new NetworkGuard(files.getRoot(), Map.of()).blocked());
        restored.release();
        assertFalse(restored.armed());
        assertNull(restored.profileId());
        assertEquals(NetworkGuard.Mode.SYSTEM, new NetworkGuard(files.getRoot(), Map.of()).mode());
    }

    @Test public void damagedMarkerStillBlocksAndWriteFailureCannotStartProxy() throws Exception {
        File marker = files.newFile("proxy-lock");
        for (String value : List.of("", "truncated", id + id)) {
            Files.write(marker.toPath(), value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            NetworkGuard guard = new NetworkGuard(files.getRoot(), Map.of());
            assertTrue(guard.blocked());
            assertNull(guard.profileId());
        }
        NetworkGuard guard = new NetworkGuard(files.newFile("not-a-directory"), Map.of());
        assertThrows(IOException.class, () -> guard.begin(id));
        assertTrue(guard.blocked());
    }

    @Test public void optOutDoesNotLeaveAMarkerButStillPausesWhileSwitching() throws Exception {
        NetworkGuard guard = new NetworkGuard(files.getRoot(), Map.of());
        guard.configure(false, false);
        guard.begin(id);
        assertTrue(guard.blocked());
        assertFalse(guard.armed() || guard.dnsProtection());
        assertFalse(new NetworkGuard(files.getRoot(), Map.of()).blocked());
    }

    @Test public void strictPolicyDropsCleartextWithoutChangingDirectPreferences() {
        String plain = "1.1.1.1,tcp://8.8.8.8";
        List<String> defaults = SafeHttp.proxyDns(plain, true);
        assertEquals(2, defaults.size());
        assertTrue(defaults.stream().allMatch(s -> s.matches("https://[0-9.]+/dns-query")));
        assertEquals(List.of("https://resolver.example/dns-query"), SafeHttp.proxyDns(plain + ",https://resolver.example", true));
        assertEquals(List.of("1.1.1.1", "tcp://8.8.8.8:53"), SafeHttp.proxyDns(plain, false));
    }

    @Test public void cancelProtectsTheNextStartupEvenWhenAutomaticLossProtectionWasDisabled() throws Exception {
        NetworkGuard guard = new NetworkGuard(files.getRoot(),Map.of("proxyKillSwitch",false));
        guard.begin(id); assertFalse(guard.armed());
        guard.cancelAndProtect(); assertTrue(guard.armed() && guard.blocked());
        NetworkGuard next = new NetworkGuard(files.getRoot(),Map.of("proxyKillSwitch",false));
        assertTrue(next.blocked()); assertEquals(id,next.profileId());
        guard.release(); assertFalse(guard.armed());
    }

    @Test public void cancellationWithoutAStartedProfileAndFailedMarkerWritesStillBlock() throws Exception {
        NetworkGuard guard = new NetworkGuard(files.getRoot(),Map.of());
        guard.cancelAndProtect(); assertTrue(new NetworkGuard(files.getRoot(),Map.of()).blocked());
        NetworkGuard failed = new NetworkGuard(files.newFile("cancel-not-directory"),Map.of());
        assertThrows(IOException.class,failed::cancelAndProtect); assertTrue(failed.blocked());
    }

    @Test public void encryptedResolverRejectsMixedAnswersAndNeverResolvesLiterals() throws Exception {
        InetAddress ip = InetAddress.getByName("1.1.1.1");
        Dns mixed = host -> List.of(ip, InetAddress.getLoopbackAddress());
        assertThrows(UnknownHostException.class, () -> SafeHttp.lookupPublic("example.com", mixed));
        Dns unexpected = host -> { throw new AssertionError("unexpected DNS"); };
        assertEquals(List.of(ip), SafeHttp.lookupPublic("1.1.1.1", unexpected));
        for (String host : List.of("::1", "999.0.0.8", "10.0.0.1", "localhost", "device.local", "host:abc"))
            assertThrows(UnknownHostException.class, () -> SafeHttp.lookupPublic(host, unexpected));
    }

    @Test public void encryptedTimeoutOnlyRetriesTheEncryptedResolvers() {
        AtomicInteger calls = new AtomicInteger();
        Dns unavailable = host -> { calls.incrementAndGet(); throw new UnknownHostException("timeout"); };
        Dns resolver = SafeHttp.encryptedFallback(List.of(unavailable, unavailable));
        UnknownHostException error = assertThrows(UnknownHostException.class, () -> resolver.lookup("example.com"));
        assertTrue(SafeHttp.error(error).contains("未回退"));
        assertEquals(2, calls.get());
    }

    @Test public void blockedRequestsAndPreviousRoutesCannotResolveOrFetch() {
        Dns stale = SafeHttp.downloadDns();
        Proxy proxy = new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", 5555));
        try {
            SafeHttp.outgoingProxy(proxy, true);
            assertTrue(SafeHttp.routeMatches(proxy, true));
            assertFalse(SafeHttp.routeMatches(proxy, false));
            assertThrows(UnknownHostException.class, () -> stale.lookup("1.1.1.1"));
            Dns previous = SafeHttp.downloadDns();
            SafeHttp.blockNetwork();
            assertTrue(SafeHttp.routeMatches(null, false));
            assertThrows(UnknownHostException.class, () -> previous.lookup("example.com"));
            assertThrows(IllegalStateException.class, SafeHttp::requireNetwork);
            assertThrows(IllegalStateException.class, SafeHttp::downloadDns);
            assertThrows(IOException.class, () -> SafeHttp.publicHost(SafeHttp.url("https://example.com", true)));
            assertThrows(IOException.class, () -> SafeHttp.fetchPublic("https://example.com", 16, "text/plain"));
        } finally { SafeHttp.outgoingProxy(Proxy.NO_PROXY); }
    }
}
