package com.mica.browser.ui.sheets;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** FIFO mutations use a shared serial worker. Closing releases UI, never rolls back accepted IO. */
final class ProxyPanelMutation {
    interface Write { void run() throws Exception; }
    private final Executor worker, main;
    private final Consumer<Exception> log;
    private final Map<Long, Consumer<Exception>> results = new HashMap<>();
    private BooleanSupplier visible;
    private long next;
    private boolean closed;

    ProxyPanelMutation(Executor worker, Executor main, BooleanSupplier visible, Consumer<Exception> log) {
        this.worker = worker; this.main = main; this.visible = visible; this.log = log;
    }

    synchronized boolean submit(Write write, Consumer<Exception> result) {
        if (closed) return false;
        if (!visible.getAsBoolean()) { close(); return false; }
        long id = ++next;
        results.put(id, result);
        try {
            worker.execute(() -> {
                Exception error = null;
                try { write.run(); } catch (Exception failure) { error = failure; }
                deliver(id, error);
            });
        } catch (RuntimeException rejected) {
            deliver(id, rejected);
        }
        return true;
    }

    private void deliver(long id, Exception error) {
        if (error != null) log.accept(error);
        try {
            main.execute(() -> {
                synchronized (ProxyPanelMutation.this) {
                    Consumer<Exception> result = results.remove(id);
                    if (closed || result == null) return;
                    if (!visible.getAsBoolean()) { close(); return; }
                    result.accept(error);
                }
            });
        } catch (RuntimeException rejected) {
            log.accept(rejected);
            close(); // Never fall back to invoking UI on the worker.
        }
    }

    synchronized void close() {
        closed = true;
        visible = null;
        results.clear();
    }
}
