package com.mica.browser.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.FrameLayout;

import com.mica.browser.devtools.DevTools;
import com.mica.browser.net.ProxyCoordinator;
import com.mica.browser.proxy.MihomoCore;
import com.mica.browser.proxy.ProxyBrain;
import com.mica.browser.web.PageCallbacks;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Framework-launched/recreated debug-only Activity, NOT MainActivity integration coverage.
 * MainActivity restores real tabs/proxies/subscriptions, so it must not be launched here.
 * No Prefs, database, URL load, proxy restore/update, VPN, picker or watchdog API is used.
 * The instrumentation runner still performs the target Application's normal startup.
 */
@SuppressWarnings("deprecation")
public final class ActivityOwnerLifecycleDeviceTest extends InstrumentationTestCase {
    private static volatile Session session;
    private Session ownedSession;

    private static final class Session {
        final LinkedBlockingQueue<HostOwner> resumed = new LinkedBlockingQueue<>();
        final List<HostOwner> instances = new ArrayList<>();
    }

    private static final class Result implements ValueCallback<Uri[]> {
        int calls;
        Uri[] value;
        @Override public void onReceiveValue(Uri[] result) { calls++; value = result; }
    }

    /** Test-owned state attached to a framework-managed debug-only Activity. */
    private static final class HostOwner implements LifecycleTestActivity.Owner {
        LifecycleTestActivity activity;
        FrameLayout root;
        WebView web;
        PageCallbacks page;
        ProxyCoordinator coordinator;
        ProxyBrain.Listener brain;
        MihomoCore.Watcher watcher;
        final Result pending = new Result();
        final CountDownLatch destruction = new CountDownLatch(1);
        int pickerRequest = -1;
        int hidden;
        int destroyed;
        boolean released;

        @Override public void onCreate(LifecycleTestActivity activity) {
            this.activity = activity;
            Session current = session;
            if (current == null) throw new AssertionError("missing test session");
            current.instances.add(this);
            root = new FrameLayout(activity);
            activity.setContentView(root);
            PageCallbacks.Host host = (PageCallbacks.Host) Proxy.newProxyInstance(
                    PageCallbacks.Host.class.getClassLoader(),
                    new Class<?>[]{PageCallbacks.Host.class}, (proxy, method, args) -> {
                        if (released) throw new AssertionError("released page host: " + method.getName());
                        if (method.getName().equals("overlayHost")) return root;
                        throw new AssertionError("unexpected page host call: " + method.getName());
                    });
            page = new PageCallbacks(activity, host);
            coordinator = new ProxyCoordinator(activity, new ProxyCoordinator.Host() {
                @Override public void toast(String text) {
                    throw new AssertionError("test host must not receive proxy UI callbacks");
                }
                @Override public void onProxyChanged() {
                    throw new AssertionError("test host must not change proxy state");
                }
            });
            // Real bindCoreWatcher is registration-only. Never bindBrain: attach() reads
            // process-wide Prefs and can start a real watchdog. Inject ONLY a fake owner
            // into the disposal slot to cover listener ownership without that side effect.
            brain = new ProxyBrain.Listener() {
                @Override public void onAutoSwitch(String from, String to, int ms) {
                    throw new AssertionError("fake brain owner must not receive callbacks");
                }
                @Override public void onAllDead(String reason) {
                    throw new AssertionError("fake brain owner must not receive callbacks");
                }
            };
            setField(ProxyCoordinator.class, "brainListener", coordinator, brain);
            ProxyBrain.setListener(brain);
            coordinator.bindCoreWatcher();
            watcher = (MihomoCore.Watcher) field(MihomoCore.class, "watcher", null);
            web = new WebView(activity); // No BrowserFactory, URL, cookies or persisted browser settings.
            DevTools.setCurrent(web);
            page.onShowFileChooser(null, pending, chooser());
            page.onFullscreen(new View(activity), () -> hidden++);
        }

        @Override public void onResume() {
            Session current = session;
            if (current != null && !released) current.resumed.add(this);
        }

        @Override public void onPickerRequest(int requestCode) {
            pickerRequest = requestCode; // Deliberately capture, never launch a system picker.
        }

        void releaseOwners() {
            if (page != null) page.dispose();
            if (coordinator != null) coordinator.dispose();
            DevTools.release(web);
            released = true;
        }

        @Override public void onDestroy() {
            releaseOwners(); // Same owner-release order as MainActivity, without its data services.
            if (web != null) web.destroy();
            destroyed++;
            destruction.countDown();
        }
    }

    @Override protected void setUp() throws Exception {
        super.setUp();
        // Do not hijack live UI owners. No save/restore of credentials/Prefs/global proxy state.
        getInstrumentation().runOnMainSync(() -> {
            assertFalse("run only without a running proxy core", MihomoCore.isRunning());
            assertNull("run only without a proxy watchdog", field(ProxyBrain.class, "dogThread", null));
            assertNull("run only without an active proxy UI owner", field(ProxyBrain.class, "listener", null));
            assertNull("run only without an active core UI owner", field(MihomoCore.class, "watcher", null));
            assertNull("run only without an active DevTools page", DevTools.currentWeb());
            ownedSession = new Session();
            session = ownedSession;
            LifecycleTestActivity.factory = HostOwner::new;
        });
    }

    @Override protected void tearDown() throws Exception {
        try {
            if (ownedSession != null) {
                getInstrumentation().runOnMainSync(() -> {
                    for (HostOwner host : new ArrayList<>(ownedSession.instances)) {
                        host.releaseOwners();
                        if (!host.activity.isDestroyed()) host.activity.finish();
                    }
                });
                getInstrumentation().waitForIdleSync();
            }
        } finally {
            LifecycleTestActivity.factory = null;
            session = null;
            super.tearDown();
        }
    }

