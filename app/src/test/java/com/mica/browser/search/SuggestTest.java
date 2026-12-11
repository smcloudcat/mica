package com.mica.browser.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 地址栏建议排序：书签优先、域名前缀、访问次数、去重与 limit。 */
public class SuggestTest {

    private static List<Suggest.Item> build(String query, String engine,
                                             List<Suggest.Entry> entries, int limit) {
        return Suggest.build(query, engine, entries, limit, Suggest.TYPE_BOOKMARK,
                com.mica.browser.i18n.TestStrings.ZH);
    }

    private static Suggest.Entry e(String url, String title, int visits, boolean bookmark) {
        return new Suggest.Entry(url, title, visits, bookmark);
    }

    /** 跳过「搜索」行，取第一条真实网址建议。 */
    private static Suggest.Item firstHit(List<Suggest.Item> items) {
        for (Suggest.Item i : items) if (i.type != Suggest.TYPE_SEARCH) return i;
        return null;
    }

    private static List<Suggest.Entry> pool(Suggest.Entry... items) {
        return new ArrayList<>(Arrays.asList(items));
    }

    @Test
    public void english_search_row_preserves_query_and_engine() {
        List<Suggest.Item> items = Suggest.build("android browser", "Bing",
                pool(e("https://example.com/", "Example", 1, false)), 6,
                Suggest.TYPE_BOOKMARK, com.mica.browser.i18n.TestStrings.EN);
        assertEquals(Suggest.TYPE_SEARCH, items.get(0).type);
        assertEquals("Search with Bing for “android browser”", items.get(0).title);
    }

    @Test
    public void empty_query_gives_nothing() {
        assertTrue(build("", "百度", pool(e("https://a.com/", "A", 1, false)), 6).isEmpty());
        assertTrue(build("   ", "百度", pool(e("https://a.com/", "A", 1, false)), 6).isEmpty());
        assertTrue(build(null, "百度", pool(e("https://a.com/", "A", 1, false)), 6).isEmpty());
    }

    @Test
    public void keyword_query_puts_search_row_first() {
        List<Suggest.Item> items = build("安卓 浏览器", "百度",
                pool(e("https://example.com/", "Example", 3, false)), 6);
        assertEquals(Suggest.TYPE_SEARCH, items.get(0).type);
        assertTrue(items.get(0).title.contains("安卓 浏览器"));
    }

    @Test
    public void url_query_has_no_search_row() {
        List<Suggest.Item> items = build("example.com", "百度",
                pool(e("https://example.com/", "Example", 3, false)), 6);
        assertEquals(1, items.size());
        assertEquals(Suggest.TYPE_HISTORY, items.get(0).type);
        assertEquals("https://example.com/", items.get(0).url);
    }

    @Test
    public void bookmark_beats_history() {
        List<Suggest.Item> items = build("mica", "百度", pool(
                e("https://mica.example/h", "Mica 历史", 9, false),
                e("https://mica.example/b", "Mica 书签", 0, true)), 6);
        assertEquals(Suggest.TYPE_BOOKMARK, firstHit(items).type);
        assertEquals("https://mica.example/b", firstHit(items).url);
    }

    @Test
    public void host_prefix_beats_title_contains() {
        List<Suggest.Item> items = build("git", "百度", pool(
                e("https://example.com/git-tips", "Git 小技巧", 10, false),
                e("https://github.com/", "GitHub", 1, false)), 6);
        assertEquals("https://github.com/", firstHit(items).url);
    }

    @Test
    public void visits_break_ties() {
        List<Suggest.Item> items = build("news", "百度", pool(
                e("https://a.com/news", "News A", 2, false),
                e("https://b.com/news", "News B", 18, false)), 6);
        assertEquals("https://b.com/news", firstHit(items).url);
    }

    @Test
    public void same_url_appears_once() {
        List<Suggest.Item> items = build("example", "百度", pool(
                e("https://example.com/", "Example", 1, true),
                e("https://example.com/", "Example 重复", 5, false)), 6);
        int n = 0;
        for (Suggest.Item i : items) if ("https://example.com/".equals(i.url)) n++;
        assertEquals(1, n);
    }

    @Test
    public void respects_limit() {
        List<Suggest.Entry> many = new ArrayList<>();
        for (int i = 0; i < 20; i++) many.add(e("https://site" + i + ".com/a", "Site " + i, i, false));
        assertEquals(4, build("site", "百度", many, 4).size());
    }

    @Test
    public void empty_title_falls_back_to_pretty_url() {
        List<Suggest.Item> items = build("foo.site", "百度",
                pool(e("https://foo.site/path", "", 0, false)), 6);
        assertEquals("foo.site/path", firstHit(items).title);
    }
}
