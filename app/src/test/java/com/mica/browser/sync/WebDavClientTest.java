package com.mica.browser.sync;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import static org.junit.Assert.*;

public class WebDavClientTest {
    private static class Fake extends HttpURLConnection {
        int status = 200;
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        String etag = "\"version\"";
        long contentLength = -1;
        boolean disconnected;
        ByteArrayOutputStream uploaded = new ByteArrayOutputStream();
        Fake() throws IOException { super(new URL("https://example.test/private.json")); }
        @Override public void disconnect() { disconnected = true; }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() {}
        @Override public int getResponseCode() { return status; }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(body); }
        @Override public OutputStream getOutputStream() { return uploaded; }
        @Override public String getHeaderField(String name) { return "ETag".equals(name) ? etag : null; }
        @Override public long getContentLengthLong() { return contentLength; }
    }
    private WebDavClient client(Fake connection) {
        return new WebDavClient("https://example.test/private.json", "用户", "秘密", url -> connection);
    }

    @Test public void rejectsUnsafeOrIncompleteEndpoints() {
        String[] endpoints = {null, "", "http://example.test/a", "https://u:p@example.test/a",
                "https://example.test", "https://example.test/", "https://example.test/a?x",
                "https://example.test/a#x", "https://example.test/a?", "https://example.test/a#",
                "https://example.test:0/a", "https://example.test:65536/a",
                "https://example.test/%2e%2e", "https://example.test/a\n"};
        for (String endpoint : endpoints) {
            assertThrows(IllegalArgumentException.class, () -> WebDavClient.validateEndpoint(endpoint));
        }
        assertNotNull(WebDavClient.validateEndpoint("https://example.test/dav/a%20b.json"));
    }

    @Test public void rejectsHeaderControlAndAmbiguousUsername() {
        assertThrows(IllegalArgumentException.class, () -> new WebDavClient("https://a.test/a", "a:b", "p"));
        assertThrows(IllegalArgumentException.class, () -> new WebDavClient("https://a.test/a", "a", "p\r\n"));
    }

    @Test public void downloadsWithUtf8BasicAndSafeConnectionSettings() throws Exception {
        Fake fake = new Fake();
        WebDavClient.Remote result = client(fake).get();
        assertArrayEquals(fake.body, result.body);
        assertEquals(fake.etag, result.etag);
        assertFalse(fake.getInstanceFollowRedirects());
        assertFalse(fake.getUseCaches());
        assertTrue(fake.getConnectTimeout() > 0);
        assertTrue(fake.getReadTimeout() > 0);
        assertEquals("Basic " + Base64.getEncoder().encodeToString("用户:秘密".getBytes(StandardCharsets.UTF_8)),
                fake.getRequestProperty("Authorization"));
        assertTrue(fake.disconnected);
    }

    @Test public void notFoundMeansMissingFile() throws Exception {
        Fake fake = new Fake(); fake.status = 404;
        WebDavClient.Remote remote = client(fake).get();
        assertNull(remote.body); assertNull(remote.etag);
    }

    @Test public void neverFollowsRedirectsOrAcceptsPartialResponses() throws Exception {
        for (int status : new int[]{301, 302, 303, 307, 308, 204, 206, 401, 500}) {
            Fake fake = new Fake(); fake.status = status;
            IOException error = assertThrows(IOException.class, () -> client(fake).get());
            assertFalse(error.getMessage().contains("private.json"));
            assertFalse(fake.getInstanceFollowRedirects());
            assertTrue(fake.disconnected);
        }
    }

    @Test public void createUsesIfNoneMatchAndUpdateUsesStrongEtag() throws Exception {
        Fake create = new Fake();
        client(create).put(new byte[]{1}, new WebDavClient.Remote(null, null));
        assertEquals("*", create.getRequestProperty("If-None-Match"));
        assertNull(create.getRequestProperty("If-Match"));
        assertArrayEquals(new byte[]{1}, create.uploaded.toByteArray());
        Fake update = new Fake();
        client(update).put(new byte[]{2}, new WebDavClient.Remote(new byte[0], "\"old\""));
        assertEquals("\"old\"", update.getRequestProperty("If-Match"));
        assertNull(update.getRequestProperty("If-None-Match"));
    }

    @Test public void refusesBlindOrWeakEtagOverwrites() throws Exception {
        assertThrows(IOException.class, () -> WebDavClient.condition(null));
        for (String tag : new String[]{null, "", "*", "W/\"a\"", "\"a\", \"b\"", "\"a\r\nb\""}) {
            assertThrows(IOException.class, () -> WebDavClient.condition(new WebDavClient.Remote(new byte[0], tag)));
        }
    }

    @Test public void conflictsAreExplicitOnGetAndPut() throws Exception {
        for (int status : new int[]{409, 412}) {
            Fake fake = new Fake(); fake.status = status;
            assertThrows(WebDavClient.ConflictException.class, () -> client(fake).get());
            assertThrows(WebDavClient.ConflictException.class,
                    () -> client(fake).put(new byte[0], new WebDavClient.Remote(null, null)));
        }
    }

    @Test public void readsAtMostLimitPlusOneProbeByte() throws Exception {
        final int[] consumed = {0};
        InputStream endless = new InputStream() {
            @Override public int read() { consumed[0]++; return 0; }
            @Override public int read(byte[] bytes, int offset, int length) {
                consumed[0] += length;
                return length;
            }
        };
        assertThrows(IOException.class, () -> WebDavClient.readBounded(endless));
        assertEquals(WebDavClient.MAX_BYTES + 1, consumed[0]);
    }

    @Test public void cancelledTaskNeverOpensConnection() throws Exception {
        java.util.concurrent.ScheduledExecutorService timer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        try {
            SyncTask task = new SyncTask(30000, timer, System::nanoTime);
            task.cancel();
            final int[] opens = {0};
            WebDavClient client = new WebDavClient("https://example.test/private.json", "u", "p", url -> {
                opens[0]++;
                return new Fake();
            });
            assertThrows(IOException.class, () -> client.get(task));
            assertEquals(0, opens[0]);
        } finally { timer.shutdownNow(); }
    }

    @Test public void cancellationDuringReadRejectsBodyAndDisconnects() throws Exception {
        java.util.concurrent.ScheduledExecutorService timer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        try {
            SyncTask task = new SyncTask(30000, timer, System::nanoTime);
            Fake fake = new Fake() {
                @Override public InputStream getInputStream() {
                    return new ByteArrayInputStream(new byte[]{1}) {
                        @Override public synchronized int read(byte[] bytes, int offset, int length) {
                            task.cancel();
                            return super.read(bytes, offset, length);
                        }
                    };
                }
            };
            assertThrows(IOException.class, () -> client(fake).get(task));
            assertTrue(fake.disconnected);
        } finally { timer.shutdownNow(); }
    }

    @Test public void putCannotRestartBudgetAfterGet() throws Exception {
        java.util.concurrent.ScheduledExecutorService timer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
        java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();
        try {
            SyncTask task = new SyncTask(30000, timer, clock::get);
            Fake fake = new Fake();
            WebDavClient client = client(fake);
            WebDavClient.Remote previous = client.get(task);
            clock.set(30_000_000_000L);
            assertThrows(IOException.class, () -> client.put(new byte[0], previous, task));
            assertEquals("GET", fake.getRequestMethod());
        } finally { timer.shutdownNow(); }
    }

    @Test public void boundsKnownUnknownAndUploadSizes() throws Exception {
        Fake known = new Fake(); known.contentLength = WebDavClient.MAX_BYTES + 1L;
        assertThrows(IOException.class, () -> client(known).get());
        Fake unknown = new Fake(); unknown.body = new byte[WebDavClient.MAX_BYTES + 1];
        assertThrows(IOException.class, () -> client(unknown).get());
        assertThrows(IOException.class, () -> client(known).put(new byte[WebDavClient.MAX_BYTES + 1],
                new WebDavClient.Remote(null, null)));
        assertEquals(WebDavClient.MAX_BYTES,
                WebDavClient.readBounded(new ByteArrayInputStream(new byte[WebDavClient.MAX_BYTES])).length);
    }
}
