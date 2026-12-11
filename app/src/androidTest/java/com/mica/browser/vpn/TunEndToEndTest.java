package com.mica.browser.vpn;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import android.test.InstrumentationTestRunner;

import com.mica.browser.dns.DnsVpnService;
import com.mica.browser.MainActivity;
import com.mica.browser.proxy.MihomoCore;
import com.mica.browser.proxy.ProxyEntry;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import hev.htproxy.TProxyService;

/**
 * Opt-in, disposable-emulator-only production data-plane harness. Instrumentation
 * shares the excluded Mica UID, so traffic MUST come from tools/tun-probe's separate
 * APK/UID. This test does not claim that its own sockets traverse the VPN.
 *
 * Start the host SOCKS fixture first (default 19080); manually grant system VPN
 * permission before instrumentation. Forward host tcp:19081 to device tcp:19081.
 * GET /state observes readiness/counters; /stopcore tests production fail-open;
 * /stop requests normal VPN stop; /finish completes and performs final cleanup.
 * Invoke only this class, not the entire instrumentation suite concurrently.
 *
 * No Prefs, saved nodes, bookmarks or credentials are changed. Production
 * MihomoCore.start DOES overwrite app files/core/config.yaml and may create core
 * runtime/cache files. Use a disposable emulator installation, never user data.
 */
@SuppressWarnings("deprecation")
public final class TunEndToEndTest extends InstrumentationTestCase {
    private static final int CONTROL_PORT = 19081;
    private static final long TOTAL_TIMEOUT_MS = 180000;
    private static final long STOP_TIMEOUT_MS = 10000;
    private Context context;
    private long deadline;
    private boolean ownsSession;
    private boolean vpnStartRequested;
    private boolean coreStopRequested;
    private boolean vpnStopRequested;
    private int startedGeneration;

