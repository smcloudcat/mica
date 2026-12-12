package com.mica.browser.proxy;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Production single-flight dispatcher. No Android objects, storage or callback-thread fallback. */
final class SubscriptionUpdateRunner<R> {
    private final Executor worker;
    private final Executor main;
    private final Supplier<R> busyResult;
    private final Function<RuntimeException, R> failureResult;
    private final Consumer<RuntimeException> log;
    private final AtomicBoolean busy = new AtomicBoolean();

    SubscriptionUpdateRunner(Executor worker, Executor main, Supplier<R> busyResult,
            Function<RuntimeException, R> failureResult, Consumer<RuntimeException> log) {
        this.worker = worker;
        this.main = main;
        this.busyResult = busyResult;
        this.failureResult = failureResult;
        this.log = log;
    }

    boolean busy() { return busy.get(); }

    void submit(Supplier<R> operation, Consumer<R> callback) {
        if (!busy.compareAndSet(false, true)) {
            deliver(busyResult.get(), callback);
            return;
        }
        try {
            worker.execute(() -> {
                R result;
                try {
                    result = operation.get();
                } catch (RuntimeException error) {
                    log.accept(error);
                    result = failureResult.apply(error);
                } finally {
                    busy.set(false);
                }
                deliver(result, callback);
            });
        } catch (RejectedExecutionException error) {
            busy.set(false);
            log.accept(error);
            deliver(failureResult.apply(error), callback);
        }
    }

    private void deliver(R result, Consumer<R> callback) {
        if (callback == null) return;
        try {
            main.execute(() -> callback.accept(result));
        } catch (RejectedExecutionException error) {
            // Never run UI callbacks on a caller/worker after a rejected main dispatch.
            log.accept(error);
        }
    }
}
