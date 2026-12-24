package cn.czzu.mica;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class MicaDownloadsTest {
    @Test public void restartResetsSamplingBaselineBeforeBytesRewind() {
        MicaDownloads.Item item = new MicaDownloads.Item();
        item.bytes.set(8L * 1024 * 1024);
        item.speed = 2048;
        MicaDownloads.resetSampling(item, 1000L);
        assertEquals(8L * 1024 * 1024, item.lastBytes);
        assertEquals(1000L, item.lastSample);
        assertEquals(0L, item.speed);
        // A retry that cannot resume rewinds bytes to zero; the first sample must not go negative.
        item.bytes.set(0);
        MicaDownloads.resetSampling(item, 2000L);
        assertEquals(0L, MicaDownloads.speed(item.bytes.get(), item.lastBytes, 600L));
        assertEquals(0L, MicaDownloads.speed(512L, 1024L, 500L));
        assertEquals(1024L, MicaDownloads.speed(1024L, 512L, 500L));
        assertEquals(512000L, MicaDownloads.speed(1024L, 512L, 0L));
    }
}
