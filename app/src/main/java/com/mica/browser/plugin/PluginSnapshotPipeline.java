package com.mica.browser.plugin;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/** Serial-worker snapshot publication with invalidation independent of the store's IO lock. */
final class PluginSnapshotPipeline<T> {
    interface Loader<T> { T load() throws Exception; }
    private final Executor worker;
    private final Executor delivery;
    private final Runnable seed;
    private final Loader<T> loader;
    private final Consumer<Throwable> failure;
    private long generation;
    private boolean seeded;
    private T snapshot;

    PluginSnapshotPipeline(Executor worker, Executor delivery, Runnable seed,
            Loader<T> loader, Consumer<Throwable> failure) {
        this.worker = worker;
        this.delivery = delivery;
        this.seed = seed;
        this.loader = loader;
        this.failure = failure;
    }

    synchronized void invalidate() { generation++; snapshot = null; }
    synchronized T current() { return snapshot; }
    synchronized boolean isCurrent(T expected) { return snapshot != null && snapshot == expected; }

    /** Must be called on the owning UI thread; callbacks contain only weak owner references. */
    void request(Consumer<T> consumer) {
        final long epoch;
        synchronized (this) { epoch = generation; }
        try {
            worker.execute(() -> load(epoch, consumer));
        } catch (RejectedExecutionException rejected) {
            failure.accept(rejected);
        }
    }

    private void load(long epoch, Consumer<T> consumer) {
        try {
            // Only the serial worker touches seeded. Seed is never run on a caller/UI thread.
            if (!seeded) { seed.run(); seeded = true; }
            T value;
            synchronized (this) {
                if (epoch != generation) return;
                value = snapshot;
            }
            if (value == null) {
                value = loader.load();
                synchronized (this) {
                    if (epoch != generation) return;
                    snapshot = value;
                }
            }
            delivery.execute(() -> {
                T ready;
                synchronized (PluginSnapshotPipeline.this) {
                    if (epoch != generation) return;
                    ready = snapshot;
                }
                // Never hold this monitor across tokens/WebView callbacks: tokens.use may
                // hold the token lock while waiting for Store, whose mutation invalidates us.
                if (ready != null) consumer.accept(ready);
            });
        } catch (Exception rejectedOrFailed) {
            failure.accept(rejectedOrFailed);
        }
    }
}
