package com.mica.browser.net;

import com.mica.browser.proxy.MihomoCore;
import com.mica.browser.proxy.ProxyBrain;

import org.junit.After;
import org.junit.Test;

import java.lang.reflect.Field;

import static org.junit.Assert.*;

public class ProxyCoordinatorLifecycleTest {
    @After public void tearDown() {
        ProxyBrain.setListener(null);
        MihomoCore.setWatcher(null);
    }

    @Test public void oldListenerCannotClearReplacement() throws Exception {
        ProxyBrain.Listener old = listener();
        ProxyBrain.Listener current = listener();
        ProxyBrain.setListener(old);
        ProxyBrain.setListener(current);
        ProxyBrain.clearListener(old);
        ProxyBrain.clearListener(null);
        assertSame(current, field(ProxyBrain.class, "listener", null));
        ProxyBrain.clearListener(current);
        assertNull(field(ProxyBrain.class, "listener", null));
    }

    @Test public void oldWatcherCannotClearReplacement() throws Exception {
        ProxyCoordinator old = coordinator();
        ProxyCoordinator current = coordinator();
        old.bindCoreWatcher();
        current.bindCoreWatcher();
        Object replacement = field(MihomoCore.class, "watcher", null);
        old.dispose();
        MihomoCore.clearWatcher(null);
        assertSame(replacement, field(MihomoCore.class, "watcher", null));
        current.dispose();
        assertNull(field(MihomoCore.class, "watcher", null));
    }

    @Test public void disposeIsIdempotentAndCannotRebind() throws Exception {
        ProxyCoordinator coordinator = coordinator();
        coordinator.bindCoreWatcher();
        Object first = field(MihomoCore.class, "watcher", null);
        coordinator.bindCoreWatcher();
        assertSame(first, field(MihomoCore.class, "watcher", null));
        coordinator.dispose();
        coordinator.dispose();
        coordinator.bindCoreWatcher();
        coordinator.bindBrain();
        coordinator.autoUpdateSubs();
        coordinator.restore();
        assertNull(field(MihomoCore.class, "watcher", null));
        assertNull(field(ProxyBrain.class, "listener", null));
        assertNull(field(ProxyCoordinator.class, "coreWatcher", coordinator));
    }

    @Test public void disposedWatcherDropsAlreadyCapturedCallbacks() throws Exception {
        ProxyCoordinator coordinator = coordinator();
        coordinator.bindCoreWatcher();
        MihomoCore.Watcher captured = (MihomoCore.Watcher)
                field(MihomoCore.class, "watcher", null);
        coordinator.dispose();
        // A queued callback may already hold the old watcher: none may touch the host.
        captured.onRestarting(1, 700);
        captured.onRestarted(7899);
        captured.onDead("test");
    }

    private static ProxyCoordinator coordinator() {
        return new ProxyCoordinator(null, new ProxyCoordinator.Host() {
            @Override public void toast(String message) { fail("disposed host invoked"); }
            @Override public void onProxyChanged() { fail("disposed host invoked"); }
        });
    }

    private static ProxyBrain.Listener listener() {
        return new ProxyBrain.Listener() {
            @Override public void onAutoSwitch(String from, String to, int ms) {}
            @Override public void onAllDead(String reason) {}
        };
    }

    private static Object field(Class<?> owner, String name, Object instance) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }
}
