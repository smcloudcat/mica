package com.mica.browser.ui.sheets;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One settings panel. Only source (application context) is used by workers. */
final class SettingsHistoryOwner {
    interface Source { int count(); void clear(); }
    interface Render { void accept(int count, boolean cleared); }
    private final Executor worker, main;
    private final Source source;
    private final Consumer<RuntimeException> dispatchFailure;
    private BooleanSupplier visible;
    private Render render;
    private Consumer<RuntimeException> failure;
    private boolean closed, clearing;
    private long generation;

    SettingsHistoryOwner(Executor worker, Executor main, Source source,
            BooleanSupplier visible, Render render, Consumer<RuntimeException> failure,
            Consumer<RuntimeException> dispatchFailure) {
        this.worker = worker; this.main = main; this.source = source;
        this.visible = visible; this.render = render; this.failure = failure;
        this.dispatchFailure = dispatchFailure;
    }

    synchronized boolean isActive() {
        if (closed) return false;
        if (!visible.getAsBoolean()) { close(); return false; }
        return true;
    }
    synchronized void refresh() { submit(false); }
    synchronized void clear() { submit(true); }

    private void submit(boolean clear) {
        if (!isActive() || clearing) return;
        long request = ++generation;
        clearing = clear;
        try {
            worker.execute(() -> {
                int count = 0;
                RuntimeException error = null;
                try {
                    // Once accepted, a destructive operation finishes even after panel teardown.
                    if (clear) source.clear();
                    count = source.count();
                } catch (RuntimeException problem) { error = problem; }
                deliver(request, count, clear, error);
            });
        } catch (RejectedExecutionException error) {
            clearing = false;
            if (isActive()) failure.accept(error);
        }
    }

    private void deliver(long request, int count, boolean clear, RuntimeException error) {
        try {
            main.execute(() -> {
                synchronized (SettingsHistoryOwner.this) {
                    if (request != generation || !isActive()) return;
                    clearing = false;
                    if (error == null) render.accept(count, clear);
                    else failure.accept(error);
                }
            });
        } catch (RejectedExecutionException rejected) {
            // Logging only; no caller-runs UI or redispatch to a rejected executor.
            close();
            dispatchFailure.accept(rejected);
        }
    }

    synchronized void close() {
        closed = true; generation++;
        visible = null; render = null; failure = null;
    }
}
