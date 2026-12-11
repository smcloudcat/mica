package com.mica.browser.app;

import android.test.InstrumentationTestCase;

import com.mica.browser.proxy.MihomoCore;
import com.mica.browser.proxy.ProxyBrain;

import java.lang.reflect.Field;

/** Real Android static-owner tests; never starts a core, VPN, or watchdog. */
@SuppressWarnings("deprecation")
public final class ProxyLifecycleDeviceTest extends InstrumentationTestCase {
    private ProxyBrain.Listener previousListener;
    private MihomoCore.Watcher previousWatcher;

    @Override protected void setUp() throws Exception {
        super.setUp();
        previousListener = (ProxyBrain.Listener) current(ProxyBrain.class, "listener");
        previousWatcher = (MihomoCore.Watcher) current(MihomoCore.class, "watcher");
    }

    @Override protected void tearDown() throws Exception {
        try {
            ProxyBrain.setListener(previousListener);
            MihomoCore.setWatcher(previousWatcher);
        } finally {
            super.tearDown();
        }
    }

    public void testClearListenerRequiresCurrentIdentity() throws Exception {
        ProxyBrain.Listener oldOwner = listener();
        ProxyBrain.Listener newOwner = listener();
        ProxyBrain.setListener(oldOwner);
        ProxyBrain.setListener(newOwner);
        ProxyBrain.clearListener(oldOwner);
        assertSame(newOwner, current(ProxyBrain.class, "listener"));
        ProxyBrain.clearListener(null);
        assertSame(newOwner, current(ProxyBrain.class, "listener"));
        ProxyBrain.clearListener(newOwner);
        assertNull(current(ProxyBrain.class, "listener"));
        ProxyBrain.clearListener(newOwner);
        assertNull(current(ProxyBrain.class, "listener"));
    }

    public void testClearWatcherRequiresCurrentIdentity() throws Exception {
        MihomoCore.Watcher oldOwner = watcher();
        MihomoCore.Watcher newOwner = watcher();
        MihomoCore.setWatcher(oldOwner);
        MihomoCore.setWatcher(newOwner);
        MihomoCore.clearWatcher(oldOwner);
        assertSame(newOwner, current(MihomoCore.class, "watcher"));
        MihomoCore.clearWatcher(null);
        assertSame(newOwner, current(MihomoCore.class, "watcher"));
        MihomoCore.clearWatcher(newOwner);
        assertNull(current(MihomoCore.class, "watcher"));
        MihomoCore.clearWatcher(newOwner);
        assertNull(current(MihomoCore.class, "watcher"));
    }

    public void testDevToolsReleaseRequiresCurrentPage() throws Throwable {
        getInstrumentation().runOnMainSync(() -> {
            android.webkit.WebView previous = com.mica.browser.devtools.DevTools.currentWeb();
            android.webkit.WebView old = new android.webkit.WebView(getInstrumentation().getTargetContext());
            android.webkit.WebView current = new android.webkit.WebView(getInstrumentation().getTargetContext());
            try {
                com.mica.browser.devtools.DevTools.setCurrent(current);
                com.mica.browser.devtools.DevTools.release(old);
                assertSame(current, com.mica.browser.devtools.DevTools.currentWeb());
                com.mica.browser.devtools.DevTools.release(current);
                assertNull(com.mica.browser.devtools.DevTools.currentWeb());
                assertEquals("", com.mica.browser.devtools.DevTools.currentUrl());
            } finally {
                com.mica.browser.devtools.DevTools.setCurrent(previous);
                old.destroy();
                current.destroy();
            }
        });
    }

    private static ProxyBrain.Listener listener() {
        return new ProxyBrain.Listener() {
            @Override public void onAutoSwitch(String from, String to, int ms) {
                fail("owner test must not receive proxy callbacks");
            }
            @Override public void onAllDead(String reason) {
                fail("owner test must not receive proxy callbacks");
            }
        };
    }

    private static MihomoCore.Watcher watcher() {
        return new MihomoCore.Watcher() {
            @Override public void onRestarting(int attempt, long delayMs) {
                fail("owner test must not receive core callbacks");
            }
            @Override public void onRestarted(int newPort) {
                fail("owner test must not receive core callbacks");
            }
            @Override public void onDead(String reason) {
                fail("owner test must not receive core callbacks");
            }
        };
    }

    private static Object current(Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }
}
