package com.mica.browser.browser;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class ClosedTabsTest {
    @Test public void recordsNewestFirstAndPreservesDuplicateCloseActions() {
        ClosedTabs closed = new ClosedTabs();
        assertTrue(record(closed, "first", "https://example.com/same"));
        assertTrue(record(closed, "second", "https://example.com/same"));

        List<ClosedTabs.Entry> entries = closed.snapshot();
        assertEquals(2, entries.size());
        assertEquals("second", entries.get(0).title);
        assertEquals("first", entries.get(1).title);
        assertEquals(entries.get(0).url, entries.get(1).url);
        try {
            entries.clear();
            throw new AssertionError("snapshots must be immutable");
        } catch (UnsupportedOperationException expected) {
            assertEquals(2, closed.size());
        }
    }

    @Test public void keepsOnlyTenMostRecentlyClosedEntries() {
        ClosedTabs closed = new ClosedTabs();
        for (int i = 0; i < 12; i++) {
            assertTrue(record(closed, "title-" + i, "https://example.com/" + i));
        }
        List<ClosedTabs.Entry> entries = closed.snapshot();
        assertEquals(ClosedTabs.LIMIT, entries.size());
        assertEquals("title-11", entries.get(0).title);
        assertEquals("https://example.com/2", entries.get(9).url);
    }

    @Test public void rejectsInvalidNonWebAndCredentialBearingUrls() {
        for (String url : new String[]{null, "", " https://example.com", "javascript:alert(1)",
                "file:///tmp/page", "data:text/html,hello", "mica://home", "about:blank",
                "https:///missing-host", "https://user:secret@example.com/path",
                "https://user@example.com/path", "http://example.com:99999/path"}) {
            assertFalse("must reject " + url, ClosedTabs.isRestorableWebUrl(url));
            assertFalse("must not record " + url,
                    new ClosedTabs().record("title", url, false, false, false,
                            ClosedTabs.CloseCause.EXPLICIT_USER_ACTION));
        }
        assertTrue(ClosedTabs.isRestorableWebUrl("https://example.com/path?q=1#section"));
        assertTrue(ClosedTabs.isRestorableWebUrl("http://127.0.0.1:8080/path"));
    }

    @Test public void filtersIncognitoHomeAndErrorTabs() {
        ClosedTabs closed = new ClosedTabs();
        assertFalse(closed.record("private", "https://example.com/private", true, false, false,
                ClosedTabs.CloseCause.EXPLICIT_USER_ACTION));
        assertFalse(closed.record("home", "https://example.com", false, true, false,
                ClosedTabs.CloseCause.EXPLICIT_USER_ACTION));
        assertFalse(closed.record("failed", "https://example.com", false, false, true,
                ClosedTabs.CloseCause.EXPLICIT_USER_ACTION));
        assertEquals(0, closed.size());
    }

    @Test public void onlyExplicitSingleCloseCauseCanRecord() {
        for (ClosedTabs.CloseCause cause : new ClosedTabs.CloseCause[]{
                ClosedTabs.CloseCause.BULK_CLOSE,
                ClosedTabs.CloseCause.RENDERER_GONE,
                ClosedTabs.CloseCause.DISPOSE}) {
            assertFalse(new ClosedTabs().record("title", "https://example.com", false, false,
                    false, cause));
        }
        ClosedTabs closed = new ClosedTabs();
        assertTrue(record(closed, "title", "https://example.com"));
    }

    @Test public void consumingIsExplicitAndClearRemovesAllEntries() {
        ClosedTabs closed = new ClosedTabs();
        record(closed, "one", "https://example.com/one");
        ClosedTabs.Entry entry = closed.snapshot().get(0);
        assertSame(entry, closed.snapshot().get(0));
        assertTrue(closed.contains(entry));
        assertFalse(closed.consume(null));
        assertEquals(1, closed.size()); // failed/no restore attempt leaves the entry intact
        assertTrue(closed.consume(entry)); // successful creation/load path consumes explicitly
        assertFalse(closed.consume(entry));
        record(closed, "two", "https://example.com/two");
        closed.clear();
        assertEquals(0, closed.size());
    }

    @Test public void onlyUserClosePathRecordsNotBulkCrashOrDispose() throws IOException {
        String source = new String(Files.readAllBytes(Paths.get(
                "src/main/java/com/mica/browser/browser/TabManager.java")), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
        String close = method(source, "public void close(int index)", "private void removeTab(int index)");
        assertTrue(close.contains("CLOSED_TABS.record("));
        assertTrue(close.contains("ClosedTabs.CloseCause.EXPLICIT_USER_ACTION"));
        for (String method : new String[]{"private void removeTab(int index)", "public void closeAll()",
                "public void onRenderGone(BrowserTab tab)", "public void dispose()"}) {
            String body = methodUntilNextMethod(source, method);
            assertFalse(method + " must not add recently closed entries", body.contains("CLOSED_TABS.record("));
        }
    }

    private static boolean record(ClosedTabs closed, String title, String url) {
        return closed.record(title, url, false, false, false,
                ClosedTabs.CloseCause.EXPLICIT_USER_ACTION);
    }

    private static String method(String source, String start, String end) {
        int from = source.indexOf(start);
        int to = source.indexOf(end, from + start.length());
        if (from < 0 || to < 0) throw new AssertionError("Missing source method boundary: " + start);
        return source.substring(from, to);
    }

    private static String methodUntilNextMethod(String source, String start) {
        int from = source.indexOf(start);
        if (from < 0) throw new AssertionError("Missing source method: " + start);
        int nextPublic = source.indexOf("\n    public ", from + start.length());
        int nextPrivate = source.indexOf("\n    private ", from + start.length());
        int to;
        if (nextPublic < 0) to = nextPrivate;
        else if (nextPrivate < 0) to = nextPublic;
        else to = Math.min(nextPublic, nextPrivate);
        if (to < 0) to = source.length();
        return source.substring(from, to);
    }
}