    public void testFrameworkRecreateReleasesOldOwnersAndCreatesIndependentOwners() throws Exception {
        HostOwner current = launch();
        for (int round = 0; round < 5; round++) {
            HostOwner old = current;
            getInstrumentation().runOnMainSync(old.activity::recreate);
            HostOwner replacement = awaitResumedOtherThan(old);
            assertTrue("recreated Activity destruction timed out in round " + round,
                    old.destruction.await(10, TimeUnit.SECONDS));
            getInstrumentation().waitForIdleSync();
            getInstrumentation().runOnMainSync(() -> {
                assertNotSame(old, replacement);
                assertNotSame(old.activity, replacement.activity);
                assertTrue("framework must destroy original Activity", old.activity.isDestroyed());
                assertEquals(1, old.destroyed);
                assertReleased(old);
                assertCurrent(replacement);
                assertNotSame(old.page, replacement.page);
                assertNotSame(old.coordinator, replacement.coordinator);
                assertNotSame(old.web, replacement.web);
                deliverLateCallbacks(old);
                old.releaseOwners(); // Repeat old cleanup after replacement registration.
                assertCurrent(replacement);
            });
            current = replacement;
        }
    }

    public void testOldFrameworkDestroyCannotClearAlreadyRegisteredReplacement() throws Exception {
        HostOwner old = launch();
        HostOwner replacement = launch();
        getInstrumentation().runOnMainSync(() -> {
            assertCurrent(replacement);
            old.activity.finish(); // Real onDestroy happens AFTER replacement owner registration.
        });
        assertTrue("original Activity destruction timed out", old.destruction.await(10, TimeUnit.SECONDS));
        getInstrumentation().waitForIdleSync();
        getInstrumentation().runOnMainSync(() -> {
            assertTrue("original Activity must finish", old.activity.isDestroyed());
            assertEquals(1, old.destroyed);
            assertReleased(old);
            deliverLateCallbacks(old);
            assertCurrent(replacement);
            replacement.releaseOwners();
            assertReleased(replacement);
            assertNull(field(ProxyBrain.class, "listener", null));
            assertNull(field(MihomoCore.class, "watcher", null));
            assertNull(DevTools.currentWeb());
        });
    }

    private HostOwner launch() throws Exception {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), LifecycleTestActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        LifecycleTestActivity activity = (LifecycleTestActivity) getInstrumentation().startActivitySync(intent);
        HostOwner owner = awaitResumedOtherThan(null);
        assertSame(activity, owner.activity);
        return owner;
    }

    private HostOwner awaitResumedOtherThan(HostOwner old) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (true) {
            long remaining = deadline - System.nanoTime();
            assertTrue("timed out waiting for test Activity resume", remaining > 0);
            HostOwner host = ownedSession.resumed.poll(remaining, TimeUnit.NANOSECONDS);
            assertNotNull("test Activity did not resume", host);
            if (host != old) return host;
        }
    }

    private static void assertReleased(HostOwner host) {
        assertTrue(host.released);
        assertEquals(1, host.pending.calls);
        assertNull(host.pending.value);
        assertEquals(1, host.hidden);
        assertEquals(0, host.root.getChildCount());
        assertFalse(host.page.isFullscreen());
        assertNull(field(ProxyCoordinator.class, "brainListener", host.coordinator));
        assertNull(field(ProxyCoordinator.class, "coreWatcher", host.coordinator));
    }

    private static void assertCurrent(HostOwner host) {
        assertFalse(host.released);
        assertSame(host.brain, field(ProxyBrain.class, "listener", null));
        assertSame(host.watcher, field(MihomoCore.class, "watcher", null));
        assertSame(host.web, DevTools.currentWeb());
        assertEquals(0, host.pending.calls);
        assertEquals(0, host.hidden);
        assertTrue(host.page.isFullscreen());
        assertEquals(1, host.root.getChildCount());
    }

    private static void deliverLateCallbacks(HostOwner old) {
        old.page.onActivityResult(old.pickerRequest, Activity.RESULT_OK,
                new Intent().setData(Uri.parse("content://lifecycle-test/late")));
        old.page.onHideFullscreen();
        old.page.onExternalScheme("https://lifecycle-test.invalid");
        assertNull(old.page.createWindowWebView(null));
        // onRestarting only reaches a failing test Host if its disposed guard regresses.
        // Never invoke onRestarted/onDead: a regression could otherwise modify real routes.
        old.watcher.onRestarting(1, 1);
        old.coordinator.bindCoreWatcher();
        assertReleased(old);
    }

    private static WebChromeClient.FileChooserParams chooser() {
        return new WebChromeClient.FileChooserParams() {
            @Override public Intent createIntent() { return new Intent(Intent.ACTION_GET_CONTENT).setType("*/*"); }
            @Override public String[] getAcceptTypes() { return new String[]{"*/*"}; }
            @Override public String getFilenameHint() { return null; }
            @Override public int getMode() { return MODE_OPEN; }
            @Override public CharSequence getTitle() { return "isolated lifecycle test"; }
            @Override public boolean isCaptureEnabled() { return false; }
        };
    }

    private static Object field(Class<?> owner, String name, Object instance) {
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(instance);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void setField(Class<?> owner, String name, Object instance, Object value) {
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            field.set(instance, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
