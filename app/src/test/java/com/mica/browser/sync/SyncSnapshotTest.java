package com.mica.browser.sync;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;

public class SyncSnapshotTest {
    private static String json(String bookmarks, String settings, String plugins) {
        return "{\"schema\":1,\"version\":1,\"bookmarks\":" + bookmarks + ",\"settings\":" + settings + ",\"plugins\":" + plugins + "}";
    }
    private static SyncSnapshot parse(String s) { return SyncSnapshot.parse(s.getBytes(StandardCharsets.UTF_8)); }
    private static void reject(String s) {
        try { parse(s); fail("Accepted invalid snapshot"); } catch (IllegalArgumentException expected) { }
    }
    @Test public void roundTripUnicodeAndEscapes() {
        SyncSnapshot original = new SyncSnapshot(Arrays.asList(new SyncSnapshot.Bookmark("https://example.com/a?q=1", "中文 😀\n\"\\", Long.MAX_VALUE)),
                new LinkedHashMap<String, Object>() {{ put("theme", 2); put("no_image", false); put("search", "ddg"); }},
                Collections.singletonMap("plugin-1", true));
        SyncSnapshot copy = SyncSnapshot.parse(original.toBytes());
        assertEquals(original.bookmarks.get(0).title, copy.bookmarks.get(0).title);
        assertEquals(Long.MAX_VALUE, copy.bookmarks.get(0).ts);
        assertEquals(original.settings, copy.settings); assertEquals(original.plugins, copy.plugins);
    }
    @Test public void rejectsUnknownVersionsAndFields() {
        reject(json("[]", "{}", "{}").replace("\"version\":1", "\"version\":2"));
        reject(json("[]", "{}", "{}").replace("\"schema\":1", "\"schema\":\"1\""));
        reject(json("[]", "{}", "{}").replace("\"schema\":1", "\"schema\":1,\"history\":[]"));
    }
    @Test public void rejectsDangerousOrMalformedUrls() {
        for (String url : Arrays.asList("javascript:alert(1)", "file:///tmp/a", "mica://home", "data:text/html,a", "https://user:pass@example.com", "https:///missing", "https://example.com:65536", "https://example.com/ bad")) {
            reject(json("[{\"url\":\"" + url + "\",\"title\":\"x\",\"ts\":1}]", "{}", "{}"));
        }
    }
    @Test public void rejectsDuplicateUrlsAndNegativeTimestamp() {
        String row = "{\"url\":\"https://example.com\",\"title\":\"x\",\"ts\":1}";
        reject(json("[" + row + "," + row + "]", "{}", "{}"));
        reject(json("[" + row.replace("\"ts\":1", "\"ts\":-1") + "]", "{}", "{}"));
    }
    @Test public void rejectsSensitiveSettingsAndTypeCoercion() {
        for (String setting : Arrays.asList("\"js\":true", "\"adblock\":false", "\"adblock\":true", "\"mixed_allow\":true", "\"dns_id\":\"x\"", "\"lang\":\"en\"", "\"token\":\"x\"", "\"adblock\":\"true\"", "\"theme\":true", "\"search\":\"https://evil.test\"", "\"font_scale\":999", "\"read_font\":79", "\"night_start\":24", "\"theme\":1.0")) {
            reject(json("[]", "{" + setting + "}", "{}"));
        }
    }
    @Test public void acceptsRangeEndpoints() {
        assertEquals(80, parse(json("[]", "{\"font_scale\":80,\"read_font\":200,\"read_theme\":-1,\"night_end\":23,\"night_mode\":3}", "{}")).settings.get("font_scale"));
    }
    @Test public void rejectsPluginPayloadsAndUnsafeIds() {
        reject(json("[]", "{}", "{\"../bad\":true}"));
        reject(json("[]", "{}", "{\"ok\":\"true\"}"));
        reject(json("[]", "{}", "{\"ok\":{\"code\":\"a\"}}"));
    }
    @Test public void strictJsonSyntax() {
        for (String s : Arrays.asList("", "null", "{}", json("[]", "{}", "{}") + "x",
                json("[]", "{\"theme\":1,\"theme\":2}", "{}"), json("[]", "{\"theme\":01}", "{}"),
                json("[]", "{\"theme\":null}", "{}"), json("[]", "{}", "{\"x\":true,}"),
                json("[]", "{}", "{}").replace("\"schema\":1", "\"schema\":9223372036854775808"))) reject(s);
    }
    @Test public void rejectsInvalidUnicodeAndUtf8() {
        reject(json("[{\"url\":\"https://example.com\",\"title\":\"\\ud800\",\"ts\":0}]", "{}", "{}"));
        try { SyncSnapshot.parse(new byte[]{(byte) 0xc3, 0x28}); fail(); } catch (IllegalArgumentException expected) { }
    }
    @Test public void enforcesByteLimit() {
        try { SyncSnapshot.parse(new byte[SyncSnapshot.MAX_BYTES + 1]); fail(); } catch (IllegalArgumentException expected) { }
    }
    @Test public void enforcesBookmarkAndPluginCounts() {
        List<SyncSnapshot.Bookmark> bookmarks = new ArrayList<>();
        for (int i = 0; i <= SyncSnapshot.MAX_BOOKMARKS; i++) bookmarks.add(new SyncSnapshot.Bookmark("https://example.com/" + i, "", 0));
        try { new SyncSnapshot(bookmarks, Collections.emptyMap(), Collections.emptyMap()); fail(); } catch (IllegalArgumentException expected) { }
        Map<String, Boolean> plugins = new HashMap<>();
        for (int i = 0; i <= SyncSnapshot.MAX_PLUGINS; i++) plugins.put("p" + i, false);
        try { new SyncSnapshot(Collections.emptyList(), Collections.emptyMap(), plugins); fail(); } catch (IllegalArgumentException expected) { }
    }
    @Test public void immutableDefensiveCopies() {
        Map<String, Object> settings = new HashMap<>(); settings.put("theme", 1);
        SyncSnapshot s = new SyncSnapshot(Collections.emptyList(), settings, Collections.emptyMap());
        settings.put("theme", 2); assertEquals(1, s.settings.get("theme"));
        try { s.settings.put("theme", 0); fail(); } catch (UnsupportedOperationException expected) { }
    }
}
