package com.mica.browser.app;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Pure production scheduler coverage, NOT MainActivity/Android dispatcher integration. */
public class BackNavigationTest {
    private static final BackNavigation.Stage[] EXPECTED = {
            BackNavigation.Stage.FULLSCREEN, BackNavigation.Stage.SHEET,
            BackNavigation.Stage.TABS, BackNavigation.Stage.READING,
            BackNavigation.Stage.WEB_HISTORY, BackNavigation.Stage.HOME
    };

    @Test public void all64StatesUseFirstEligibleStageAndNeverInspectLowerLayers() {
        for (int mask = 0; mask < 64; mask++) {
            final int eligible = mask;
            List<BackNavigation.Stage> visited = new ArrayList<>();
            List<BackNavigation.Stage> consumed = new ArrayList<>();
            boolean result = BackNavigation.dispatch(stage -> {
                visited.add(stage);
                boolean active = (eligible & (1 << Arrays.asList(EXPECTED).indexOf(stage))) != 0;
                if (active) consumed.add(stage);
                return active;
            });
            int first = mask == 0 ? 6 : Integer.numberOfTrailingZeros(mask);
            assertEquals("mask=" + mask, mask != 0, result);
            assertEquals("queries mask=" + mask,
                    Arrays.asList(EXPECTED).subList(0, Math.min(first + 1, 6)), visited);
            assertEquals("actions mask=" + mask, first == 6 ? new ArrayList<>()
                    : Arrays.asList(EXPECTED[first]), consumed);
        }
    }

    @Test public void successiveBacksReevaluateStateAndConsumeOneLayerAtATime() {
        List<BackNavigation.Stage> active = new ArrayList<>(Arrays.asList(EXPECTED));
        List<BackNavigation.Stage> consumed = new ArrayList<>();
        BackNavigation.Actions actions = stage -> {
            if (!active.remove(stage)) return false;
            consumed.add(stage);
            return true;
        };
        for (int i = 0; i < 6; i++) {
            assertTrue(BackNavigation.dispatch(actions));
            assertEquals(i + 1, consumed.size());
            assertEquals(Arrays.asList(EXPECTED).subList(0, i + 1), consumed);
        }
        assertFalse(BackNavigation.dispatch(actions));
        assertEquals(6, consumed.size());
        // No cached fallback/eligibility: a newly opened layer is seen on the next event.
        active.add(BackNavigation.Stage.SHEET);
        assertTrue(BackNavigation.dispatch(actions));
        assertEquals(BackNavigation.Stage.SHEET, consumed.get(6));
    }

    @Test public void actionFailureIsNotTreatedAsPermissionToNavigateLowerLayers() {
        List<BackNavigation.Stage> visited = new ArrayList<>();
        IllegalStateException failure = new IllegalStateException("failed fullscreen exit");
        try {
            BackNavigation.dispatch(stage -> {
                visited.add(stage);
                throw failure;
            });
            throw new AssertionError("Expected original failure");
        } catch (IllegalStateException actual) {
            assertTrue(failure == actual);
        }
        assertEquals(Arrays.asList(BackNavigation.Stage.FULLSCREEN), visited);
    }
}
