package com.mica.browser.browser;

import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class TabSearchTest {
    private static BrowserTab tab(String title, boolean incognito) {
        BrowserTab t = new BrowserTab(1, incognito);
        t.isHome = false;
        t.title = title;
        t.url = "https://news.example.org/private-path?q=secret";
        return t;
    }

    @Test public void preservesIdentityAndOrderAcrossMixedModes() {
        BrowserTab first = tab("other", false), a = tab("Mica 新闻", false),
                b = tab("mica 新闻", true), c = tab("Mica 新闻", false);
        List<BrowserTab> tabs = Arrays.asList(first, a, b, c);
        assertEquals(Arrays.asList(a, c), TabSearch.filter(tabs, "  新闻  EXAMPLE  MiCa ", false));
        assertEquals(Arrays.asList(b), TabSearch.filter(tabs, "mica", true));
        assertEquals(tabs, TabSearch.filter(tabs, "  ", true));
        assertEquals(4, tabs.size());
    }

    @Test public void searchesHostWithoutSearchingPathOrQuery() {
        List<BrowserTab> tabs = Arrays.asList(tab(null, false));
        assertEquals(tabs, TabSearch.filter(tabs, "News.Example", false));
        assertTrue(TabSearch.filter(tabs, "secret", false).isEmpty());
        assertTrue(TabSearch.filter(tabs, "private-path", false).isEmpty());
    }
}
