package com.mica.browser.net;

import java.lang.ref.WeakReference;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/** Main-thread owner gate; workers retain only a token and a weak delivery target. */
final class ProxyStartupOwner<T> {
    interface Loader<T> { T load(); }
    interface Delivery<T> {
        void restore(T value);
        void update(T value);
    }
    private static Object latest;
    private final Object token = new Object();
    private final Executor worker;
    private final Executor main;
    private final Delivery<T> delivery;
    private final java.util.function.Consumer<RuntimeException> onFailure;
    private volatile boolean disposed;
    // request/dispose/delivery are main-owner operations; workers never mutate requested.
    private boolean requested;

    ProxyStartupOwner(Executor worker, Executor main, Delivery<T> delivery,
            java.util.function.Consumer<RuntimeException> onFailure) {
        this.worker = worker;
        this.main = main;
        this.delivery = delivery;
        this.onFailure = onFailure;
        synchronized (ProxyStartupOwner.class) { latest = token; }
    }

    boolean current() {
        synchronized (ProxyStartupOwner.class) { return !disposed && latest == token; }
    }

    void dispose() {
        disposed = true;
        synchronized (ProxyStartupOwner.class) { if (latest == token) latest = null; }
    }

    boolean request(Loader<T> loader) {
        if (requested || !current()) return false;
        requested = true;
        WeakReference<ProxyStartupOwner<T>> target = new WeakReference<>(this);
        Executor destination = main;
        java.util.function.Consumer<RuntimeException> failureReporter = onFailure;
        try {
            worker.execute(() -> {
                ProxyStartupOwner<T> before = target.get();
                if (before == null || !before.current()) return;
                before = null;
                final T value;
                try { value = loader.load(); }
                catch (RuntimeException failure) { failureReporter.accept(failure); return; }
                try {
                    destination.execute(() -> {
                        ProxyStartupOwner<T> owner = target.get();
                        if (owner != null && owner.current()) {
                            owner.delivery.restore(value);
                            if (owner.current()) owner.delivery.update(value);
                        }
                    });
                } catch (RejectedExecutionException failure) { failureReporter.accept(failure); }
            });
            return true;
        } catch (RejectedExecutionException failure) {
            failureReporter.accept(failure);
            return false;
        }
    }
}
