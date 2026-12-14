package com.mica.browser.browser;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/** Session-only, bounded undo stack for explicitly closed normal web tabs. */
public final class ClosedTabs {
    public static final int LIMIT = 10;

    /** Only the URL and displayed title are retained; WebView state is deliberately not. */
    public static final class Entry {
        public final String title;
        public final String url;

        private Entry(String title, String url) {
            this.title = title == null ? "" : title;
            this.url = url;
        }
    }

    public enum CloseCause {
        EXPLICIT_USER_ACTION,
        BULK_CLOSE,
        RENDERER_GONE,
        DISPOSE
    }

    private final ArrayDeque<Entry> entries = new ArrayDeque<>();

    /**
     * Record an explicitly closed tab when it represents a normal, non-error web page.
     * Repeated URLs remain separate entries because each entry represents a close action.
     */
    public synchronized boolean record(String title, String url, boolean incognito,
                                       boolean isHome, boolean error, CloseCause cause) {
        if (cause != CloseCause.EXPLICIT_USER_ACTION || incognito || isHome || error
                || !isRestorableWebUrl(url)) return false;
        entries.addFirst(new Entry(title, url));
        while (entries.size() > LIMIT) entries.removeLast();
        return true;
    }

    /** Snapshot ordered newest-first. Entries are immutable and are not removed by reading. */
    public synchronized List<Entry> snapshot() {
        return Collections.unmodifiableList(new ArrayList<>(entries));
    }

    public synchronized boolean contains(Entry entry) {
        if (entry == null) return false;
        for (Entry candidate : entries) if (candidate == entry) return true;
        return false;
    }

    /** Open only a current snapshot entry; tapping a stale row must not open it again. */
    boolean reopen(Entry entry, Predicate<String> openInNormalTab) {
        if (!contains(entry)) return false;
        try {
            // Only the address crosses the navigation boundary, never a WebView or form state.
            if (!openInNormalTab.test(entry.url)) return false;
        } catch (RuntimeException failed) {
            return false;
        }
        return consume(entry);
    }

    /** Consume only the exact entry after its replacement tab has been loaded. */
    public synchronized boolean consume(Entry entry) {
        if (entry == null) return false;
        return entries.remove(entry);
    }

    public synchronized void clear() {
        entries.clear();
    }

    public synchronized int size() {
        return entries.size();
    }

    /** Strictly accepts absolute HTTP(S) URLs with a host and no embedded credentials. */
    public static boolean isRestorableWebUrl(String url) {
        if (url == null || url.isEmpty() || !url.equals(url.trim())) return false;
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            if (scheme == null || !("http".equalsIgnoreCase(scheme)
                    || "https".equalsIgnoreCase(scheme))) return false;
            if (uri.getRawUserInfo() != null) return false;
            int port = uri.getPort();
            if (port > 65535) return false;
            String host = uri.getHost();
            return host != null && !host.isEmpty();
        } catch (URISyntaxException error) {
            return false;
        }
    }
}
