package com.mica.browser.dns;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Bounded DNS admission; overload is dropped, never run on the TUN reader. */
final class DnsRequestExecutor {
    private final ThreadPoolExecutor executor;
    private final Semaphore slots;
    private final int capacity;
    private final AtomicLong admitted = new AtomicLong();
    private final AtomicLong rejected = new AtomicLong();

    DnsRequestExecutor(int workers, int queueCapacity, ThreadFactory factory) {
        if (workers <= 0 || queueCapacity <= 0 || workers > Integer.MAX_VALUE - queueCapacity) {
            throw new IllegalArgumentException("Invalid DNS executor capacity");
        }
        capacity = workers + queueCapacity;
        slots = new Semaphore(capacity);
        executor = new ThreadPoolExecutor(workers, workers, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity), factory,
                new ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * Nonblocking capacity admission with no caller-runs fallback. A false result
     * counts as rejected both for saturation and for an executor already stopping.
     */
    boolean tryExecute(Runnable command) {
        if (!slots.tryAcquire()) {
            rejected.incrementAndGet();
            return false;
        }
        Request request = new Request(command);
        try {
            executor.execute(request);
            admitted.incrementAndGet();
            return true;
        } catch (RejectedExecutionException overloadOrStop) {
            request.release();
            rejected.incrementAndGet();
            return false;
        } catch (RuntimeException | Error failure) {
            request.release();
            throw failure;
        }
    }

    void shutdownNow() {
        // ThreadPoolExecutor never runs or completes the tasks it drains. Release
        // their admission slots explicitly; running requests release in finally.
        List<Runnable> discarded = executor.shutdownNow();
        for (Runnable task : discarded) ((Request) task).release();
    }

    ExecutorService executor() { return executor; }

    // Independently sampled diagnostics, NOT a mutually consistent atomic snapshot.
    // admitted includes accepted requests later discarded by shutdown; rejected
    // includes submissions racing with shutdown. inFlight includes reserved slots
    // while execute is in progress as well as queued/running requests.
    long admitted() { return admitted.get(); }
    long rejected() { return rejected.get(); }
    int inFlight() { return capacity - slots.availablePermits(); }
    int queued() { return executor.getQueue().size(); }

    private final class Request implements Runnable {
        private final Runnable command;
        private final AtomicBoolean released = new AtomicBoolean();

        Request(Runnable command) { this.command = command; }

        @Override public void run() {
            try { command.run(); }
            finally { release(); }
        }

        void release() {
            if (released.compareAndSet(false, true)) slots.release();
        }
    }
}
