package com.mica.browser.vpn;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import android.test.InstrumentationTestRunner;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.accessibilityservice.AccessibilityServiceInfo;

import com.mica.browser.MainActivity;
import com.mica.browser.dns.DnsVpnService;
import com.mica.browser.net.TunCoordinator;
import com.mica.browser.proxy.MihomoCore;
import com.mica.browser.proxy.ProxyEntry;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import hev.htproxy.TProxyService;

/**
 * Destructive opt-in consent acceptance on a disposable emulator ONLY.
 * Run this class alone with -e disposableEmulator true. No appops allow is used:
 * both grants require ACTION_CLICK on the real framework confirmation button.
 * The real production core overwrites its generated config; no saved nodes change.
 * Artifacts: target external-files/consent-evidence/*.png and *.txt.
 * Recreation intentionally drops pending consent: a late OK must not auto-start.
 */
@SuppressWarnings("deprecation")
public final class TunConsentDeviceTest extends InstrumentationTestCase {
    private Context context;
    private MainActivity activity;
    private boolean ownsSession;
    private UiAutomation automation;

    public void testRealConsentDenyAllowRecreateAndRevoke() throws Exception {
        context = getInstrumentation().getTargetContext();
        String fingerprint = (Build.FINGERPRINT + " " + Build.HARDWARE + " " + Build.MODEL)
                .toLowerCase(Locale.ROOT);
        assertTrue("Disposable emulator only", fingerprint.contains("ranchu")
                || fingerprint.contains("goldfish") || fingerprint.contains("sdk_gphone")
                || fingerprint.contains("emulator"));
        assertEquals("Explicit disposable-emulator acknowledgement required", "true",
                ((InstrumentationTestRunner) getInstrumentation()).getArguments()
                        .getString("disposableEmulator"));
        assertFalse("Refuse an existing core", MihomoCore.isRunning());
        assertFalse("Refuse an existing TUN", TunVpnService.isActive());
        assertFalse("Refuse an existing native worker", TProxyService.TProxyIsRunning());
        assertTrue("Refuse an existing DNS VPN", DnsVpnService.isStopped());
        assertFalse("Refuse an existing framework VPN", hasVpn());
        assertTrue("Real bundled core required", MihomoCore.supported(context));
        automation = getInstrumentation().getUiAutomation();
        AccessibilityServiceInfo info = automation.getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        automation.setServiceInfo(info);
        ownsSession = true;
        try {
            resetConsent();
            activity = (MainActivity) getInstrumentation().startActivitySync(
                    new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            getInstrumentation().waitForIdleSync();
            startCore();

            // Real request-code dispatch through MainActivity, not a fabricated result.
            requestConsent();
            capture("01-deny-dialog");
            clickConsent(false);
            awaitPending(false);
            assertNotNull("Denial must not grant VPN permission", VpnService.prepare(context));
            assertStopped("Denied consent must not start VPN");
            capture("02-denied");

            requestConsent();
            capture("03-allow-dialog");
            clickConsent(true);
            awaitRunning();
            assertNull("Real positive click must grant VPN permission", VpnService.prepare(context));
            capture("04-running-after-real-click");
            TunVpnService.stop(context);
            awaitStopped();
            resetConsent();

            requestConsent();
            capture("05-recreate-pending-dialog");
            MainActivity old = activity;
            TunCoordinator oldCoordinator = coordinator(old);
            Instrumentation.ActivityMonitor monitor = getInstrumentation().addMonitor(
                    MainActivity.class.getName(), null, false);
            try {
                getInstrumentation().runOnMainSync(old::recreate);
                Activity replacement = monitor.waitForActivityWithTimeout(10000);
                assertNotNull("MainActivity must recreate while consent is pending", replacement);
                assertNotSame(old, replacement);
                activity = (MainActivity) replacement;
                getInstrumentation().waitForIdleSync();
                assertFalse("Destroyed coordinator clears pending", oldCoordinator.isPermissionPending());
                assertFalse("New coordinator must not inherit a stale request",
                        coordinator(activity).isPermissionPending());
                clickConsent(true);
                awaitPrepared();
                // Allow asynchronous framework result delivery to the replacement activity.
                SystemClock.sleep(1000);
                getInstrumentation().waitForIdleSync();
                assertStopped("Recreated Activity must not auto-start on stale consent OK");
                capture("06-recreated-no-auto-start");
            } finally {
                getInstrumentation().removeMonitor(monitor);
            }

            getInstrumentation().runOnMainSync(() -> coordinatorUnchecked(activity).start());
            awaitRunning();
            capture("07-explicit-start-after-recreate");
            // Changing an app-op alone does not revoke an established VPN on API 36.
            // Use Settings' real Forget VPN action, which invokes framework prepareVpn.
            context.startActivity(new Intent(android.provider.Settings.ACTION_VPN_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            clickSettingsNode("com.android.settings:id/settings_button", null);
            SystemClock.sleep(1000);
            capture("08-system-vpn-management");
            clickSettingsNode(null, "Forget VPN");
            SystemClock.sleep(1000);
            capture("09-system-forget-confirmation");
            clickSettingsNode(null, "Forget");
            awaitStopped();
            assertNotNull("Revocation must require fresh consent", VpnService.prepare(context));
            capture("10-revoked");
            android.util.Log.i("TunConsent", "PASS deny / real allow / recreate stale result / revoke");
        } finally {
            if (ownsSession) {
                try {
                    TunVpnService.stop(context);
                    awaitStopped();
                } finally {
                    MihomoCore.stop();
                    shell("cmd appops set " + context.getPackageName() + " ACTIVATE_VPN default");
                    if (activity != null) getInstrumentation().runOnMainSync(activity::finish);
                }
            }
        }
    }

    private void startCore() throws Exception {
        ProxyEntry entry = new ProxyEntry();
        entry.name = "Disposable consent fixture";
        entry.type = "socks5";
        entry.server = "192.0.2.1"; // Documentation-only endpoint, no external fixture needed.
        entry.port = 19080;
        CountDownLatch callback = new CountDownLatch(1);
        AtomicBoolean ok = new AtomicBoolean();
        AtomicReference<String> detail = new AtomicReference<>("");
        getInstrumentation().runOnMainSync(() -> MihomoCore.start(context, entry,
                Collections.singletonList(entry), (success, message) -> {
                    ok.set(success);
                    detail.set(message);
                    callback.countDown();
                }));
        assertTrue("Real core callback timeout", callback.await(20, TimeUnit.SECONDS));
        assertTrue("Real core failed: " + detail.get() + "\n" + MihomoCore.log(), ok.get());
    }

    private void resetConsent() throws Exception {
        shell("cmd appops set " + context.getPackageName() + " ACTIVATE_VPN deny");
        shell("cmd appops set " + context.getPackageName() + " ACTIVATE_VPN default");
        assertNotNull("Reset must restore real consent requirement", VpnService.prepare(context));
    }

    private void requestConsent() throws Exception {
        assertNotNull("This phase requires an actual framework consent dialog", VpnService.prepare(context));
        getInstrumentation().runOnMainSync(() -> coordinatorUnchecked(activity).start());
        awaitPending(true);
        AccessibilityNodeInfo button = waitButton(true);
        assertNotNull("Real framework VPN dialog must expose positive button", button);
        button.recycle();
    }

    private void clickConsent(boolean allow) throws Exception {
        AccessibilityNodeInfo button = waitButton(allow);
        if (button == null) {
            capture("failure-dialog-not-found");
            fail("Framework VPN dialog button not found: " + allow);
        }
        try {
            assertTrue("Real system consent button must be enabled", button.isEnabled());
            assertTrue("ACTION_CLICK on real framework VPN dialog", button.performAction(
                    AccessibilityNodeInfo.ACTION_CLICK));
        } finally {
            button.recycle();
        }
    }

    private AccessibilityNodeInfo waitButton(boolean allow) {
        long end = SystemClock.elapsedRealtime() + 10000;
        while (SystemClock.elapsedRealtime() < end) {
            for (AccessibilityWindowInfo window : automation.getWindows()) {
                AccessibilityNodeInfo root = window.getRoot();
                if (root == null) continue;
                try {
                    String pkg = String.valueOf(root.getPackageName());
                    if (!pkg.contains("vpndialogs")) continue;
                    java.util.List<AccessibilityNodeInfo> buttons = root.findAccessibilityNodeInfosByViewId(
                            "android:id/" + (allow ? "button1" : "button2"));
                    if (!buttons.isEmpty()) return buttons.get(0);
                } finally {
                    root.recycle();
                }
            }
            SystemClock.sleep(100);
        }
        return null;
    }

    private void clickSettingsNode(String id, String text) throws Exception {
        long end = SystemClock.elapsedRealtime() + 10000;
        while (SystemClock.elapsedRealtime() < end) {
            for (AccessibilityWindowInfo window : automation.getWindows()) {
                AccessibilityNodeInfo root = window.getRoot();
                if (root == null) continue;
                try {
                    if (!"com.android.settings".contentEquals(root.getPackageName())) continue;
                    java.util.List<AccessibilityNodeInfo> nodes = id != null
                            ? root.findAccessibilityNodeInfosByViewId(id)
                            : root.findAccessibilityNodeInfosByText(text);
                    for (AccessibilityNodeInfo node : nodes) {
                        if (text != null && (node.getText() == null
                                || !text.equalsIgnoreCase(node.getText().toString()))) continue;
                        AccessibilityNodeInfo click = node;
                        while (click != null && !click.isClickable()) click = click.getParent();
                        if (click != null && click.isEnabled()
                                && click.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return;
                    }
                } finally {
                    root.recycle();
                }
            }
            SystemClock.sleep(100);
        }
        capture("failure-settings-node");
        fail("System Settings action not found: " + id + " / " + text);
    }

    private void awaitPending(boolean pending) throws Exception {
        long end = SystemClock.elapsedRealtime() + 10000;
        while (SystemClock.elapsedRealtime() < end) {
            AtomicBoolean value = new AtomicBoolean();
            getInstrumentation().runOnMainSync(() -> value.set(
                    coordinatorUnchecked(activity).isPermissionPending()));
            if (value.get() == pending) return;
            SystemClock.sleep(50);
        }
        fail("Coordinator pending did not become " + pending);
    }

    private void awaitPrepared() {
        long end = SystemClock.elapsedRealtime() + 10000;
        while (SystemClock.elapsedRealtime() < end) {
            if (VpnService.prepare(context) == null) return;
            SystemClock.sleep(50);
        }
        fail("Real positive click did not prepare VPN");
    }

    private void awaitRunning() {
        long end = SystemClock.elapsedRealtime() + 15000;
        while (SystemClock.elapsedRealtime() < end) {
            if (TunState.status == TunState.Status.RUNNING && TProxyService.TProxyIsReady()
                    && hasVpn()) return;
            if (TunState.status == TunState.Status.FAILED) fail("TUN failed: " + TunState.lastError);
            SystemClock.sleep(50);
        }
        fail("TUN failed to run: " + TunState.status + ": " + TunState.lastError);
    }

    private void awaitStopped() {
        long end = SystemClock.elapsedRealtime() + 15000;
        while (SystemClock.elapsedRealtime() < end) {
            if (!TunVpnService.isActive() && !TProxyService.TProxyIsRunning()
                    && !TProxyService.TProxyIsReady() && !hasVpn()) return;
            SystemClock.sleep(50);
        }
        fail("VPN/native/network did not stop: " + TunState.status + ": " + TunState.lastError);
    }

    private void assertStopped(String message) {
        assertFalse(message, TunVpnService.isActive());
        assertFalse(message, TProxyService.TProxyIsRunning());
        assertFalse(message, hasVpn());
    }

    private boolean hasVpn() {
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
        }
        return false;
    }

    private static TunCoordinator coordinator(MainActivity target) throws Exception {
        Field field = MainActivity.class.getDeclaredField("tun");
        field.setAccessible(true);
        return (TunCoordinator) field.get(target);
    }

    private static TunCoordinator coordinatorUnchecked(MainActivity target) {
        try {
            return coordinator(target);
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private void shell(String command) throws Exception {
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(
                automation.executeShellCommand(command))) {
            byte[] buffer = new byte[1024];
            while (input.read(buffer) != -1) { }
        }
    }

    private void capture(String name) throws Exception {
        File directory = new File(context.getExternalFilesDir(null), "consent-evidence");
        assertTrue("Evidence directory", directory.isDirectory() || directory.mkdirs());
        Bitmap screenshot = automation.takeScreenshot();
        if (screenshot != null) {
            try (FileOutputStream output = new FileOutputStream(new File(directory, name + ".png"))) {
                screenshot.compress(Bitmap.CompressFormat.PNG, 100, output);
            } finally {
                screenshot.recycle();
            }
        }
        StringBuilder tree = new StringBuilder("state=" + TunState.status + " prepared="
                + (VpnService.prepare(context) == null) + "\n");
        for (AccessibilityWindowInfo window : automation.getWindows()) {
            AccessibilityNodeInfo root = window.getRoot();
            if (root != null) {
                dump(root, tree, 0);
                root.recycle();
            }
        }
        try (FileOutputStream output = new FileOutputStream(new File(directory, name + ".txt"))) {
            output.write(tree.toString().getBytes(StandardCharsets.UTF_8));
        }
        android.util.Log.i("TunConsent", "Evidence: " + directory + "/" + name);
    }

    private static void dump(AccessibilityNodeInfo node, StringBuilder out, int depth) {
        if (depth > 35) return;
        out.append(depth).append(' ').append(node.getPackageName()).append(' ')
                .append(node.getViewIdResourceName()).append(' ').append(node.getText())
                .append(" enabled=").append(node.isEnabled()).append('\n');
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                dump(child, out, depth + 1);
                child.recycle();
            }
        }
    }
}
