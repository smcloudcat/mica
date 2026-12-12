package com.mica.browser.ui.sheets;

import org.junit.Test;
import static org.junit.Assert.*;

public final class ProxyPanelFetchTest {
    @Test public void deleteInvalidatesOutstandingFetch() {
        ProxyPanelFetch owner = new ProxyPanelFetch();
        long fetchA = owner.begin();
        owner.invalidate(); // Delete was confirmed before A returned.
        assertFalse(owner.isCurrent(fetchA));
    }

    @Test public void latestFetchWinsWhenResultsReturnOutOfOrder() {
        ProxyPanelFetch owner = new ProxyPanelFetch();
        long fetchA = owner.begin();
        long fetchB = owner.begin();
        assertFalse(owner.isCurrent(fetchA));
        assertTrue(owner.isCurrent(fetchB));
    }

    @Test public void closeInvalidatesAllOutstandingFetches() {
        ProxyPanelFetch owner = new ProxyPanelFetch();
        long fetchA = owner.begin();
        long fetchB = owner.begin();
        owner.close();
        assertFalse(owner.isCurrent(fetchA));
        assertFalse(owner.isCurrent(fetchB));
        assertEquals(-1L, owner.begin());
    }
}
