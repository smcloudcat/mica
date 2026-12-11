package com.mica.browser.net;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;

import com.mica.browser.vpn.TunState;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/** Consent bookkeeping tests using the same default-value Android stubs as DnsCoordinatorTest. */
public class TunCoordinatorTest {
    private final RecordingHost host = new RecordingHost();
    private final TestActivity activity = new TestActivity();
    private final TunCoordinator coordinator = new TunCoordinator(activity, host);
    private TunState.Status previousStatus;

    @Before public void setUp() {
        previousStatus = TunState.status;
        TunState.status = TunState.Status.STOPPED;
    }

    @After public void tearDown() {
        TunState.status = previousStatus;
    }

    @Test public void stopCancelsPendingEvenWhenContextLookupFails() throws Exception {
        setPending();
        activity.contextError = new IllegalStateException("context unavailable");
        coordinator.stop();
        assertFalse(coordinator.isPermissionPending());
        assertEquals(1, activity.contextRequests);
        assertEquals(1, host.messages.size());
        assertTrue(coordinator.onActivityResult(TunCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertEquals(1, host.messages.size());
        assertNoLaunch();
    }

    @Test public void stopCancelsPendingEvenWhenContextLookupHasLinkageError() throws Exception {
        setPending();
        activity.contextError = new NoClassDefFoundError("context unavailable");
        coordinator.stop();
        assertFalse(coordinator.isPermissionPending());
        assertEquals(1, activity.contextRequests);
        assertEquals(1, host.messages.size());
        assertTrue(coordinator.onActivityResult(TunCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertEquals(1, host.messages.size());
        assertNoLaunch();
    }

    @Test public void destroyCancelsPendingWithoutStoppingService() throws Exception {
        setPending();
        coordinator.destroy();
        assertFalse(coordinator.isPermissionPending());
        assertTrue(coordinator.onActivityResult(TunCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertEquals(0, activity.contextRequests);
        assertEquals(0, activity.stops);
        assertTrue(host.messages.isEmpty());
        assertNoLaunch();
    }

    @Test public void repeatedDestroyIsHarmless() throws Exception {
        setPending();
        coordinator.destroy();
        coordinator.destroy();
        assertFalse(coordinator.isPermissionPending());
        assertEquals(0, activity.contextRequests);
        assertTrue(host.messages.isEmpty());
        assertNoLaunch();
    }

    @Test public void staleSuccessfulConsentIsIgnored() {
        assertTrue(coordinator.onActivityResult(TunCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertFalse(coordinator.isPermissionPending());
        assertTrue(host.messages.isEmpty());
        assertNoLaunch();
    }

    @Test public void staleRejectedConsentIsIgnored() {
        assertTrue(coordinator.onActivityResult(TunCoordinator.REQ_VPN, Activity.RESULT_CANCELED));
        assertFalse(coordinator.isPermissionPending());
        assertTrue(host.messages.isEmpty());
        assertNoLaunch();
    }

    @Test public void successfulConsentIsConsumedBeforeUnavailableCoreIsReported() throws Exception {
        setPending();
        host.onToast = () -> {
            assertFalse(coordinator.isPermissionPending());
            assertTrue(coordinator.onActivityResult(TunCoordinator.REQ_VPN, Activity.RESULT_OK));
        };
        assertTrue(coordinator.onActivityResult(TunCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertEquals(1, host.messages.size());
        assertFalse(coordinator.isPermissionPending());
        assertNoLaunch();
    }

    @Test public void duplicateSuccessfulConsentDoesNotRetryStart() throws Exception {
        setPending();
        assertTrue(coordinator.onActivityResult(TunCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertEquals(1, host.messages.size());
        assertTrue(coordinator.onActivityResult(TunCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertEquals(1, host.messages.size());
        assertFalse(coordinator.isPermissionPending());
        assertNoLaunch();
    }

    @Test public void rejectedConsentIsConsumedAndDoesNotStart() throws Exception {
        setPending();
        assertTrue(coordinator.onActivityResult(TunCoordinator.REQ_VPN, Activity.RESULT_CANCELED));
        assertFalse(coordinator.isPermissionPending());
        assertEquals(1, host.messages.size());
        assertTrue(coordinator.onActivityResult(TunCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertEquals(1, host.messages.size());
        assertNoLaunch();
    }

    @Test public void unrelatedResultLeavesConsentPending() throws Exception {
        setPending();
        assertFalse(coordinator.onActivityResult(TunCoordinator.REQ_VPN + 1, Activity.RESULT_OK));
        assertTrue(coordinator.isPermissionPending());
        assertTrue(host.messages.isEmpty());
        assertNoLaunch();
    }

    @Test public void finishingActivityCannotStart() {
        activity.finishing = true;
        coordinator.start();
        assertFalse(coordinator.isPermissionPending());
        assertTrue(host.messages.isEmpty());
        assertNoLaunch();
    }

    @Test public void destroyedActivityCannotStart() {
        activity.destroyed = true;
        coordinator.start();
        assertFalse(coordinator.isPermissionPending());
        assertTrue(host.messages.isEmpty());
        assertNoLaunch();
    }

    @Test public void finishingActivityConsumesConsentWithoutStarting() throws Exception {
        setPending();
        activity.finishing = true;
        assertTrue(coordinator.onActivityResult(TunCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertFalse(coordinator.isPermissionPending());
        assertTrue(host.messages.isEmpty());
        assertNoLaunch();
    }

    @Test public void destroyedActivityConsumesConsentWithoutStarting() throws Exception {
        setPending();
        activity.destroyed = true;
        assertTrue(coordinator.onActivityResult(TunCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertFalse(coordinator.isPermissionPending());
        assertTrue(host.messages.isEmpty());
        assertNoLaunch();
    }

    @Test public void repeatedStartWhileConsentPendingDoesNotLaunchAnotherPrompt() throws Exception {
        setPending();
        coordinator.start();
        coordinator.start();
        assertTrue(coordinator.isPermissionPending());
        assertTrue(host.messages.isEmpty());
        assertNoLaunch();
    }

    @Test public void activeTunnelDoesNotStartOrRequestConsent() {
        for (TunState.Status status : new TunState.Status[] {
                TunState.Status.STARTING, TunState.Status.RUNNING, TunState.Status.STOPPING}) {
            TunState.status = status;
            coordinator.start();
            assertFalse(coordinator.isPermissionPending());
            assertTrue(host.messages.isEmpty());
            assertNoLaunch();
        }
    }

    @Test public void tunnelActivatedDuringConsentPreventsAnotherStart() throws Exception {
        setPending();
        TunState.status = TunState.Status.RUNNING;
        assertTrue(coordinator.onActivityResult(TunCoordinator.REQ_VPN, Activity.RESULT_OK));
        assertFalse(coordinator.isPermissionPending());
        assertTrue(host.messages.isEmpty());
        assertNoLaunch();
    }

    @Test public void missingBundledCoreCannotRequestConsentOrStartService() {
        // Android stubs have no supported ABI/native library; never invoke the native probe.
        assertNotNull(coordinator.unavailableReason());
        coordinator.start();
        assertFalse(coordinator.isPermissionPending());
        assertEquals(1, host.messages.size());
        assertEquals(0, activity.contextRequests);
        assertNoLaunch();
    }

    private void setPending() throws Exception {
        Field field = TunCoordinator.class.getDeclaredField("permissionPending");
        field.setAccessible(true);
        field.setBoolean(coordinator, true);
    }

    private void assertNoLaunch() {
        assertEquals(0, activity.consentRequests);
        assertEquals(0, activity.starts);
    }

    private static final class TestActivity extends Activity {
        boolean finishing;
        boolean destroyed;
        int consentRequests;
        int starts;
        int stops;
        int contextRequests;
        Throwable contextError;

        @Override public boolean isFinishing() { return finishing; }
        @Override public boolean isDestroyed() { return destroyed; }
        @Override public void startActivityForResult(Intent intent, int requestCode) {
            consentRequests++;
        }
        @Override public Context getApplicationContext() {
            contextRequests++;
            if (contextError instanceof RuntimeException) throw (RuntimeException) contextError;
            if (contextError instanceof LinkageError) throw (LinkageError) contextError;
            return this;
        }
        @Override public ApplicationInfo getApplicationInfo() {
            throw new AssertionError("Android stub ABI must short-circuit bundled-core lookup");
        }
        @Override public ComponentName startForegroundService(Intent service) {
            starts++;
            return null;
        }
        @Override public ComponentName startService(Intent service) {
            starts++;
            return null;
        }
        @Override public boolean stopService(Intent service) {
            stops++;
            return false;
        }
    }

    private static final class RecordingHost implements TunCoordinator.Host {
        final List<String> messages = new ArrayList<>();
        Runnable onToast;
        @Override public void toast(String message) {
            messages.add(message);
            if (onToast != null) onToast.run();
        }
    }
}
