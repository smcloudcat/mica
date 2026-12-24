package cn.czzu.mica;

import org.junit.Test;
import static org.junit.Assert.*;

public class PageSaveTest {
    private static final long MIB = 1024L * 1024L;

    @Test public void screenshotBoundsCoverSidesPixelsAndMemory() {
        assertTrue(PageSave.fits(1, 1, 32 * MIB));
        assertTrue(PageSave.fits(8192, 1464, 64 * MIB));
        assertTrue(PageSave.fits(4000, 3000, 64 * MIB));
        assertTrue(PageSave.fits(390, 844, 32 * MIB));
        assertTrue(PageSave.fits(4000, 3000, 64_777_216L));
        assertTrue(PageSave.fits(8192, 1464, 64_749_568L));
    }

    @Test public void screenshotBoundsRejectOverflowAndTightMemory() {
        assertFalse(PageSave.fits(0, 10, Long.MAX_VALUE));
        assertFalse(PageSave.fits(10, 0, Long.MAX_VALUE));
        assertFalse(PageSave.fits(-1, 10, Long.MAX_VALUE));
        assertFalse(PageSave.fits(10, -1, Long.MAX_VALUE));
        assertFalse(PageSave.fits(8193, 10, Long.MAX_VALUE));
        assertFalse(PageSave.fits(10, 30001, Long.MAX_VALUE));
        assertFalse(PageSave.fits(4000, 3001, Long.MAX_VALUE));
        assertFalse(PageSave.fits(8192, 1465, Long.MAX_VALUE));
        assertFalse(PageSave.fits(4000, 3000, 64_777_216L - 1));
        assertFalse(PageSave.fits(8192, 1464, 64_749_568L - 1));
        assertFalse(PageSave.fits(8192, 30000, Long.MAX_VALUE));
    }
}
