package com.mica.browser.app;

import android.content.Intent;
import android.os.Build;
import android.test.InstrumentationTestCase;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;

import com.mica.browser.web.PageCallbacks;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * API 33+ real framework BACK dispatch in an isolated debug Activity.
 * Covers register/unregister/re-register/recreate and a real PageCallbacks fullscreen owner.
 * This test does not launch, instantiate, or reflectively invoke MainActivity.
 * Does NOT cover MainActivity's shared back chain or lifecycle registration, sheets/tabs/
 * reading/WebView history, root-task exit, IME priority, edge-swipe/predictive animation,
 * or pre-33 legacy dispatch.
 * No MainActivity onCreate, Prefs/database access, URL load, proxy or VPN restoration.
 * The runner still executes the target Application's ordinary process startup.
 */
@SuppressWarnings("deprecation")
@android.annotation.TargetApi(33)
public final class BackDispatchDeviceTest extends InstrumentationTestCase {
    private final LinkedBlockingQueue<Host> resumed = new LinkedBlockingQueue<>();
    private final List<Host> hosts = new ArrayList<>();

    private final class Host implements BackDispatchTestActivity.Owner {
        BackDispatchTestActivity activity;
        FrameLayout root;
        PageCallbacks page;
        int primaryCalls;
        int fallbackCalls;
        int hidden;
        final CountDownLatch destroyed = new CountDownLatch(1);
        final LinkedBlockingQueue<String> backDelivered = new LinkedBlockingQueue<>();

        @Override public void onCreate(BackDispatchTestActivity activity, FrameLayout root) {
            this.activity = activity;
            this.root = root;
            hosts.add(this);
            PageCallbacks.Host host = (PageCallbacks.Host) Proxy.newProxyInstance(
                    PageCallbacks.Host.class.getClassLoader(),
                    new Class<?>[]{PageCallbacks.Host.class}, (proxy, method, args) -> {
                        if (method.getName().equals("overlayHost")) return root;
                        throw new AssertionError("Unexpected page host call: " + method.getName());
                    });
            page = new PageCallbacks(activity, host);
        }

        @Override public void onResume() { resumed.add(this); }

        void showFullscreen() {
            page.onFullscreen(new View(activity), () -> hidden++);
        }

        @Override public boolean consumeBack() {
            primaryCalls++;
            // Only this debug owner's fullscreen contract is exercised. This is not an
            // invocation or replica of MainActivity's shared multi-stage back chain.
            if (!page.isFullscreen()) return false;
            page.hideFullscreen();
            backDelivered.add("fullscreen");
            return true;
        }

        @Override public void onFallback() {
            fallbackCalls++;
            backDelivered.add("fallback");
        }
        @Override public void onDestroy() {
            page.dispose();
            destroyed.countDown();
        }
    }

    @Override protected void setUp() throws Exception {
        super.setUp();
        if (Build.VERSION.SDK_INT < 33) return;
        final BackDispatchTestActivity.Factory[] previous = new BackDispatchTestActivity.Factory[1];
        onMain(() -> previous[0] = BackDispatchTestActivity.factory);
        assertNull("another dispatcher test owns the factory", previous[0]);
        onMain(() -> BackDispatchTestActivity.factory = Host::new);
    }

