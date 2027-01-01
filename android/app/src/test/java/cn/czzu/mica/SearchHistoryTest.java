package cn.czzu.mica;

import com.google.gson.JsonArray;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class SearchHistoryTest {
    @Test public void externalSchemeWhitelistBlocksDangerousProtocols() {
        assertEquals("magpie://import?name=Krill&key=demo", SafeHttp.externalSchemeUrl("magpie://import?name=Krill&key=demo"));
        assertEquals("mailto:hello@example.com", SafeHttp.externalSchemeUrl("mailto:hello@example.com"));
        for (String bad : new String[]{null, "", "javascript:alert(1)", "file:///sdcard/a.apk", "data:text/html,1", "mica://newtab", "intent://x", "http://a.example", "magpie:", "bad scheme://x"})
            assertNull(String.valueOf(bad), SafeHttp.externalSchemeUrl(bad));
    }
    @Test public void engineShortcutsOverrideEngineAndNeverCountAsQueries() {
        assertArrayEquals(new String[]{"google","mica 浏览器"}, SafeHttp.enginePrefix("@google mica 浏览器"));
        assertArrayEquals(new String[]{"duckduckgo","test"}, SafeHttp.enginePrefix("@ddg test"));
        assertNull(SafeHttp.enginePrefix("@bing"));
        assertNull(SafeHttp.enginePrefix("@unknown test"));
        assertEquals("https://www.google.com/search?q=mica%20%E6%B5%8F%E8%A7%88%E5%99%A8",
            SafeHttp.searchUrl("@google mica 浏览器", "bing", "https://x.example/?q=%s"));
        assertEquals("https://duckduckgo.com/?q=mica", SafeHttp.normalize("@ddg mica", "bing"));
        assertEquals("https://example.com/", SafeHttp.normalize("example.com", "bing"));
        assertTrue(SafeHttp.isAddressInput("example.com"));
        assertTrue(SafeHttp.isAddressInput("localhost:8080"));
        assertTrue(SafeHttp.isAddressInput("mica://newtab"));
        assertFalse(SafeHttp.isAddressInput("@google mica"));
        assertFalse(SafeHttp.isAddressInput("mica 浏览器"));
    }

    @Test public void cleanQueryStripsUrlsEnginePrefixesAndControlCharacters() {
        assertEquals("mica 浏览器", BrowserLibrary.cleanQuery("@google mica 浏览器"));
        assertEquals("mica 浏览器", BrowserLibrary.cleanQuery("  mica\u0000  \u202e浏览器  "));
        for (String value : new String[]{null, "", "   ", "https://example.com/", "example.com", "mica://newtab", "a".repeat(257)})
            assertEquals("", BrowserLibrary.cleanQuery(value));
    }

    private static boolean legacyAddress(String value) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty() || v.length() > 8192) return false;
        return v.equals("mica://newtab") || v.matches("(?is)^[a-z][a-z0-9+.-]*:.*")
            || v.matches("(?is)^(localhost|\\[[0-9a-f:]+\\]|[^\\s/]+\\.[^\\s/]+)(:[0-9]+)?([/?#].*)?$");
    }
    private static String[] legacyPrefix(String value) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?is)^(@[a-z]+)\\s+(\\S[\\s\\S]*)$").matcher(value == null ? "" : value.trim());
        if (!m.find()) return null;
        String tag = m.group(1).toLowerCase(java.util.Locale.ROOT), query = m.group(2).trim();
        String engine = "@bing".equals(tag) ? "bing" : "@ddg".equals(tag) || "@duckduckgo".equals(tag) ? "duckduckgo" : "@google".equals(tag) ? "google" : null;
        return engine == null || query.isEmpty() || query.length() > 8192 ? null : new String[]{engine, query};
    }
    private static List<String> queryCorpus() {
        List<String> corpus = new ArrayList<>(java.util.Arrays.asList(null, "", "  ", "synthetic query 499", "localhost:3007/login", "[::1]:8080/path",
            "example.com?q=x", "https://user:password@example.com/", "MICA://newtab", "javascript:alert(1)", "\u4e2d\u6587", "a".repeat(256), "a".repeat(257), "a".repeat(8193)));
        for (String prefix : new String[]{"", "@bing ", "@GOOGLE\t", "@ddg\n", "@unknown ", "@duckduckgo "})
            for (String text : new String[]{"query", "a.b", "hello\nworld", "\u00a0", "\u202e", "\ud83d\ude42"}) corpus.add(prefix + text);
        for (int c = 0; c <= 0x9f; c++) corpus.add("left" + (char)c + "right");
        return corpus;
    }
    @Test public void reusedAddressAndEngineRulesKeepLegacyDecisionsAcrossInputs() {
        for (String value : queryCorpus()) {
            assertEquals(String.valueOf(value), legacyAddress(value), SafeHttp.isAddressInput(value));
            assertArrayEquals(String.valueOf(value), legacyPrefix(value), SafeHttp.enginePrefix(value));
        }
    }
    @Test public void repeatedQueryCleaningKeepsLegacyUnicodeWhitespaceAndLengthBehavior() {
        for (String value : queryCorpus()) {
            String expected = "";
            if (value != null && !legacyAddress(value)) {
                String[] prefixed = legacyPrefix(value); String raw = prefixed == null ? value : prefixed[1];
                String cleaned = raw.replaceAll("[\\p{Cc}\u202a-\u202e\u2066-\u2069]", " ").replaceAll("\\s+", " ").trim();
                if (!cleaned.isEmpty() && cleaned.length() <= 256) expected = cleaned;
            }
            assertEquals(String.valueOf(value), expected, BrowserLibrary.cleanQuery(value));
        }
    }

    @Test public void queryHistoryDeduplicatesNewestFirstAndValidatesIndices() {
        long time = 1798113600000L;
        List<Map<String,Object>> first = BrowserLibrary.recordQuery(new ArrayList<>(), "Mica 浏览器", time);
        assertEquals(1, first.size());
        assertEquals("Mica 浏览器", first.get(0).get("text"));
        List<Map<String,Object>> second = BrowserLibrary.recordQuery(first, "mica 浏览器", time + 100);
        assertEquals(1, second.size());
        assertEquals("mica 浏览器", second.get(0).get("text"));
        assertEquals(time + 100, ((Number)second.get(0).get("time")).longValue());
        assertNull(BrowserLibrary.recordQuery(second, "mica 浏览器", time + 100));
        assertNull(BrowserLibrary.recordQuery(second, "https://example.com/", time + 200));
        List<Map<String,Object>> withTwo = BrowserLibrary.recordQuery(second, "electron 下载", time + 200);
        assertEquals("electron 下载", withTwo.get(0).get("text"));
        assertEquals(1, BrowserLibrary.removeQuery(withTwo, SafeHttp.JSON.toJsonTree(0)).size());
        try { BrowserLibrary.removeQuery(withTwo, SafeHttp.JSON.toJsonTree(9)); fail("accepted bad index"); }
        catch (IllegalArgumentException expected) {}

        JsonArray rows = SafeHttp.JSON.fromJson("[{\"text\":\"mica\",\"time\":" + time +
            "},{\"text\":\"MICA\",\"time\":" + (time + 10) + "},{\"text\":\"\",\"time\":" + time +
            "},{\"text\":\"bad\",\"time\":-1},{\"text\":\"electron\",\"time\":" + (time + 5) + "}]", JsonArray.class);
        List<Map<String,Object>> restored = BrowserLibrary.normalizeQueries(rows);
        assertEquals(2, restored.size());
        assertEquals("MICA", restored.get(0).get("text"));
        assertEquals("electron", restored.get(1).get("text"));
    }

    @Test public void visitHistoryAccumulatesCountsAndRestoresLegacyRows() {
        List<Map<String,Object>> history = new ArrayList<>();
        BrowserLibrary.visit(history, "https://a.example/", "A", 100);
        Map<String,Object> row = BrowserLibrary.visit(history, "https://a.example/", "A2", 200);
        assertEquals(1, history.size());
        assertEquals(2L, ((Number)row.get("visits")).longValue());
        assertEquals("A2", row.get("title"));
        assertEquals(row, history.get(0));
        assertEquals(1L, BrowserLibrary.restoredVisits(SafeHttp.JSON.fromJson("{\"url\":\"https://a.example/\",\"time\":100}", com.google.gson.JsonObject.class)));
        assertEquals(4L, BrowserLibrary.restoredVisits(SafeHttp.JSON.fromJson("{\"url\":\"https://a.example/\",\"time\":100,\"visits\":4}", com.google.gson.JsonObject.class)));
        assertEquals(BrowserLibrary.MAX_VISITS, BrowserLibrary.restoredVisits(SafeHttp.JSON.fromJson("{\"url\":\"https://a.example/\",\"time\":100,\"visits\":999999999}", com.google.gson.JsonObject.class)));
    }
}
