package com.mica.browser.browser;

import java.util.IdentityHashMap;
import java.util.Map;

/** Main-thread, per-instance lifecycle budget. Never owns navigation, timers or eviction. */
final class TabLifecycleBudget<T> {
    interface Lifecycle<T> {
        void pause(T page);
        void resume(T page);
    }

    private final Map<T, Boolean> resumed = new IdentityHashMap<>();
    private final Lifecycle<T> lifecycle;
    private T selected;
    private boolean hostResumed = true;

    TabLifecycleBudget(Lifecycle<T> lifecycle) {
        this.lifecycle = lifecycle;
    }

    void select(T page) {
        selected = page;
        if (page != null && !resumed.containsKey(page)) resumed.put(page, null);
        reconcile();
    }

    void addBackground(T page) {
        if (page == null) return;
        if (!resumed.containsKey(page)) resumed.put(page, null);
        reconcile();
    }

    void setHostResumed(boolean value) {
        hostResumed = value;
        reconcile();
    }

    void remove(T page) {
        resumed.remove(page);
        if (selected == page) selected = null;
    }

    void clear() {
        resumed.clear();
        selected = null;
    }

    private void reconcile() {
        // Pause the old page before resuming its replacement; identity, never list index.
        for (Map.Entry<T, Boolean> entry : resumed.entrySet()) {
            if ((!hostResumed || entry.getKey() != selected)
                    && !Boolean.FALSE.equals(entry.getValue())) {
                lifecycle.pause(entry.getKey());
                entry.setValue(false);
            }
        }
        if (hostResumed && selected != null && resumed.containsKey(selected)
                && !Boolean.TRUE.equals(resumed.get(selected))) {
            lifecycle.resume(selected);
            resumed.put(selected, true);
        }
    }
}
