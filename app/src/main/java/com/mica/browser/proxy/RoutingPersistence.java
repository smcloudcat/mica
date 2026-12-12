package com.mica.browser.proxy;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/** Requires a serial background worker and a main-thread dispatcher; neither may run inline. */
public final class RoutingPersistence {
    public interface Write { void run() throws Exception; }
    public interface Result { void done(boolean ok, String error); }
    private final RoutingEpoch epoch;
    private final Executor worker;
    private final Executor main;
    private final Consumer<RuntimeException> log;

    public RoutingPersistence(RoutingEpoch epoch, Executor worker, Executor main,
            Consumer<RuntimeException> log) {
        this.epoch = epoch;
        this.worker = worker;
        this.main = main;
        this.log = log;
    }

    public void submit(long token, Write write, Result result) {
        try {
            worker.execute(() -> {
                if (!epoch.isCurrent(token)) { deliver(token, false, "Routing request superseded", result); return; }
                // Entry into the synchronous write is the storage submission boundary.
                // Do not hold the routing lock across IO: begin() must remain non-blocking.
                // The worker must be serial so a newer queued selection eventually wins.
                String error = "";
                try { write.run(); }
                catch (Exception failure) { error = "Proxy applied but selection not saved: " + failure; }
                deliver(token, error.isEmpty(), error, result);
            });
        } catch (RejectedExecutionException rejected) {
            deliver(token, false, "Proxy applied but selection not saved: " + rejected, result);
        }
    }

    private void deliver(long token, boolean ok, String error, Result result) {
        try {
            main.execute(() -> {
                if (!epoch.commit(token, () -> result.done(ok, error)))
                    result.done(false, "Routing request superseded");
            });
        } catch (RejectedExecutionException rejected) {
            // Never invoke UI consumers on a worker when the main dispatcher is unavailable.
            log.accept(rejected);
        }
    }
}
