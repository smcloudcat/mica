package com.mica.browser.vpn;

import org.junit.After;
import org.junit.Test;

import static org.junit.Assert.*;

public class TunConfigTest {
    @After public void reset() {
        TunState.update(TunState.Status.STOPPED, 0, "");
    }

    @Test public void usesTheActualMixedPortAndStandardUdp() {
        String yaml = new TunConfig(32741).yaml();
        assertTrue(yaml.contains("  port: 32741\n"));
        assertTrue(yaml.contains("  address: 127.0.0.1\n"));
        assertTrue(yaml.contains("  udp: udp\n"));
        assertFalse(yaml.contains("udp: tcp"));
        assertFalse(yaml.contains("mapdns"));
        assertTrue(yaml.contains("  ipv4: " + TunConfig.IPV4));
        assertTrue(yaml.contains("  ipv6: '" + TunConfig.IPV6 + "'"));
        assertEquals("223.5.5.5", TunConfig.DNS);
    }

    @Test public void rejectsPortsThatCannotBelongToRunningCore() {
        for (int port : new int[]{-1, 0, 65536, Integer.MAX_VALUE}) {
            try {
                new TunConfig(port);
                fail("Accepted invalid port " + port);
            } catch (IllegalArgumentException expected) {
                assertNotNull(expected.getMessage());
            }
        }
        assertEquals(1, new TunConfig(1).socksPort);
        assertEquals(65535, new TunConfig(65535).socksPort);
    }

    @Test public void onlyNativeReadyStateAdvertisesRunning() {
        for (TunState.Status status : TunState.Status.values()) {
            TunState.update(status, 31234, "test");
            assertEquals(status == TunState.Status.RUNNING, TunState.running);
            assertEquals(status == TunState.Status.RUNNING ? 31234 : 0, TunState.socksPort);
            assertEquals(status, TunState.status);
            assertEquals(status == TunState.Status.STARTING || status == TunState.Status.RUNNING
                    || status == TunState.Status.STOPPING, TunState.isActive());
        }
        TunState.update(TunState.Status.FAILED, 31234, "native unavailable");
        assertFalse(TunState.running);
        assertEquals("native unavailable", TunState.lastError);
    }

    @Test public void stopsForCoreDeathPortChangeOrRestart() {
        assertTrue(TunState.coreMatches(true, 7899, 7899, 0, 0));
        assertFalse(TunState.coreMatches(false, 7899, 7899, 0, 0));
        assertFalse(TunState.coreMatches(true, 7900, 7899, 0, 0));
        assertFalse(TunState.coreMatches(true, 7899, 7899, 1, 0));
        assertFalse(TunState.coreMatches(true, 0, 0, 0, 0));
        assertFalse(TunState.coreMatches(true, 7899, 7899, 0x1_0000_0000L, 0));
        assertTrue(TunState.coreMatches(true, 7899, 7899, Long.MAX_VALUE, Long.MAX_VALUE));
    }

    @Test public void logsAreBoundedAndReturnedAsCopies() {
        for (int i = 0; i < 100; i++) TunState.update(TunState.Status.STARTING, 0, "" + i);
        assertEquals(40, TunState.logs().size());
        TunState.logs().clear();
        assertEquals(40, TunState.logs().size());
    }
}
