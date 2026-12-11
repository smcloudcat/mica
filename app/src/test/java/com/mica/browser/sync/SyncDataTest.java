package com.mica.browser.sync;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

/** Invalid input must be rejected before any Android preferences/database access. */
public class SyncDataTest {
    @Test public void remoteSwitchNeverActivatesLocallyDisabledPlugin() {
        assertFalse(SyncData.importedPluginEnabled(true, false));
        assertTrue(SyncData.importedPluginEnabled(true, true));
        assertFalse(SyncData.importedPluginEnabled(false, true));
        assertFalse(SyncData.importedPluginEnabled(false, false));
    }

    @Test public void rejectsMalformedInputBeforeOpeningStores() throws Exception {
        for (byte[] input : new byte[][] {null, new byte[0], "{}".getBytes(StandardCharsets.UTF_8),
                "{\"schema\":1,\"version\":2,\"bookmarks\":[],\"settings\":{},\"plugins\":{}}".getBytes(StandardCharsets.UTF_8),
                "{\"schema\":1,\"version\":1,\"bookmarks\":[],\"settings\":{\"js\":true},\"plugins\":{}}".getBytes(StandardCharsets.UTF_8)}) {
            try { SyncData.importData(null, input); fail("Invalid input accepted"); }
            catch (IllegalArgumentException expected) { }
        }
    }
}
