package com.mica.browser.plugin;

import org.junit.Test;
import java.io.UncheckedIOException;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public final class BuiltinSeedPipelineTest {
    @Test public void failedCheckedSeedDoesNotLoadOrDeliverAndNextRequestRetries() {
        AtomicInteger seeds = new AtomicInteger(), loads = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger(), deliveries = new AtomicInteger();
        PluginSnapshotPipeline<String> pipeline = new PluginSnapshotPipeline<>(Runnable::run, Runnable::run,
                () -> {
                    if (seeds.incrementAndGet() == 1)
                        throw new UncheckedIOException(new IOException("synthetic seed failure"));
                }, () -> { loads.incrementAndGet(); return "complete"; }, failure -> errors.incrementAndGet());
        pipeline.request(value -> deliveries.incrementAndGet());
        assertEquals(1, errors.get());
        assertEquals(0, loads.get());
        assertEquals(0, deliveries.get());
        assertNull(pipeline.current());
        pipeline.request(value -> { assertEquals("complete", value); deliveries.incrementAndGet(); });
        assertEquals(2, seeds.get());
        assertEquals(1, loads.get());
        assertEquals(1, deliveries.get());
        pipeline.request(value -> deliveries.incrementAndGet());
        assertEquals(2, seeds.get());
        assertEquals(2, deliveries.get());
    }
}
