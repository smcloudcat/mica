package com.mica.browser.app;

import android.test.InstrumentationTestCase;
import com.mica.browser.proxy.ProxySubscriptionName;
import java.util.Arrays;
import java.util.Collections;

/** Runs only the isolated pure name allocator, without starting MicaApp or panel UI. */
@SuppressWarnings("deprecation")
public final class ProxySubscriptionNameDeviceTest extends InstrumentationTestCase {
    public void testNameAllocationDoesNotAliasExistingOrConcurrentImports() {
        ProxySubscriptionName.Allocator allocator = new ProxySubscriptionName.Allocator();
        assertEquals("Subscription 3", allocator.reserve(3,
                Arrays.asList("Subscription 1", "Subscription 2", "Subscription 4"),
                ordinal -> "Subscription " + ordinal));
        assertEquals("Subscription 5", allocator.reserve(3,
                Arrays.asList("Subscription 1", "Subscription 2", "Subscription 4"),
                ordinal -> "Subscription " + ordinal));
    }

    public void testLocalizedNameAllocatorPreservesLocalizedFormat() {
        ProxySubscriptionName.Allocator allocator = new ProxySubscriptionName.Allocator();
        assertEquals("订阅 2", allocator.reserve(1, Collections.singletonList("订阅 1"),
                ordinal -> "订阅 " + ordinal));
    }
}
