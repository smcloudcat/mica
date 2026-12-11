package com.mica.browser.browser;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class TabMemoryReclaimPolicyTest {
    @Test public void onlySubstantialPressureTriggersReclamation() {
        for (int level : new int[]{-1, 0, 5, 20, 21, 39}) {
            assertFalse("Not pressure: " + level, TabMemoryReclaimPolicy.shouldReclaim(level));
        }
        for (int level : new int[]{10, 15, 40, 60, 80}) {
            assertTrue("Pressure: " + level, TabMemoryReclaimPolicy.shouldReclaim(level));
        }
    }

    @Test public void onlyOrdinaryBackgroundEmptyNativeHomeIsCandidate() {
        assertTrue(candidate(false, false, true, "", false, false));
        assertFalse(candidate(true, false, true, "", false, false));
        assertFalse(candidate(false, true, true, "", false, false));
        assertFalse(candidate(false, false, false, "", false, false));
        assertFalse(candidate(false, false, true, null, false, false));
        assertFalse(candidate(false, false, true, "", true, false));
        assertFalse(candidate(false, false, true, "", false, true));
    }

    @Test public void urlsNeverOptDocumentsIntoReclamationEvenWhenHomeFlagIsStale() {
        for (String url : new String[]{"https://example.test/", "http://example.test/",
                "about:blank", "about:home", "mica://home", "data:text/html,form", " "}) {
            assertFalse(url, candidate(false, false, true, url, false, false));
        }
    }

    @Test public void anyDocumentOrHistoryProtectsHomeIncludingPriorPostAndForms() {
        assertTrue(TabMemoryReclaimPolicy.hasEmptyWebState(null, null, 0));
        assertTrue(TabMemoryReclaimPolicy.hasEmptyWebState("", "", 0));
        assertFalse(TabMemoryReclaimPolicy.hasEmptyWebState("about:blank", null, 0));
        assertFalse(TabMemoryReclaimPolicy.hasEmptyWebState(null, "about:blank", 0));
        assertFalse(TabMemoryReclaimPolicy.hasEmptyWebState(null, null, 1));
        assertFalse(TabMemoryReclaimPolicy.hasEmptyWebState("", "", -1));
        assertFalse(TabMemoryReclaimPolicy.hasEmptyWebState("https://example.test/form", null, 0));
        assertFalse(TabMemoryReclaimPolicy.hasEmptyWebState(null, "https://example.test/post", 0));
    }

    private static boolean candidate(boolean selected, boolean incognito, boolean home,
            String url, boolean error, boolean reading) {
        return TabMemoryReclaimPolicy.isCandidate(selected, incognito, home, url, error, reading);
    }
}
