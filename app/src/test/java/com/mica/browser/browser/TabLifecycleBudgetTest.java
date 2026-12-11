package com.mica.browser.browser;

import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import static org.junit.Assert.assertEquals;

public class TabLifecycleBudgetTest {
    private final List<String> events = new ArrayList<>();
    private final TabLifecycleBudget<String> budget = new TabLifecycleBudget<>(
            new TabLifecycleBudget.Lifecycle<String>() {
                @Override public void pause(String page) { events.add("pause:" + page); }
                @Override public void resume(String page) { events.add("resume:" + page); }
            });

    @Test public void switchPausesOldBeforeResumingNewAndSameSelectionIsNoOp() {
        budget.select("one");
        budget.select("two");
        budget.select("two");
        assertEquals(Arrays.asList("resume:one", "pause:one", "resume:two"), events);
    }

    @Test public void hostPauseResumeIsIdempotentAndOnlyResumesSelected() {
        budget.select("one");
        budget.select("two");
        events.clear();
        budget.setHostResumed(false);
        budget.setHostResumed(false);
        budget.setHostResumed(true);
        budget.setHostResumed(true);
        assertEquals(Arrays.asList("pause:two", "resume:two"), events);
    }

    @Test public void selectionAndNewPagesWhileHostPausedNeverResume() {
        budget.select("one");
        budget.setHostResumed(false);
        events.clear();
        budget.select("two");
        budget.select("three");
        budget.setHostResumed(true);
        assertEquals(Arrays.asList("pause:two", "pause:three", "resume:three"), events);
    }

    @Test public void popupStartsPausedAndResumesOnlyWhenSelected() {
        budget.select("opener");
        events.clear();
        budget.addBackground("popup");
        budget.addBackground("popup");
        budget.select("popup");
        assertEquals(Arrays.asList("pause:popup", "pause:opener", "resume:popup"), events);
    }

    @Test public void closingSelectedResumesReplacementAndNeverCallsDestroyedPage() {
        budget.select("one");
        budget.select("two");
        events.clear();
        budget.remove("two");
        budget.select("one");
        budget.setHostResumed(false);
        budget.setHostResumed(true);
        assertEquals(Arrays.asList("resume:one", "pause:one", "resume:one"), events);
    }

    @Test public void closingBackgroundDoesNotChurnSelectedLifecycle() {
        budget.select("one");
        budget.select("two");
        events.clear();
        budget.remove("one");
        budget.select("two");
        assertEquals(0, events.size());
    }

    @Test public void clearReleasesAllReferencesAndLaterHostCallbacksDoNothing() {
        budget.select("one");
        budget.addBackground("popup");
        budget.setHostResumed(false);
        budget.clear();
        events.clear();
        budget.setHostResumed(true);
        budget.setHostResumed(false);
        assertEquals(0, events.size());
    }

    @Test public void tracksIdentityInsteadOfValueEquality() {
        String first = new String("page");
        String second = new String("page");
        budget.select(first);
        budget.select(second);
        assertEquals(Arrays.asList("resume:page", "pause:page", "resume:page"), events);
    }
}
