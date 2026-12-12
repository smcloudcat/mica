package com.mica.browser.ui.sheets;

import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Per-panel background request ownership. No Android references are held statically. */
final class ProxyPanelQuery<T> {
    private final Executor worker;
    private final Executor main;
    private BooleanSupplier visible;
    private Consumer<T> render;
    private Consumer<Exception> failure;
    private long generation;
    private boolean closed;

    ProxyPanelQuery(Executor worker, Executor main, BooleanSupplier visible,
            Consumer<T> render, Consumer<Exception> failure) {
        this.worker = worker;
        this.main = main;
        this.visible = visible;
        this.render = render;
        this.failure = failure;
    }

    void load(Callable<T> source) {
        final long request;
        synchronized (this) {
            if (!active()) return;
            request = ++generation;
        }
        try {
            worker.execute(() -> {
                synchronized (this) { if (closed || request != generation) return; }
                try {
                    T result = source.call();
                    deliver(request, result, null);
                } catch (Exception error) {
                    deliver(request, null, error);
                }
            });
        } catch (RuntimeException error) {
            deliver(request, null, error);
        }
    }

    private void deliver(long request, T result, Exception error) {
        try {
            main.execute(() -> {
                synchronized (ProxyPanelQuery.this) {
                    if (request != generation || !active()) return;
                    if (error == null) render.accept(result);
                    else failure.accept(error);
                }
            });
        } catch (RuntimeException rejected) {
            close(); // Never call UI on the worker when main dispatch is rejected.
        }
    }

    private boolean active() {
        if (closed) return false;
        if (!visible.getAsBoolean()) { close(); return false; }
        return true;
    }

    synchronized void close() {
        closed = true;
        generation++;
        visible = null;
        render = null;
        failure = null;
    }
}
