package cn.czzu.mica;

import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import static org.junit.Assert.*;

public class DownloadGateTest {
    @Test public void rateGateRejectsInvalidLimitsAndChunkSizes() throws Exception {
        DownloadGate gate = new DownloadGate();
        for (int invalid : new int[]{-1, 1, 64, 16385}) {
            try { gate.set(invalid); fail("accepted limit " + invalid); } catch (IllegalArgumentException expected) {}
        }
        for (int valid : DownloadGate.RATES) gate.set(valid);
        gate.set(0);
        gate.take(16384, () -> false);
        gate.set(128);
        assertThrows(IllegalArgumentException.class, () -> gate.take(-1, () -> false));
        assertThrows(IllegalArgumentException.class, () -> gate.take(16385, () -> false));
    }

    @Test public void gatePacesChunksAtTheConfiguredRate() throws Exception {
        DownloadGate gate = new DownloadGate();
        gate.set(128); // 128 KiB/s: each 16 KiB chunk waits about 125 ms.
        long start = System.nanoTime();
        gate.take(16384, () -> false);
        gate.take(16384, () -> false);
        long elapsed = (System.nanoTime() - start) / 1_000_000L;
        assertTrue("expected throttling, took " + elapsed + "ms", elapsed >= 180);
        assertTrue("unexpected stall, took " + elapsed + "ms", elapsed < 5000);
        gate.set(0);
        gate.take(16384, () -> false);
    }

    @Test public void cancelledWaitersStopPromptly() throws Exception {
        DownloadGate gate = new DownloadGate();
        gate.set(128);
        long start = System.nanoTime();
        try {
            gate.take(16384, () -> true);
            fail("cancelled chunk was accepted");
        } catch (InterruptedIOException expected) {}
        long elapsed = (System.nanoTime() - start) / 1_000_000L;
        assertTrue("cancellation waited " + elapsed + "ms", elapsed < 2000);
    }

    @Test public void interruptingAWaitingThreadCancelsTheChunk() throws Exception {
        DownloadGate gate = new DownloadGate();
        gate.set(128);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try { gate.take(16384, () -> false); }
            catch (Throwable error) { failure.set(error); }
        });
        worker.start();
        Thread.sleep(30);
        worker.interrupt();
        worker.join(2000);
        assertFalse("worker should stop promptly", worker.isAlive());
        assertTrue(String.valueOf(failure.get()), failure.get() instanceof InterruptedIOException);
    }

    @Test public void batchCommandsMapToEligibleStatuses() {
        for (String command : new String[]{"pause", "resume", "retry", "removeCompleted"})
            assertTrue(command, DownloadGate.supports(command));
        for (String command : new String[]{"", "cancel", "remove", "pauseAll"})
            assertFalse(command, DownloadGate.supports(command));
        assertTrue(DownloadGate.eligible("pause", "queued"));
        assertTrue(DownloadGate.eligible("pause", "downloading"));
        assertFalse(DownloadGate.eligible("pause", "paused"));
        assertFalse(DownloadGate.eligible("pause", "failed"));
        assertTrue(DownloadGate.eligible("resume", "paused"));
        assertFalse(DownloadGate.eligible("resume", "failed"));
        assertTrue(DownloadGate.eligible("retry", "failed"));
        assertFalse(DownloadGate.eligible("retry", "queued"));
        assertTrue(DownloadGate.eligible("removeCompleted", "completed"));
        assertFalse(DownloadGate.eligible("removeCompleted", "failed"));
        for (String status : new String[]{"queued", "downloading", "paused", "failed", "completed", null})
            assertFalse(DownloadGate.eligible("unknown", status));
    }
}