    @Override protected void tearDown() throws Exception {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                onMain(() -> {
                    for (Host host : new ArrayList<>(hosts)) {
                        if (!host.activity.isDestroyed()) host.activity.finish();
                    }
                    BackDispatchTestActivity.factory = null;
                });
                for (Host host : hosts) {
                    assertTrue("debug host destruction timed out", host.destroyed.await(10, TimeUnit.SECONDS));
                }
            }
        } finally {
            super.tearDown();
        }
    }

    public void testSystemBackConsumesRealFullscreenBranchOnlyOnce() throws Exception {
        if (Build.VERSION.SDK_INT < 33) return;
        Host host = launch();
        onMain(host::showFullscreen);
        pressBack(host);
        Snapshot first = snapshot(host);
        assertEquals(1, first.primaryCalls);
        assertEquals(1, first.hidden);
        assertEquals(0, first.fallbackCalls);
        assertFalse(first.fullscreen);
        // hideFullscreen keeps an empty GONE overlay attached until dispose().
        assertEquals(1, first.children);
        assertEquals(View.GONE, first.overlayVisibility);
        assertEquals(0, first.overlayChildren);
        assertFalse(first.finishing);
        pressBack(host);
        Snapshot second = snapshot(host);
        assertEquals(2, second.primaryCalls);
        assertEquals(1, second.hidden);
        assertEquals(1, second.fallbackCalls);
    }

    public void testUnregisterAndReregisterChangesActualSystemBackRecipient() throws Exception {
        if (Build.VERSION.SDK_INT < 33) return;
        Host host = launch();
        onMain(() -> {
            host.showFullscreen();
            host.activity.unregisterPrimary();
            host.activity.unregisterPrimary(); // cleanup is repeatable
        });
        assertEquals(1, snapshot(host).unregistrations);
        pressBack(host);
        Snapshot unregistered = snapshot(host);
        assertEquals(0, unregistered.primaryCalls);
        assertEquals(1, unregistered.fallbackCalls);
        assertTrue(unregistered.fullscreen);
        onMain(() -> {
            host.activity.registerPrimary();
            host.activity.registerPrimary(); // no duplicate registration
        });
        assertEquals(2, snapshot(host).registrations);
        pressBack(host);
        Snapshot registered = snapshot(host);
        assertEquals(1, registered.primaryCalls);
        assertEquals(1, registered.hidden);
        assertEquals(1, registered.fallbackCalls);
    }

    public void testFrameworkRecreateUnregistersOldAndDispatchesOnlyToReplacement() throws Exception {
        if (Build.VERSION.SDK_INT < 33) return;
        Host old = launch();
        onMain(() -> {
            old.showFullscreen();
            old.activity.recreate();
        });
        Host replacement = awaitResumedOtherThan(old);
        assertTrue("old Activity destruction timed out", old.destroyed.await(10, TimeUnit.SECONDS));
        Snapshot retired = snapshot(old);
        assertTrue(retired.destroyed);
        assertEquals(1, retired.unregistrations);
        assertEquals(1, retired.hidden); // dispose, not a BACK callback
        assertEquals(0, retired.primaryCalls);
        onMain(replacement::showFullscreen);
        pressBack(replacement);
        Snapshot oldAfterBack = snapshot(old);
        Snapshot current = snapshot(replacement);
        assertEquals(0, oldAfterBack.primaryCalls);
        assertEquals(0, oldAfterBack.fallbackCalls);
        assertEquals(1, current.primaryCalls);
        assertEquals(1, current.hidden);
        assertEquals(0, current.fallbackCalls);
    }

    private static final class Snapshot {
        int primaryCalls, fallbackCalls, hidden, children, overlayChildren, overlayVisibility;
        int registrations, unregistrations;
        boolean fullscreen, finishing, destroyed;
    }

    private Snapshot snapshot(Host host) {
        Snapshot result = new Snapshot();
        onMain(() -> {
            result.primaryCalls = host.primaryCalls;
            result.fallbackCalls = host.fallbackCalls;
            result.hidden = host.hidden;
            result.children = host.root.getChildCount();
            if (result.children > 0) {
                View overlay = host.root.getChildAt(0);
                result.overlayVisibility = overlay.getVisibility();
                result.overlayChildren = ((FrameLayout) overlay).getChildCount();
            }
            result.registrations = host.activity.registrations;
            result.unregistrations = host.activity.unregistrations;
            result.fullscreen = host.page.isFullscreen();
            result.finishing = host.activity.isFinishing();
            result.destroyed = host.activity.isDestroyed();
        });
        return result;
    }

    /** Propagate UI setup/read failures to the test thread, never crash the app main looper. */
    private void onMain(Runnable action) {
        final Throwable[] failure = new Throwable[1];
        getInstrumentation().runOnMainSync(() -> {
            try { action.run(); }
            catch (Throwable error) { failure[0] = error; }
        });
        if (failure[0] != null) throw new AssertionError("UI action failed", failure[0]);
    }

    private Host launch() throws Exception {
        Intent intent = new Intent(getInstrumentation().getTargetContext(), BackDispatchTestActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        BackDispatchTestActivity activity = (BackDispatchTestActivity)
                getInstrumentation().startActivitySync(intent);
        Host host = awaitResumedOtherThan(null);
        assertSame(activity, host.activity);
        return host;
    }

    private Host awaitResumedOtherThan(Host old) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (true) {
            long remaining = deadline - System.nanoTime();
            assertTrue("test Activity resume timed out", remaining > 0);
            Host host = resumed.poll(remaining, TimeUnit.NANOSECONDS);
            assertNotNull("test Activity did not resume", host);
            if (host != old) return host;
        }
    }

    private void pressBack(Host host) throws Exception {
        // Wait for the replacement window to take focus; never inject into some other task.
        CountDownLatch focused = new CountDownLatch(1);
        onMain(() -> {
            View decor = host.activity.getWindow().getDecorView();
            if (decor.hasWindowFocus()) focused.countDown();
            else decor.getViewTreeObserver().addOnWindowFocusChangeListener(hasFocus -> {
                if (hasFocus) focused.countDown();
            });
        });
        assertTrue("test Activity never received window focus", focused.await(10, TimeUnit.SECONDS));
        getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        assertNotNull("system BACK did not reach a registered callback",
                host.backDelivered.poll(10, TimeUnit.SECONDS));
        getInstrumentation().waitForIdleSync();
    }
}
