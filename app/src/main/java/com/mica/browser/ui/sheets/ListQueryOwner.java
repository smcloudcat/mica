package com.mica.browser.ui.sheets;

import com.mica.browser.app.Logs;

import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One list panel's main-thread owner; workers never access Views or an Activity. */
final class ListQueryOwner<T> {
    interface Source<T> { T query(String filter); }

    private final Executor worker;
    private final Executor main;
    private final Source<T> source;
    private BooleanSupplier visible;
    private Consumer<T> render;
    private Consumer<RuntimeException> failure;
    private final ArrayDeque<Runnable> mutations = new ArrayDeque<>();
    private boolean closed;
    private long generation;
    private String filter;
    private boolean pending;
    private boolean scheduled;

    ListQueryOwner(Executor worker, Executor main, Source<T> source,
            BooleanSupplier visible, Consumer<T> render, Consumer<RuntimeException> failure) {
        this.worker = worker;
        this.main = main;
        this.source = source;
        this.visible = visible;
        this.render = render;
        this.failure = failure;
    }

    synchronized boolean isActive() {
        if (closed) return false;
        if (!visible.getAsBoolean()) {
            close();
            return false;
        }
        return true;
    }

    synchronized void query(String value) {
        if (!isActive()) return;
        filter = value;
        generation++;
        pending = true;
        schedule();
    }

    /** Accepted mutations finish even if the panel closes; only their UI result is cancelled. */
    synchronized void mutate(Runnable mutation) {
        if (!isActive()) return;
        if (mutations.size() >= 32) {
            failure.accept(new RejectedExecutionException("Too many pending list mutations"));
            return;
        }
        mutations.addLast(mutation);
        generation++;
        pending = true;
        schedule();
    }

    /** At most one drain is queued/running per panel; filter changes replace one pending slot. */
    private void schedule() {
        if (scheduled) return;
        scheduled = true;
        try {
            worker.execute(this::drain);
        } catch (RejectedExecutionException error) {
            scheduled = false;
            pending = false;
            mutations.clear(); // These operations were not accepted by the executor.
            if (isActive()) failure.accept(error);
        }
    }

    private void drain() {
        while (true) {
            Runnable mutation;
            long request;
            String requestedFilter;
            synchronized (this) {
                mutation = mutations.pollFirst();
                if (mutation == null && (!pending || closed)) {
                    scheduled = false;
                    return;
                }
                request = generation;
                requestedFilter = filter;
                if (mutation == null) pending = false;
            }
            try {
                if (mutation != null) {
                    mutation.run();
                    continue;
                }
                T result = source.query(requestedFilter);
                deliver(request, () -> render.accept(result));
            } catch (RuntimeException error) {
                deliver(request, () -> failure.accept(error));
            }
        }
    }

    private void deliver(long request, Runnable callback) {
        try {
            main.execute(() -> {
                synchronized (ListQueryOwner.this) {
                    if (request == generation && isActive()) callback.run();
                }
            });
        } catch (RejectedExecutionException error) {
            // No fallback dispatch to the same rejecting executor, and never invoke UI here.
            close();
            Logs.w("list", "List result delivery rejected", error);
        }
    }

    synchronized void close() {
        closed = true;
        generation++;
        pending = false;
        visible = null;
        render = null;
        failure = null;
    }
}
