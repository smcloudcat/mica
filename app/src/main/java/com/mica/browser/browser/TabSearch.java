package com.mica.browser.browser;

import com.mica.browser.search.SearchEngines;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Local only. Keep tab identities, not the positions of cards in the filtered grid. */
public final class TabSearch {
    private TabSearch() {}

    public static List<BrowserTab> filter(List<BrowserTab> tabs, String query, boolean incognito) {
        String text = query.trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) return new ArrayList<>(tabs);
        String[] words = text.split("\\s+");
        List<BrowserTab> result = new ArrayList<>();
        for (BrowserTab tab : tabs) {
            if (tab.incognito != incognito) continue;
            String title = tab.title == null || tab.title.trim().isEmpty() ? "" : tab.title;
            if (tab.isHome) title = tab.displayTitle();
            String host = tab.isHome ? "" : SearchEngines.host(tab.url);
            String index = (title + " " + host).toLowerCase(Locale.ROOT);
            boolean match = true;
            for (String word : words) {
                if (!index.contains(word)) {
                    match = false;
                    break;
                }
            }
            if (match) result.add(tab);
        }
        return result;
    }
}
