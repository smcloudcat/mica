package com.mica.browser.vpn;

import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.Os;
import android.system.StructStat;
import android.test.InstrumentationTestCase;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

import hev.htproxy.TProxyService;

/**
 * Offline native lifecycle tests. Never calls VpnService.prepare/Builder.establish and
 * never changes routes. Run only with the app's TUN stopped: the native engine is a
 * process singleton. A pipe read end substitutes for TUN; its writer is kept alive
 * and no packets are injected, so no SOCKS/network connection is attempted.
 *
 * These tests do NOT prove the data plane: instrumentation runs as the excluded
 * target UID. Use a separately installed, independently-UIDed probe APK for that.
 */
@SuppressWarnings("deprecation")
public final class TunNativeDeviceTest extends InstrumentationTestCase {
    private static final long READY_TIMEOUT_MS = 5000;
    private boolean ownsEngine;
    private File config;
    private ParcelFileDescriptor[] pipe;
    private StructStat originalReadEnd;

    @Override protected void setUp() throws Exception {
        super.setUp();
        assertFalse("Refusing to disturb an already-running native TUN",
                TProxyService.TProxyIsRunning());
        ownsEngine = true;
        assertTrue(TProxyService.TProxyStopService());
        assertFalse(TProxyService.TProxyIsReady());
        pipe = ParcelFileDescriptor.createPipe();
        originalReadEnd = Os.fstat(pipe[0].getFileDescriptor());
        config = File.createTempFile("tun-native-test-", ".yaml",
                getInstrumentation().getTargetContext().getCacheDir());
    }

    @Override protected void tearDown() throws Exception {
        boolean stopped = !ownsEngine;
        try {
            if (ownsEngine) {
                // Join native before closing descriptors; closing a live read end
                // can race fd reuse in the worker. Java retains ownership of originals.
                stopped = TProxyService.TProxyStopService();
                assertTrue(stopped);
                assertFalse(TProxyService.TProxyIsRunning());
                assertFalse(TProxyService.TProxyIsReady());
            }
        } finally {
            try {
                if (pipe != null && stopped) {
                    try { pipe[0].close(); } finally { pipe[1].close(); }
                }
            } finally {
                if (stopped && config != null && config.exists()) {
                    assertTrue("Delete only this test's temporary config", config.delete());
                }
                super.tearDown();
            }
        }
    }

    public void testRejectedForegroundStartReleasesReservation() throws Exception {
        android.test.mock.MockContext rejecting = new android.test.mock.MockContext() {
            @Override public String getPackageName() { return "com.mica.browser"; }
            @Override public android.content.ComponentName startForegroundService(
                    android.content.Intent intent) {
                throw new IllegalStateException("fixture foreground start rejected");
            }
            @Override public boolean stopService(android.content.Intent intent) { return false; }
        };
        try {
            TunVpnService.start(rejecting);
            fail("Expected foreground start rejection");
        } catch (IllegalStateException expected) {
            assertEquals("fixture foreground start rejected", expected.getMessage());
        }
        assertEquals(TunState.Status.FAILED, TunState.status);
        assertFalse("Rejected start must permit TUN retry and DNS", TunVpnService.isActive());
        TunVpnService.stop(rejecting);
        awaitIdleState();
    }

    public void testStoppingAbsentServiceReleasesTransition() throws Exception {
        android.test.mock.MockContext absent = new android.test.mock.MockContext() {
            @Override public String getPackageName() { return "com.mica.browser"; }
            @Override public boolean stopService(android.content.Intent intent) { return false; }
        };
        TunVpnService.stop(absent);
        awaitIdleState();
        TunVpnService.stop(absent);
        awaitIdleState();
    }

