package com.mica.browser.browser;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class TabStateTest {
    @Test public void removingBackgroundBeforeLastCurrentKeepsItsIdentity() {
        assertEquals(1, TabState.selectedIndexAfterRemoval(2, 0, 3));
        assertEquals(1, TabState.selectedIndexAfterRemoval(2, 1, 3));
    }

    @Test public void removingFirstMiddleAndLastCurrentSelectsAdjacentTab() {
        assertEquals(0, TabState.selectedIndexAfterRemoval(0, 0, 3));
        assertEquals(1, TabState.selectedIndexAfterRemoval(1, 1, 3));
        assertEquals(1, TabState.selectedIndexAfterRemoval(2, 2, 3));
        assertEquals(-1, TabState.selectedIndexAfterRemoval(0, 0, 1));
    }

    @Test public void allRemovalPositionsKeepBackgroundSelectionOrChooseRightThenLeft() {
        for (int size = 1; size <= 8; size++) {
            for (int selected = 0; selected < size; selected++) {
                for (int removed = 0; removed < size; removed++) {
                    List<Object> tabs = new ArrayList<>();
                    for (int i = 0; i < size; i++) tabs.add(new Object());
                    Object expected = tabs.get(selected);
                    if (selected == removed && size > 1) {
                        expected = tabs.get(removed + 1 < size ? removed + 1 : removed - 1);
                    }
                    tabs.remove(removed);
                    int next = TabState.selectedIndexAfterRemoval(selected, removed, size);
                    if (tabs.isEmpty()) assertEquals(-1, next);
                    else assertSame(expected, tabs.get(next));
                }
            }
        }
    }

    @Test public void restoredBackgroundUrlLoadsOnlyWhenWebIsFirstCreated() {
        assertTrue(TabState.needsInitialNavigation(true, false, "https://example.com/background"));
        assertFalse(TabState.needsInitialNavigation(false, false, "https://example.com/background"));
    }

    @Test public void restoredSelectedUrlHasExactlyOneInitialNavigationAcrossSelections() {
        int loads = 0;
        for (boolean created : Arrays.asList(true, false, false)) {
            if (TabState.needsInitialNavigation(created, false, "https://example.com/selected")) loads++;
        }
        assertEquals(1, loads);
    }

    @Test public void homeEmptyAndNullUrlsNeverTriggerInitialNavigation() {
        assertFalse(TabState.needsInitialNavigation(true, true, "https://example.com"));
        assertFalse(TabState.needsInitialNavigation(true, false, ""));
        assertFalse(TabState.needsInitialNavigation(true, false, null));
    }
}
