package com.mica.browser.proxy;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class ProxySubscriptionNameTest {
    @Test public void fillsNumberingGapWithoutReplacingExistingSubscription() {
        ProxySubscriptionName.Allocator allocator = new ProxySubscriptionName.Allocator();
        assertEquals("Subscription 3", allocator.reserve(3,
                Arrays.asList("Subscription 1", "Subscription 2", "Subscription 4"),
                n -> "Subscription " + n));
    }

    @Test public void concurrentImportsReserveDistinctNamesAgainstSameSnapshot() {
        ProxySubscriptionName.Allocator allocator = new ProxySubscriptionName.Allocator();
        assertEquals("Subscription 1", allocator.reserve(1, Collections.emptyList(), n -> "Subscription " + n));
        assertEquals("Subscription 2", allocator.reserve(1, Collections.emptyList(), n -> "Subscription " + n));
        assertEquals("Subscription 3", allocator.reserve(1, Collections.emptyList(), n -> "Subscription " + n));
    }

    @Test public void concurrentReservationCallsNeverReturnTheSameName() throws Exception {
        ProxySubscriptionName.Allocator allocator = new ProxySubscriptionName.Allocator();
        ExecutorService pool = Executors.newFixedThreadPool(12);
        CountDownLatch start = new CountDownLatch(1);
        Set<String> names = java.util.Collections.synchronizedSet(new HashSet<>());
        @SuppressWarnings("unchecked") Future<String>[] results = new Future[120];
        try {
            for (int i = 0; i < results.length; i++) {
                results[i] = pool.submit(() -> {
                    start.await();
                    return allocator.reserve(1, Collections.emptyList(), n -> "Subscription " + n);
                });
            }
            start.countDown();
            for (Future<String> result : results) assertTrue(names.add(result.get(5, TimeUnit.SECONDS)));
            assertEquals(120, names.size());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test public void honorsLocalizedNamingAndScansPastSeveralCollisions() {
        ProxySubscriptionName.Allocator allocator = new ProxySubscriptionName.Allocator();
        assertEquals("订阅 3", allocator.reserve(1, Arrays.asList("订阅 1", "订阅 2"), n -> "订阅 " + n));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsInvalidOrdinal() {
        new ProxySubscriptionName.Allocator().reserve(0, Collections.emptyList(), n -> "name");
    }
}
