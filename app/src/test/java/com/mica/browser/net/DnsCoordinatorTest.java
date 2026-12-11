package com.mica.browser.net;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;

import com.mica.browser.vpn.TunState;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class DnsCoordinatorTest {
    private final RecordingHost host = new RecordingHost();
    private final TestActivity activity = new TestActivity();
    private final DnsCoordinator coordinator = new DnsCoordinator(activity, host);
    private TunState.Status previousStatus;
    private boolean previousDnsRunning;

    @Before public void setUp() {
        previousStatus = TunState.status;
        previousDnsRunning = com.mica.browser.dns.DnsState.running;
        TunState.status = TunState.Status.STOPPED;
    }

    @After public void tearDown() {
        TunState.status = previousStatus;
        com.mica.browser.dns.DnsState.running = previousDnsRunning;
    }

    @Test public void directStartRuntimeExceptionIsReported() throws Exception {
        activity.startError = new IllegalStateException("foreground start denied");
        coordinator.start("test", "udp", "1.1.1.1", "", "test");
        assertEquals(1, activity.starts);
        assertNull(pending());
        assertEquals(1, host.messages.size());
    }

    @Test public void directStartLinkageErrorIsReported() throws Exception {
        activity.startError = new UnsatisfiedLinkError("service unavailable");
        coordinator.start("test", "udp", "1.1.1.1", "", "test");
        assertEquals(1, activity.starts);
        assertNull(pending());
        assertEquals(1, host.messages.size());
    }

    @Test public void stopCancelsPendingConsent() throws Exception {
        AtomicInteger starts = new AtomicInteger();
        setPending(starts::incrementAndGet);
        coordinator.stop();
        assertEquals(1, activity.stops);
        assertNull(pending());
        assertTrue(coordinator.onActivityResult(DnsCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertEquals(0, starts.get());
        assertEquals(1, host.messages.size());
    }

    @Test public void destroyCancelsPendingConsentWithoutStoppingService() throws Exception {
        AtomicInteger starts = new AtomicInteger();
        setPending(starts::incrementAndGet);
        coordinator.destroy();
        assertTrue(coordinator.onActivityResult(DnsCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertEquals(0, starts.get());
        assertEquals(0, activity.stops);
        assertTrue(host.messages.isEmpty());
    }

    @Test public void consentIsConsumedBeforeStartAndDuplicateIsIgnored() throws Exception {
        AtomicInteger starts = new AtomicInteger();
        setPending(() -> {
            starts.incrementAndGet();
            assertTrue(coordinator.onActivityResult(DnsCoordinator.REQ_VPN, Activity.RESULT_OK));
        });
        assertTrue(coordinator.onActivityResult(DnsCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertTrue(coordinator.onActivityResult(DnsCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertEquals(1, starts.get());
        assertNull(pending());
        assertEquals(1, host.messages.size());
    }

    @Test public void foregroundStartRuntimeExceptionIsReportedAndConsumed() throws Exception {
        setPending(() -> { throw new IllegalStateException("foreground start denied"); });
        assertTrue(coordinator.onActivityResult(DnsCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertNull(pending());
        assertEquals(1, host.messages.size());
        coordinator.onActivityResult(DnsCoordinator.REQ_VPN, Activity.RESULT_OK);
        assertEquals(1, host.messages.size());
    }

    @Test public void foregroundStartLinkageErrorIsReportedAndConsumed() throws Exception {
        setPending(() -> { throw new UnsatisfiedLinkError("service unavailable"); });
        assertTrue(coordinator.onActivityResult(DnsCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertNull(pending());
        assertEquals(1, host.messages.size());
    }

    @Test public void rejectedConsentDoesNotStart() throws Exception {
        AtomicInteger starts = new AtomicInteger();
        setPending(starts::incrementAndGet);
        assertTrue(coordinator.onActivityResult(DnsCoordinator.REQ_VPN, Activity.RESULT_CANCELED));
        assertEquals(0, starts.get());
        assertNull(pending());
        assertEquals(1, host.messages.size());
    }

    @Test public void unrelatedResultLeavesConsentPending() throws Exception {
        Runnable action = () -> {};
        setPending(action);
        assertFalse(coordinator.onActivityResult(-1, Activity.RESULT_OK));
        assertSame(action, pending());
        assertTrue(host.messages.isEmpty());
    }

    private void setPending(Runnable action) throws Exception {
        Field field = DnsCoordinator.class.getDeclaredField("pendingAction");
        field.setAccessible(true);
        field.set(coordinator, action);
    }

    private Runnable pending() throws Exception {
        Field field = DnsCoordinator.class.getDeclaredField("pendingAction");
        field.setAccessible(true);
        return (Runnable) field.get(coordinator);
    }

    private static final class TestActivity extends Activity {
        int starts;
        int stops;
        Throwable startError;
        @Override public ComponentName startForegroundService(Intent service) {
            starts++;
            if (startError instanceof RuntimeException) throw (RuntimeException) startError;
            if (startError instanceof LinkageError) throw (LinkageError) startError;
            return null;
        }
        @Override public boolean stopService(Intent service) {
            stops++;
            return false;
        }
    }

    private static final class RecordingHost implements DnsCoordinator.Host {
        final List<String> messages = new ArrayList<>();
        @Override public void toast(String message) { messages.add(message); }
        @Override public void onDnsStateChanged() {}
    }
}