    private void awaitIdleState() {
        long deadline = SystemClock.elapsedRealtime() + READY_TIMEOUT_MS;
        while (TunState.status != TunState.Status.STOPPED
                && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(10);
        assertEquals(TunState.Status.STOPPED, TunState.status);
        assertFalse(TunVpnService.isActive());
        assertFalse(TProxyService.TProxyIsRunning());
    }

    public void testStaleStopCannotCancelNewerStart() throws Exception {
        android.test.mock.MockContext pending = new android.test.mock.MockContext() {
            @Override public String getPackageName() { return "com.mica.browser"; }
            @Override public android.content.ComponentName startForegroundService(
                    android.content.Intent intent) {
                return new android.content.ComponentName("com.mica.browser", "PendingVpn");
            }
            @Override public android.content.ComponentName startService(
                    android.content.Intent intent) {
                return new android.content.ComponentName("com.mica.browser", "PendingVpn");
            }
        };
        java.lang.reflect.Field field = TunVpnService.class.getDeclaredField("EPOCH");
        field.setAccessible(true);
        java.util.concurrent.atomic.AtomicLong epoch =
                (java.util.concurrent.atomic.AtomicLong) field.get(null);
        try {
            for (int cycle = 0; cycle < 100; cycle++) {
                TunVpnService.start(pending);
                long stale = epoch.get();
                TunVpnService.stop(pending);
                TunVpnService.start(pending);
                long current = epoch.get();
                new TunVpnService().onStartCommand(new android.content.Intent()
                        .setAction(TunVpnService.ACTION_STOP)
                        .putExtra("requestEpoch", stale), 0, cycle + 1);
                assertEquals("Delayed STOP must not invalidate a newer START", current, epoch.get());
                assertTrue("New reservation must survive old cleanup", TunVpnService.isActive());
            }
        } finally {
            TunVpnService.stop(pending);
            awaitIdleState();
        }
    }

    public void testNativeIdleStopAndStatsContract() throws Exception {
        assertTrue(TProxyService.TProxyStopService());
        assertTrue(TProxyService.TProxyStopService());
        assertFalse(TProxyService.TProxyIsRunning());
        assertFalse(TProxyService.TProxyIsReady());
        assertStatsShape(TProxyService.TProxyGetStats());
        assertPipeStillOwnedByJava();
    }

    public void testInvalidConfigNeverBecomesReadyAndCanRestart() throws Exception {
        writeConfig("tunnel: [unterminated\n");
        // Start acknowledges thread creation, not successful configuration parsing.
        TProxyService.TProxyStartService(config.getAbsolutePath(), pipe[0].getFd());
        long deadline = SystemClock.elapsedRealtime() + READY_TIMEOUT_MS;
        do {
            assertFalse("Invalid YAML must never advertise native readiness",
                    TProxyService.TProxyIsReady());
            if (!TProxyService.TProxyIsRunning()) break;
            SystemClock.sleep(10);
        } while (SystemClock.elapsedRealtime() < deadline);
        assertFalse("Invalid config worker must exit", TProxyService.TProxyIsRunning());
        assertTrue(TProxyService.TProxyStopService());
        assertFalse(TProxyService.TProxyIsReady());
        assertPipeStillOwnedByJava();
        startAndStopValidPipe();
    }

    public void testValidPipeLifecycleRejectsDuplicateStartAndRestarts() throws Exception {
        for (int cycle = 0; cycle < 3; cycle++) startAndStopValidPipe();
    }

    public void testStopDuringInitializationIsSafeAndCanRestart() throws Exception {
        writeConfig(new TunConfig(32999).yaml());
        for (int cycle = 0; cycle < 3; cycle++) {
            assertTrue(TProxyService.TProxyStartService(config.getAbsolutePath(), pipe[0].getFd()));
            // Deliberately do not wait for readiness: stop must handle startup races.
            assertTrue(TProxyService.TProxyStopService());
            assertFalse(TProxyService.TProxyIsRunning());
            assertFalse(TProxyService.TProxyIsReady());
            assertPipeStillOwnedByJava();
        }
        startAndStopValidPipe();
    }

    private void startAndStopValidPipe() throws Exception {
        writeConfig(new TunConfig(32999).yaml());
        assertTrue("Native thread must start",
                TProxyService.TProxyStartService(config.getAbsolutePath(), pipe[0].getFd()));
        long deadline = SystemClock.elapsedRealtime() + READY_TIMEOUT_MS;
        while (!TProxyService.TProxyIsReady()
                && TProxyService.TProxyIsRunning()
                && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(10);
        }
        assertTrue("Ready only after native configuration/task initialization",
                TProxyService.TProxyIsReady());
        assertTrue(TProxyService.TProxyIsRunning());
        assertFalse("Duplicate worker must be rejected",
                TProxyService.TProxyStartService(config.getAbsolutePath(), pipe[0].getFd()));
        long[] stats = TProxyService.TProxyGetStats();
        assertStatsShape(stats);
        for (long value : stats) assertEquals("Pipe has received no packets", 0L, value);
        assertTrue(TProxyService.TProxyStopService());
        assertFalse(TProxyService.TProxyIsReady());
        assertFalse(TProxyService.TProxyIsRunning());
        assertTrue("Stop must be idempotent", TProxyService.TProxyStopService());
        assertPipeStillOwnedByJava();
    }

    private void assertPipeStillOwnedByJava() throws Exception {
        // fstat checks the actual descriptor, unlike FileDescriptor.valid() which
        // merely checks the Java integer. No blocking read or write is performed.
        StructStat current = Os.fstat(pipe[0].getFileDescriptor());
        assertEquals("Read fd must still refer to the original pipe",
                originalReadEnd.st_dev, current.st_dev);
        assertEquals("Closed/reused fd must not pass the ownership check",
                originalReadEnd.st_ino, current.st_ino);
        Os.fstat(pipe[1].getFileDescriptor());
    }

    private void writeConfig(String yaml) throws Exception {
        try (FileOutputStream output = new FileOutputStream(config)) {
            output.write(yaml.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void assertStatsShape(long[] stats) {
        assertNotNull(stats);
        assertEquals("tx packets, tx bytes, rx packets, rx bytes", 4, stats.length);
        for (long value : stats) assertTrue("Counters must not be negative", value >= 0);
    }
}