    public void testProductionTunnelControlledByHost() throws Exception {
        context = getInstrumentation().getTargetContext();
        deadline = SystemClock.elapsedRealtime() + Math.max(TOTAL_TIMEOUT_MS,
                Math.min(3600000, Long.parseLong(((InstrumentationTestRunner) getInstrumentation())
                        .getArguments().getString("durationMs", "180000"))));
        assertNotSame("Do not block the main-thread core callback", Looper.getMainLooper(),
                Looper.myLooper());
        assertTrue("Only disposable Android emulators are allowed", isEmulator());
        Bundle arguments = ((InstrumentationTestRunner) getInstrumentation()).getArguments();
        assertEquals("Explicitly acknowledge disposable emulator data",
                "true", arguments.getString("disposableEmulator"));
        int socksPort = Integer.parseInt(arguments.getString("socksPort", "19080"));
        assertTrue("Invalid host fixture port", socksPort > 0 && socksPort <= 65535);
        // All refusal checks precede ownership: failure must not stop another session.
        assertFalse("Refusing an already-running Mihomo core", MihomoCore.isRunning());
        assertFalse("Refusing an active Java TUN", TunState.isActive());
        assertFalse("Refusing an existing VPN service", vpnServiceAlive());
        assertFalse("Refusing an existing native TUN", TProxyService.TProxyIsRunning());
        assertFalse("Refusing an existing ready native TUN", TProxyService.TProxyIsReady());
        assertTrue("Refusing an existing DNS VPN", DnsVpnService.isStopped());
        assertFalse("Refusing any already-visible system VPN", hasVpnNetwork());
        Intent consent = VpnService.prepare(context);
        if (consent != null) {
            getInstrumentation().runOnMainSync(() -> {
                Intent launch = new Intent(context, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                context.startActivity(launch);
                android.os.SystemClock.sleep(1500);
                context.startActivity(consent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            });
            long consentEnd = SystemClock.elapsedRealtime() + Math.min(45000, remaining());
            while (VpnService.prepare(context) != null && SystemClock.elapsedRealtime() < consentEnd) {
                SystemClock.sleep(100);
            }
        }
        assertNull("Grant system VPN permission using the Android confirmation dialog",
                VpnService.prepare(context));
        assertTrue("Full app with real bundled Mihomo required", MihomoCore.supported(context));

        // Bind before touching production resources, so a busy control port is harmless.
        try (ServerSocket control = new ServerSocket()) {
            control.setReuseAddress(false);
            control.bind(new InetSocketAddress("127.0.0.1",
                    Integer.parseInt(arguments.getString("controlPort", String.valueOf(CONTROL_PORT)))));
            control.setSoTimeout(500);
            ownsSession = true;
            try {
                startRealCore(socksPort);
                if ("true".equals(arguments.getString("dnsFirst"))) startDnsAndAwait();
                vpnStartRequested = true;
                TunVpnService.start(context);
                awaitRunning();
                boolean finished = false;
                while (!finished) {
                    assertTimeRemaining();
                    if (!coreStopRequested && !vpnStopRequested) assertHealthy();
                    try (Socket client = control.accept()) {
                        client.setSoTimeout((int) Math.max(1, Math.min(2000, remaining())));
                        String path = requestPath(client.getInputStream());
                        JSONObject result;
                        int status = 200;
                        if ("/state".equals(path)) {
                            result = state();
                        } else if ("/restart".equals(path)) {
                            assertHealthy();
                            TunVpnService.start(context);
                            awaitRunning();
                            result = state().put("duplicateStartObserved", true);
                        } else if ("/dnsblocked".equals(path)) {
                            assertHealthy();
                            startDns();
                            assertTrue("DNS must not instantiate while TUN owns VPN",
                                    DnsVpnService.isStopped());
                            assertHealthy();
                            result = state().put("dnsBlockedObserved", true);
                        } else if ("/dnscycle".equals(path)) {
                            TunVpnService.stop(context);
                            awaitStopped();
                            startDnsAndAwait();
                            TunVpnService.start(context);
                            awaitRunning();
                            assertTrue("DNS release barrier must finish before TUN runs",
                                    DnsVpnService.isStopped());
                            result = state().put("dnsCycleObserved", true);
                        } else if ("/cancelstart".equals(path)) {
                            TunVpnService.stop(context);
                            awaitStopped();
                            getInstrumentation().runOnMainSync(() -> {
                                TunVpnService.start(context);
                                TunVpnService.stop(context);
                            });
                            awaitStopped();
                            TunVpnService.start(context);
                            awaitRunning();
                            result = state().put("cancelAndRecoveryObserved", true);
                        } else if ("/soak".equals(path)) {
                            long until = SystemClock.elapsedRealtime() + 300000;
                            long[] before = TProxyService.TProxyGetStats();
                            int initialFds = new java.io.File("/proc/self/fd").list().length;
                            while (SystemClock.elapsedRealtime() < until) {
                                assertHealthy();
                                assertTrue("VPN routes disappeared during soak", hasVpnNetwork());
                                assertTimeRemaining();
                                SystemClock.sleep(1000);
                            }
                            long[] after = TProxyService.TProxyGetStats();
                            int finalFds = new java.io.File("/proc/self/fd").list().length;
                            assertTrue("Soak must include transmitted packets", after[0] > before[0]);
                            assertTrue("Soak must include received packets", after[2] > before[2]);
                            assertTrue("Unbounded descriptor growth", finalFds <= initialFds + 32);
                            result = state().put("soakMs", 300000)
                                    .put("initialFds", initialFds).put("finalFds", finalFds);
                        } else if ("/stress".equals(path)) {
                            for (int cycle = 0; cycle < 30; cycle++) {
                                TunVpnService.stop(context);
                                awaitStopped();
                                getInstrumentation().runOnMainSync(() -> {
                                    TunVpnService.start(context);
                                    TunVpnService.stop(context);
                                    TunVpnService.start(context);
                                });
                                awaitRunning();
                                assertTrue("DNS must stay released", DnsVpnService.isStopped());
                            }
                            result = state().put("stressCycles", 30);
                        } else if ("/recover".equals(path)) {
                            assertTrue("Recovery requires live core", MihomoCore.isRunning());
                            coreStopRequested = false;
                            vpnStopRequested = false;
                            TunVpnService.start(context);
                            awaitRunning();
                            result = state().put("recoveryObserved", true);
                        } else if ("/nativeexit".equals(path)) {
                            assertHealthy();
                            vpnStopRequested = true;
                            assertTrue("Native fault injection must join worker",
                                    TProxyService.TProxyStopService());
                            awaitStopped();
                            assertEquals(TunState.Status.FAILED, TunState.status);
                            result = state().put("nativeExitFailOpenObserved", true);
                        } else if ("/stopcore".equals(path)) {
                            assertHealthy();
                            assertFalse("Stopcore must precede an explicit VPN stop", vpnStopRequested);
                            coreStopRequested = true;
                            MihomoCore.stop();
                            awaitStopped();
                            assertFalse("Production core stop must clear running", MihomoCore.isRunning());
                            result = state().put("failOpenObserved", true);
                        } else if ("/stop".equals(path)) {
                            vpnStopRequested = true;
                            TunVpnService.stop(context);
                            awaitStopped();
                            result = state();
                        } else if ("/finish".equals(path)) {
                            finished = true;
                            result = state().put("finishing", true);
                        } else {
                            status = 404;
                            result = new JSONObject().put("error", "Unknown GET endpoint");
                        }
                        respond(client.getOutputStream(), status, result);
                    } catch (SocketTimeoutException timeout) {
                        // A silent/abandoned host connection cannot exceed the total deadline.
                        assertTimeRemaining();
                    }
                }
            } catch (Throwable failure) {
                android.util.Log.e("TunBoundary", "Primary harness failure", failure);
                throw failure;
            } finally {
                if (ownsSession) {
                    // Stop production service first; wait for native join/route release,
                    // then stop the production process even if teardown assertions fail.
                    try {
                        TunVpnService.stop(context);
                        DnsVpnService.stop(context);
                        awaitStopped();
                    } finally {
                        DnsVpnService.stop(context);
                        MihomoCore.stop();
                    }
                    assertFalse("Core must be stopped after cleanup", MihomoCore.isRunning());
                }
            }
        }
    }

    private void startDns() {
        // Reserved documentation address: no real external DNS service is contacted.
        DnsVpnService.start(context, "tun-boundary-fixture", "udp", "192.0.2.53",
                "", "TUN boundary DNS fixture");
    }

    private void startDnsAndAwait() {
        startDns();
        long end = Math.min(deadline, SystemClock.elapsedRealtime() + STOP_TIMEOUT_MS);
        while (SystemClock.elapsedRealtime() < end) {
            if (!DnsVpnService.isStopped()
                    && com.mica.browser.dns.DnsState.running && hasVpnNetwork()) return;
            SystemClock.sleep(25);
        }
        fail("DNS VPN did not establish: " + com.mica.browser.dns.DnsState.lastError);
    }

    private void startRealCore(int socksPort) throws Exception {
        ProxyEntry entry = new ProxyEntry();
        entry.name = "TUN emulator controlled fixture";
        entry.type = "socks5";
        entry.server = "10.0.2.2";
        entry.port = socksPort;
        entry.raw.put("udp", "true");
        CountDownLatch callback = new CountDownLatch(1);
        AtomicBoolean succeeded = new AtomicBoolean();
        AtomicBoolean onMain = new AtomicBoolean();
        AtomicReference<String> message = new AtomicReference<>("");
        // Production posts the callback to main; only the instrumentation thread waits.
        getInstrumentation().runOnMainSync(() -> MihomoCore.start(context, entry,
                Collections.singletonList(entry), (ok, detail) -> {
                    succeeded.set(ok);
                    message.set(detail);
                    onMain.set(Looper.myLooper() == Looper.getMainLooper());
                    callback.countDown();
                }));
        assertTrue("Production core callback timed out", callback.await(
                Math.min(20000, remaining()), TimeUnit.MILLISECONDS));
        assertTrue("Core callback must arrive on main thread", onMain.get());
        assertTrue("Real Mihomo failed: " + message.get() + "\n" + MihomoCore.log(), succeeded.get());
        assertTrue(MihomoCore.isRunning());
        assertTrue("No fabricated core port", MihomoCore.port() > 0);
        startedGeneration = MihomoCore.sessionGeneration();
    }

    private void awaitRunning() {
        long end = Math.min(deadline, SystemClock.elapsedRealtime() + 15000);
        while (SystemClock.elapsedRealtime() < end) {
            if (TunState.status == TunState.Status.FAILED) {
                fail("Production TUN failed: " + TunState.lastError);
            }
            if (TunState.status == TunState.Status.RUNNING && TProxyService.TProxyIsReady()) {
                assertHealthy();
                return;
            }
            SystemClock.sleep(25);
        }
        fail("Production TUN did not reach RUNNING/native-ready: " + TunState.status
                + ": " + TunState.lastError);
    }

    private void assertHealthy() {
        assertEquals("Core must not silently restart during measurement", startedGeneration,
                MihomoCore.sessionGeneration());
        assertTrue("Real core exited", MihomoCore.isRunning());
        assertEquals(TunState.Status.RUNNING, TunState.status);
        assertTrue(TunState.running);
        assertEquals(MihomoCore.port(), TunState.socksPort);
        assertTrue(TProxyService.TProxyIsRunning());
        assertTrue(TProxyService.TProxyIsReady());
    }

    private void awaitStopped() {
        // Cleanup gets its own bounded allowance even if the host missed its deadline.
        long end = SystemClock.elapsedRealtime() + STOP_TIMEOUT_MS;
        while (SystemClock.elapsedRealtime() < end) {
            if (!TunState.isActive() && !TProxyService.TProxyIsRunning()
                    && !TProxyService.TProxyIsReady() && !hasVpnNetwork()
                    && !vpnServiceAlive()) return;
            SystemClock.sleep(25);
        }
        fail("VPN/native/routes failed to stop: " + TunState.status + ": " + TunState.lastError);
    }

    private JSONObject state() throws Exception {
        long[] stats = TProxyService.TProxyGetStats();
        assertNotNull(stats);
        assertEquals("txPackets, txBytes, rxPackets, rxBytes", 4, stats.length);
        JSONArray counters = new JSONArray();
        for (long value : stats) {
            assertTrue("Native counters must not be negative", value >= 0);
            counters.put(value);
        }
        return new JSONObject().put("state", TunState.status.name())
                .put("running", TunState.running).put("error", TunState.lastError)
                .put("nativeReady", TProxyService.TProxyIsReady())
                .put("nativeRunning", TProxyService.TProxyIsRunning())
                .put("stats", counters).put("txPackets", stats[0]).put("txBytes", stats[1])
                .put("rxPackets", stats[2]).put("rxBytes", stats[3])
                .put("coreRunning", MihomoCore.isRunning()).put("corePort", MihomoCore.port())
                .put("coreGeneration", MihomoCore.sessionGeneration())
                .put("startedCoreGeneration", startedGeneration)
                .put("vpnVisible", hasVpnNetwork()).put("vpnStartRequested", vpnStartRequested)
                .put("remainingMs", Math.max(0, remaining()));
    }

    private boolean vpnServiceAlive() {
        // Android O+ still permits getRunningServices for the caller's own services.
        ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        for (ActivityManager.RunningServiceInfo service : manager.getRunningServices(Integer.MAX_VALUE)) {
            if (TunVpnService.class.getName().equals(service.service.getClassName())) return true;
        }
        return false;
    }

    private boolean hasVpnNetwork() {
        ConnectivityManager manager = (ConnectivityManager)
                context.getSystemService(Context.CONNECTIVITY_SERVICE);
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
        }
        return false;
    }

    private long remaining() { return deadline - SystemClock.elapsedRealtime(); }

    private void assertTimeRemaining() {
        assertTrue("Host must finish this disposable-emulator run within 180 seconds", remaining() > 0);
    }

    private static boolean isEmulator() {
        String fingerprint = Build.FINGERPRINT.toLowerCase(Locale.ROOT);
        String hardware = Build.HARDWARE.toLowerCase(Locale.ROOT);
        String model = Build.MODEL.toLowerCase(Locale.ROOT);
        return fingerprint.contains("generic") || fingerprint.contains("emulator")
                || hardware.contains("ranchu") || hardware.contains("goldfish")
                || model.contains("sdk_gphone") || model.contains("android sdk built for");
    }

    private String requestPath(InputStream input) throws Exception {
        ByteArrayOutputStream headers = new ByteArrayOutputStream();
        int lineBytes = 0;
        for (int count = 0; count < 8192; count++) {
            assertTimeRemaining();
            int value = input.read();
            if (value < 0) throw new java.io.EOFException("Incomplete HTTP headers");
            headers.write(value);
            if (value == '\n') {
                if (lineBytes == 0) {
                    String first = new String(headers.toByteArray(), StandardCharsets.US_ASCII)
                            .split("\n", 2)[0].trim();
                    String[] parts = first.split(" ");
                    if (parts.length != 3 || !"GET".equals(parts[0])) return "";
                    return parts[1];
                }
                lineBytes = 0;
            } else if (value != '\r') {
                lineBytes++;
            }
        }
        throw new java.io.IOException("HTTP headers exceed 8192 bytes");
    }

    private static void respond(OutputStream output, int status, JSONObject body) throws Exception {
        byte[] bytes = (body.toString() + "\n").getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + status + (status == 200 ? " OK" : " Not Found")
                + "\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: "
                + bytes.length + "\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n";
        output.write(headers.getBytes(StandardCharsets.US_ASCII));
        output.write(bytes);
        output.flush();
    }
}
