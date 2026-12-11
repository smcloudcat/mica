package com.mica.browser.dns;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** Synthetic tasks only: no VPN, routes, Android runtime, or upstream network. */
public class DnsRequestExecutorTest {
    @Test(timeout = 10000) public void saturationDropsWithoutRunningOnReaderAndRecovers() throws Exception {
        DnsRequestExecutor requests = new DnsRequestExecutor(1, 1,
                Executors.defaultThreadFactory());
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch releaseSecond = new CountDownLatch(1);
        CountDownLatch recovered = new CountDownLatch(1);
        AtomicInteger rejectedBody = new AtomicInteger();
        try {
            assertTrue(requests.tryExecute(() -> block(firstStarted, releaseFirst)));
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS));
            assertTrue(requests.tryExecute(() -> block(secondStarted, releaseSecond)));
            assertEquals(2, requests.inFlight());
            assertEquals(1, requests.queued());
            // Deliberately keep the upstream blocked: this call must return without
            // invoking its body or waiting for either latch (no CallerRuns/put).
            assertFalse(requests.tryExecute(rejectedBody::incrementAndGet));
            assertEquals(0, rejectedBody.get());
            assertEquals(2, requests.admitted());
            assertEquals(1, requests.rejected());
            assertEquals(2, requests.inFlight());

