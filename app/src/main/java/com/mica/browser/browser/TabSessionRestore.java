package com.mica.browser.browser;

import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Cancellable storage read. Only immutable snapshots cross the worker/UI boundary. */
public final class TabSessionRestore {
    public interface Reader { TabSnapshot read() throws Exception; }
    public interface Callback { void complete(TabSnapshot snapshot, Exception error); }

    public static final class Request {
        private Callback callback;
        private Request(Callback callback) { this.callback = callback; }
        /** Releases Activity/UI captures even if a SQLite read is still in flight. */
        public synchronized void cancel() { callback = null; }
        private synchronized boolean active() { return callback != null; }
        private void deliver(TabSnapshot snapshot, Exception error, BooleanSupplier currentOwner) {
            Callback target;
            synchronized (this) {
                target = callback;
                callback = null;
            }
            if (target != null && currentOwner.getAsBoolean()) target.complete(snapshot, error);
        }
    }

    private TabSessionRestore() {}

    public static Request start(Executor worker, Executor ui, Reader reader,
            Supplier<TabSnapshot> pending, BooleanSupplier currentOwner, Callback callback) {
        Request request = new Request(callback);
        try {
            worker.execute(() -> {
                if (!request.active() || !currentOwner.getAsBoolean()) {
                    request.cancel();
                    return;
                }
                TabSnapshot snapshot = null;
                Exception failure = null;
                // Keep the fallback committed-only: an optimistic pending save can still fail.
                try { snapshot = reader.read(); }
                catch (Exception error) { failure = error; }
                final TabSnapshot loaded = snapshot;
                final Exception error = failure;
                post(ui, request, () -> {
                    // A newer save may arrive after SQLite was read, but before UI delivery.
                    TabSnapshot latest = pending.get();
                    request.deliver(latest != null ? latest : loaded,
                            latest != null ? null : error, currentOwner);
                });
            });
        } catch (RuntimeException rejected) {
            post(ui, request, () -> request.deliver(null, rejected, currentOwner));
        }
        return request;
    }

    private static void post(Executor ui, Request request, Runnable delivery) {
        try { ui.execute(delivery); }
        catch (RuntimeException rejected) {
            // No UI task owns the result. Drop captures instead of retaining a dead Activity.
            request.cancel();
        }
    }
}
