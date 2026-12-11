package com.mica.browser.app;

import android.content.Intent;
import android.os.Build;
import android.os.Looper;
import android.test.InstrumentationTestCase;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

import com.mica.browser.web.PageCallbacks;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * API 33+ system BACK -> debug dispatcher shell -> production BackNavigation.dispatch.
 * Fullscreen uses real PageCallbacks; other stages are deliberately in-memory actions, not
 * MainActivity UI implementations. No MainActivity, Prefs/DB, URL load or proxy restoration.
 * This is NOT MainActivity full-UI/lifecycle wiring, IME, predictive/edge gesture, task-exit,
 * WebView history implementation or pre-33 acceptance. Target Application startup still runs.
 */
@SuppressWarnings("deprecation")
@android.annotation.TargetApi(33)
public final class BackNavigationDeviceTest extends InstrumentationTestCase {
    // Explicit contract, intentionally independent of Stage.values()/production ORDER.
    private static final List<BackNavigation.Stage> PRIORITY = Arrays.asList(
            BackNavigation.Stage.FULLSCREEN, BackNavigation.Stage.SHEET,
            BackNavigation.Stage.TABS, BackNavigation.Stage.READING,
            BackNavigation.Stage.WEB_HISTORY, BackNavigation.Stage.HOME);
    private final LinkedBlockingQueue<Host> resumed = new LinkedBlockingQueue<>();
    private final List<Host> hosts = new ArrayList<>();
    private boolean ownsFactory;

    private static final class Delivery {
        final List<BackNavigation.Stage> queried;
        final BackNavigation.Stage consumed;
        final Throwable failure;
        Delivery(List<BackNavigation.Stage> queried, BackNavigation.Stage consumed, Throwable failure) {
            this.queried = new ArrayList<>(queried);
            this.consumed = consumed;
            this.failure = failure;
        }
    }

    private final class Host implements BackDispatchTestActivity.Owner {
        BackDispatchTestActivity activity;
        PageCallbacks page;
        final EnumSet<BackNavigation.Stage> layers = EnumSet.noneOf(BackNavigation.Stage.class);
        final LinkedBlockingQueue<Delivery> deliveries = new LinkedBlockingQueue<>();
        final CountDownLatch destroyed = new CountDownLatch(1);
        final List<BackNavigation.Stage> queried = new ArrayList<>();
        int primaryCalls, fallbackCalls, hidden;
        volatile Throwable lifecycleFailure;

        @Override public void onCreate(BackDispatchTestActivity activity, FrameLayout root) {
            this.activity = activity;
            hosts.add(this);
            PageCallbacks.Host pageHost = (PageCallbacks.Host) Proxy.newProxyInstance(
                    PageCallbacks.Host.class.getClassLoader(), new Class<?>[]{PageCallbacks.Host.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("overlayHost")) return root;
                        throw new AssertionError("Unexpected page host call: " + method.getName());
                    });
            page = new PageCallbacks(activity, pageHost);
        }

        @Override public void onResume() { resumed.add(this); }

        void showAllLayers() {
            layers.addAll(PRIORITY);
            page.onFullscreen(new View(activity), () -> hidden++);
        }

        @Override public boolean consumeBack() {
            primaryCalls++;
            queried.clear();
            final BackNavigation.Stage[] consumed = new BackNavigation.Stage[1];
            try {
                assertSame("dispatcher must run on main", Looper.getMainLooper(), Looper.myLooper());
                boolean handled = BackNavigation.dispatch(stage -> {
                    queried.add(stage);
                    if (!layers.contains(stage)) return false;
                    if (stage == BackNavigation.Stage.FULLSCREEN) {
                        assertTrue("fullscreen action must reach real PageCallbacks", page.isFullscreen());
                        page.hideFullscreen();
                    }
                    layers.remove(stage);
                    consumed[0] = stage;
                    return true;
                });
                if (handled) deliveries.add(new Delivery(queried, consumed[0], null));
                return handled;
            } catch (Throwable failure) {
                // Never let an assertion on the app looper kill the instrumentation process.
                deliveries.add(new Delivery(queried, consumed[0], failure));
                return true;
            }
        }

        @Override public void onFallback() {
            fallbackCalls++;
            deliveries.add(new Delivery(queried, null, null));
        }

