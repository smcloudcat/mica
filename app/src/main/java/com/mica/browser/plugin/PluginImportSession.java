package com.mica.browser.plugin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** In-memory ownership only: never performs storage work or invokes UI callbacks. */
public final class PluginImportSession<T> {
    private final Set<T> pending = Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean closed;

    /** Called by the staging worker before posting consent to the UI. */
    public synchronized boolean register(T result) {
        if (closed || result == null) return false;
        return pending.add(result);
    }

    public synchronized boolean contains(T result) {
        return pending.contains(result);
    }

    /** Exactly one confirmation, dismissal or lifecycle cleanup can claim a result. */
    public synchronized boolean take(T result) {
        return pending.remove(result);
    }

    /** Stops late worker results from becoming pending and transfers cleanup ownership. */
    public synchronized List<T> close() {
        closed = true;
        List<T> abandoned = new ArrayList<>(pending);
        pending.clear();
        return abandoned;
    }
}
