package com.mica.browser.proxy;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * Guards controller submission and publication with the captured routing intent.
 * The main executor must enqueue onto the main thread, never run inline. Controller
 * submission must be non-blocking; already submitted controller work is not revoked.
 * This helper performs no IO and does not depend on Android or WebView.
 */
public final class RoutingDispatch {
    public interface Controller { void submit(Runnable completion); }

    private final RoutingEpoch epoch;
    private final Executor main;
    private final Consumer<RuntimeException> log;

    public RoutingDispatch(RoutingEpoch epoch, Executor main, Consumer<RuntimeException> log) {
        this.epoch = epoch;
        this.main = main;
        this.log = log;
    }

    public void submit(long token, Controller controller, Runnable publish, Runnable cancelled) {
        // Preserve the atomic submission boundary against begin(); do not add IO here.
        if (!epoch.commit(token, () -> controller.submit(() -> deliver(token, publish, cancelled))))
            deliver(token, null, cancelled);
    }

    private void deliver(long token, Runnable publish, Runnable cancelled) {
        try {
            main.execute(() -> {
                // Recheck after main-queue delay, not only at controller completion.
                if (publish == null || !epoch.commit(token, publish)) cancelled.run();
            });
        } catch (RejectedExecutionException rejected) {
            // Never fall back to a worker/caller for UI publication or cancellation.
            log.accept(rejected);
        }
    }
}
