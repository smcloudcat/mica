package com.mica.browser.search;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.IntFunction;

/**
 * 地址栏输入建议的排序逻辑（纯函数，便于单测）。
 *
 * <p>输入是历史 + 书签合并后的候选池，输出是「搜索这一句」+ 命中的网址。
 * 排序权重按「用户最可能想要的那条」来定：收藏 > 域名开头 > 标题开头 > 其它包含，
 * 再叠加访问次数。同一个 URL 只出现一次。
 */
public final class Suggest {

    public static final int TYPE_SEARCH = 0;
    public static final int TYPE_HISTORY = 1;
    public static final int TYPE_BOOKMARK = 2;

    /** 候选池里的一条（历史或书签）。 */
    public static final class Entry {
        public final String url;
        public final String title;
        public final int visits;
        public final boolean bookmark;

        public Entry(String url, String title, int visits, boolean bookmark) {
            this.url = url == null ? "" : url;
            this.title = title == null ? "" : title;
            this.visits = visits;
            this.bookmark = bookmark;
        }
    }

    /** 建议列表里的一行。 */
    public static final class Item {
        public final int type;
        public final String title;
        public final String url;

        public Item(int type, String title, String url) {
            this.type = type;
            this.title = title;
            this.url = url;
        }
    }

    private Suggest() {}

    public static List<Item> build(String query, String engineLabel, List<Entry> pool,
                                   int limit, int bookmarkType) {
        return build(query, engineLabel, pool, limit, bookmarkType, I18n::s);
    }

    public static List<Item> build(String query, String engineLabel, List<Entry> pool,
                                   int limit, int bookmarkType, IntFunction<String> text) {
        List<Item> out = new ArrayList<>();
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) return out;
        String lower = q.toLowerCase();

        // 不是在输网址，就先给一条「搜索」
        if (!SearchEngines.looksLikeUrl(q)) {
            String label = engineLabel == null || engineLabel.isEmpty() ? text.apply(R.string.p34_module_search) : engineLabel;
            out.add(new Item(TYPE_SEARCH, String.format(Locale.ROOT, text.apply(R.string.p34_module_search_with), label, q), ""));
        }

        List<Scored> hits = new ArrayList<>();
        for (Entry e : pool) {
            if (e == null || e.url.isEmpty()) continue;
            String url = e.url.toLowerCase();
            String title = e.title.toLowerCase();
            if (!url.contains(lower) && !title.contains(lower)) continue;

            int score = 0;
            if (e.bookmark) score += 200;
            if (url.startsWith(lower)) score += 60;
            else if (SearchEngines.host(e.url).toLowerCase().startsWith(lower)) score += 45;
            if (title.startsWith(lower)) score += 30;
            score += Math.min(e.visits, 25);
            hits.add(new Scored(e, score));
        }
        hits.sort((a, b) -> Integer.compare(b.score, a.score));

        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Scored s : hits) {
            if (out.size() >= limit) break;
            if (!seen.add(s.entry.url)) continue;
            int type = s.entry.bookmark ? bookmarkType : TYPE_HISTORY;
            String title = s.entry.title.isEmpty() ? SearchEngines.pretty(s.entry.url) : s.entry.title;
            out.add(new Item(type, title, s.entry.url));
        }
        return out;
    }

    public static List<Item> build(String query, String engineLabel, List<Entry> pool, int limit) {
        return build(query, engineLabel, pool, limit, TYPE_BOOKMARK);
    }

    private static final class Scored {
        final Entry entry;
        final int score;

        Scored(Entry entry, int score) {
            this.entry = entry;
            this.score = score;
        }
    }
}