        @Override public void onDestroy() {
            try { page.dispose(); }
            catch (Throwable failure) { lifecycleFailure = failure; }
            finally { destroyed.countDown(); }
        }
    }

    @Override protected void setUp() throws Exception {
        super.setUp();
        if (Build.VERSION.SDK_INT < 33) return;
        onMain(() -> {
            assertNull("another dispatcher test owns the factory", BackDispatchTestActivity.factory);
            BackDispatchTestActivity.factory = Host::new;
            ownsFactory = true;
        });
    }

    @Override protected void tearDown() throws Exception {
        try {
            if (ownsFactory) {
                onMain(() -> {
                    try {
                        for (Host host : new ArrayList<>(hosts)) {
                            if (!host.activity.isDestroyed()) host.activity.finish();
                        }
                    } finally { BackDispatchTestActivity.factory = null; }
                });
                for (Host host : hosts) {
                    assertTrue("debug host destruction timed out", host.destroyed.await(10, TimeUnit.SECONDS));
                    if (host.lifecycleFailure != null) {
                        throw new AssertionError("debug host cleanup failed", host.lifecycleFailure);
                    }
                }
            }
        } finally { super.tearDown(); }
    }

    public void testSystemBackConsumesProductionPriorityOneLayerAtATime() throws Exception {
        if (Build.VERSION.SDK_INT < 33) return;
        Host host = launch();
        onMain(host::showAllLayers);
        consumeAllLayers(host);
    }

    public void testFrameworkRecreateRoutesProductionChainOnlyToNewOwner() throws Exception {
        if (Build.VERSION.SDK_INT < 33) return;
        Host old = launch();
        onMain(old::showAllLayers);
        assertEquals(BackNavigation.Stage.FULLSCREEN, pressBack(old).consumed);
        onMain(() -> old.activity.recreate());
        Host replacement = awaitResumedOtherThan(old);
        assertTrue("old Activity destruction timed out", old.destroyed.await(10, TimeUnit.SECONDS));
        onMain(() -> {
            assertTrue(old.activity.isDestroyed());
            assertEquals(1, old.activity.unregistrations);
            assertEquals(1, old.primaryCalls);
            assertEquals(0, old.fallbackCalls);
            assertEquals(1, old.hidden);
            assertEquals(EnumSet.copyOf(PRIORITY.subList(1, PRIORITY.size())), old.layers);
            replacement.showAllLayers();
        });
        consumeAllLayers(replacement);
        onMain(() -> {
            assertEquals("retired owner received BACK", 1, old.primaryCalls);
            assertEquals(0, old.fallbackCalls);
            assertEquals(1, old.hidden);
            assertEquals(EnumSet.copyOf(PRIORITY.subList(1, PRIORITY.size())), old.layers);
        });
        assertTrue("retired owner produced a late delivery", old.deliveries.isEmpty());
    }

    private void consumeAllLayers(Host host) throws Exception {
        for (int index = 0; index < PRIORITY.size(); index++) {
            Delivery delivery = pressBack(host);
            assertEquals(PRIORITY.get(index), delivery.consumed);
            assertEquals("must short-circuit before inspecting lower layers",
                    PRIORITY.subList(0, index + 1), delivery.queried);
            final int consumedCount = index + 1;
            onMain(() -> {
                EnumSet<BackNavigation.Stage> remaining = EnumSet.noneOf(BackNavigation.Stage.class);
                remaining.addAll(PRIORITY.subList(consumedCount, PRIORITY.size()));
                assertEquals("lower layers must remain untouched", remaining, host.layers);
                assertEquals(consumedCount, host.primaryCalls);
                assertEquals(0, host.fallbackCalls);
                assertEquals(1, host.hidden);
                assertFalse(host.page.isFullscreen());
                assertFalse(host.activity.isFinishing());
            });
        }
        Delivery exhausted = pressBack(host);
        assertNull(exhausted.consumed);
        assertEquals(PRIORITY, exhausted.queried);
        onMain(() -> {
            assertEquals(PRIORITY.size() + 1, host.primaryCalls);
            assertEquals(1, host.fallbackCalls);
            assertEquals(1, host.hidden);
            assertTrue(host.layers.isEmpty());
            assertFalse("sentinel must keep BACK inside isolated task", host.activity.isFinishing());
        });
    }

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

    private Delivery pressBack(Host host) throws Exception {
        CountDownLatch focused = new CountDownLatch(1);
        ViewTreeObserver.OnWindowFocusChangeListener listener = hasFocus -> {
            if (hasFocus) focused.countDown();
        };
        try {
            onMain(() -> {
                View decor = host.activity.getWindow().getDecorView();
                decor.getViewTreeObserver().addOnWindowFocusChangeListener(listener);
                if (decor.hasWindowFocus()) focused.countDown();
            });
            assertTrue("test Activity never received window focus", focused.await(10, TimeUnit.SECONDS));
            onMain(() -> {
                assertTrue("do not inject BACK into another task", host.activity.hasWindowFocus());
                assertFalse(host.activity.isDestroyed());
            });
            // The only BACK entry: inject a real key event; never invoke callbacks directly.
            getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            Delivery delivery = host.deliveries.poll(10, TimeUnit.SECONDS);
            assertNotNull("system BACK did not reach production chain", delivery);
            if (delivery.failure != null) throw new AssertionError("BACK action failed", delivery.failure);
            getInstrumentation().waitForIdleSync();
            assertTrue("one system BACK produced multiple deliveries", host.deliveries.isEmpty());
            return delivery;
        } finally {
            onMain(() -> {
                ViewTreeObserver observer = host.activity.getWindow().getDecorView().getViewTreeObserver();
                if (observer.isAlive()) observer.removeOnWindowFocusChangeListener(listener);
            });
        }
    }
}
