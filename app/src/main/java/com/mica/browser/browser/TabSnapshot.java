package com.mica.browser.browser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Immutable, WebView/Activity-free session handed from the UI to storage. */
public final class TabSnapshot {
    public static final int MAX_SAVED = 30;

    public static final class Entry {
        public final String url;
        public final String title;
        public final boolean incognito;

        public Entry(String url, String title, boolean home, boolean incognito) {
            this.url = home || url == null ? "" : url;
            this.title = title == null ? "" : title;
            this.incognito = incognito;
        }
    }

    public final List<Entry> rows;
    public final int selectedIndex;

    private TabSnapshot(List<Entry> rows, int selectedIndex) {
        this.rows = Collections.unmodifiableList(new ArrayList<>(rows));
        this.selectedIndex = rows.isEmpty() ? -1 : selectedIndex;
    }

    /** Filter private tabs before enqueueing; private/out-of-budget selection uses last normal tab. */
    public static TabSnapshot capture(List<Entry> tabs, int currentIndex) {
        List<Entry> rows = new ArrayList<>();
        int selected = -1;
        for (int i = 0; i < tabs.size() && rows.size() < MAX_SAVED; i++) {
            Entry tab = tabs.get(i);
            if (tab == null || tab.incognito) continue;
            if (i == currentIndex) selected = rows.size();
            rows.add(tab);
        }
        return new TabSnapshot(rows, selected >= 0 ? selected : rows.size() - 1);
    }
}
