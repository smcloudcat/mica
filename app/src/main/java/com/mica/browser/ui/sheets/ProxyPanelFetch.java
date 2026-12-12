package com.mica.browser.ui.sheets;

/** Latest fetch wins; deletion invalidates pending fetches, never already accepted mutations. */
final class ProxyPanelFetch {
    private long generation;
    private boolean closed;

    synchronized long begin() {
        if (closed) return -1;
        return ++generation;
    }

    synchronized boolean isCurrent(long request) {
        return !closed && request == generation;
    }

    synchronized void invalidate() { generation++; }

    synchronized void close() {
        closed = true;
        invalidate();
    }
}