            releaseFirst.countDown();
            assertTrue(secondStarted.await(2, TimeUnit.SECONDS));
            assertTrue(requests.tryExecute(recovered::countDown));
            releaseSecond.countDown();
            assertTrue(recovered.await(2, TimeUnit.SECONDS));
        } finally {
            releaseFirst.countDown();
            releaseSecond.countDown();
            requests.shutdownNow();
            assertTrue(requests.executor().awaitTermination(2, TimeUnit.SECONDS));
        }
        assertEquals(0, requests.inFlight());
        assertEquals(0, requests.queued());
        assertEquals(3, requests.admitted());
    }

    @Test(timeout = 10000) public void stopInterruptsActiveDropsQueuedAndRejectsFurtherAdmission() throws Exception {
        DnsRequestExecutor requests = new DnsRequestExecutor(2, 3,
                Executors.defaultThreadFactory());
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger queuedBodies = new AtomicInteger();
        try {
            for (int i = 0; i < 2; i++) {
                assertTrue(requests.tryExecute(() -> block(started, release)));
            }
            assertTrue(started.await(2, TimeUnit.SECONDS));
            for (int i = 0; i < 3; i++) {
                assertTrue(requests.tryExecute(queuedBodies::incrementAndGet));
            }
            assertEquals(5, requests.inFlight());
            assertEquals(3, requests.queued());
            requests.shutdownNow();
            assertTrue(requests.executor().awaitTermination(2, TimeUnit.SECONDS));
            assertEquals(0, queuedBodies.get());
            assertEquals(0, requests.queued());
            assertEquals(0, requests.inFlight());
            assertFalse(requests.tryExecute(queuedBodies::incrementAndGet));
            assertEquals(0, queuedBodies.get());
            assertEquals(5, requests.admitted());
            assertEquals(1, requests.rejected());
            assertEquals(0, requests.inFlight());
            requests.shutdownNow(); // repeated teardown cannot double-release slots
            assertEquals(0, requests.inFlight());
        } finally {
            release.countDown();
            requests.shutdownNow();
            assertTrue(requests.executor().awaitTermination(2, TimeUnit.SECONDS));
        }
    }

    @Test(timeout = 10000) public void sixWorkersStillHaveFiniteBacklog() throws Exception {
        DnsRequestExecutor requests = new DnsRequestExecutor(6, 32,
                Executors.defaultThreadFactory());
        CountDownLatch started = new CountDownLatch(6);
        CountDownLatch release = new CountDownLatch(1);
        try {
            for (int i = 0; i < 6; i++) {
                assertTrue(requests.tryExecute(() -> block(started, release)));
            }
            assertTrue(started.await(2, TimeUnit.SECONDS));
            for (int i = 0; i < 32; i++) assertTrue(requests.tryExecute(() -> { }));
            for (int i = 0; i < 1000; i++) assertFalse(requests.tryExecute(() -> fail("overload ran")));
            assertEquals(38, requests.admitted());
            assertEquals(1000, requests.rejected());
            assertEquals(38, requests.inFlight());
            assertEquals(32, requests.queued());
            requests.shutdownNow();
            assertTrue(requests.executor().awaitTermination(2, TimeUnit.SECONDS));
            assertEquals(0, requests.inFlight());
            assertEquals(0, requests.queued());
        } finally {
            release.countDown();
            requests.shutdownNow();
            assertTrue(requests.executor().awaitTermination(2, TimeUnit.SECONDS));
        }
    }

    @Test(timeout = 10000) public void failingTaskReleasesAdmissionInFinally() throws Exception {
        java.util.concurrent.atomic.AtomicReference<Throwable> uncaught =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.ThreadFactory defaults = Executors.defaultThreadFactory();
        CountDownLatch failureObserved = new CountDownLatch(1);
        DnsRequestExecutor requests = new DnsRequestExecutor(1, 1, body -> {
            Thread thread = defaults.newThread(body);
            thread.setUncaughtExceptionHandler((failed, error) -> {
                uncaught.set(error);
                failureObserved.countDown();
            });
            return thread;
        });
        try {
            assertTrue(requests.tryExecute(() -> { throw new IllegalStateException("injected DNS failure"); }));
            assertTrue(failureObserved.await(2, TimeUnit.SECONDS));
            assertTrue(uncaught.get() instanceof IllegalStateException);
            assertEquals(0, requests.inFlight());
            CountDownLatch recovery = new CountDownLatch(1);
            assertTrue(requests.tryExecute(recovery::countDown));
            assertTrue(recovery.await(2, TimeUnit.SECONDS));
        } finally {
            requests.shutdownNow();
            assertTrue(requests.executor().awaitTermination(2, TimeUnit.SECONDS));
        }
        assertEquals(0, requests.inFlight());
    }

    @Test(timeout = 10000) public void concurrentSubmitAndShutdownReleaseEverySlotOnce() throws Exception {
        DnsRequestExecutor requests = new DnsRequestExecutor(2, 3,
                Executors.defaultThreadFactory());
        java.util.concurrent.ExecutorService racers = Executors.newFixedThreadPool(3);
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch race = new CountDownLatch(1);
        AtomicInteger queuedBodies = new AtomicInteger();
        try {
            for (int i = 0; i < 2; i++) {
                assertTrue(requests.tryExecute(() -> block(started, release)));
            }
            assertTrue(started.await(2, TimeUnit.SECONDS));
            for (int i = 0; i < 3; i++) assertTrue(requests.tryExecute(queuedBodies::incrementAndGet));
            java.util.concurrent.Future<?> submitter = racers.submit(() -> {
                block(new CountDownLatch(0), race);
                for (int i = 0; i < 1000; i++) {
                    requests.tryExecute(() -> { });
                    assertTrue("no negative admission count", requests.inFlight() >= 0);
                    assertTrue("capacity stays bounded", requests.inFlight() <= 5);
                }
            });
            java.util.concurrent.Future<?> stopper1 = racers.submit(() -> {
                block(new CountDownLatch(0), race);
                requests.shutdownNow();
            });
            java.util.concurrent.Future<?> stopper2 = racers.submit(() -> {
                block(new CountDownLatch(0), race);
                requests.shutdownNow();
            });
            race.countDown();
            submitter.get(3, TimeUnit.SECONDS);
            stopper1.get(3, TimeUnit.SECONDS);
            stopper2.get(3, TimeUnit.SECONDS);
            assertTrue(requests.executor().awaitTermination(2, TimeUnit.SECONDS));
            assertEquals(0, queuedBodies.get());
            assertEquals(0, requests.inFlight());
            assertEquals(0, requests.queued());
            assertEquals(1005, requests.admitted() + requests.rejected());
        } finally {
            race.countDown();
            release.countDown();
            requests.shutdownNow();
            racers.shutdownNow();
            assertTrue(requests.executor().awaitTermination(2, TimeUnit.SECONDS));
            assertTrue(racers.awaitTermination(2, TimeUnit.SECONDS));
        }
    }

    private static void block(CountDownLatch started, CountDownLatch release) {
        started.countDown();
        try {
            release.await();
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }
}
