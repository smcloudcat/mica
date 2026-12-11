package com.mica.browser.download;

import android.test.AndroidTestCase;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.CookieHandler;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Real Android HttpURLConnection + org.json; no mocked transport or extra test dependencies. */
public final class ExternalDownloaderHttpDeviceTest extends AndroidTestCase {
    public void testDefaultCookieOmissionAndQueryTokenCompatibility() throws Exception {
        // Tests the production default constant and real HTTP omission, not a live prefs store.
        assertFalse(ExternalDownloader.DEFAULT_SHARE_COOKIES);
        try (LocalHttp server = new LocalHttp(200, "", "{\"ok\":true,\"id\":\"fixture\"}")) {
            assertEquals("fixture", ExternalDownloader.submitWithSettings(
                    server.port(), "fixture token+&", ExternalDownloader.DEFAULT_SHARE_COOKIES, request()));
            Captured captured = server.take();
            assertEquals("POST /add?token=fixture+token%2B%26 HTTP/1.1", captured.firstLine);
            assertFalse(new JSONObject(captured.body).has("cookie"));
            assertFalse(captured.headers.toLowerCase(Locale.ROOT).contains("\ncookie:"));
            assertFalse(captured.headers.toLowerCase(Locale.ROOT).contains("\ncookie2:"));
            assertEquals("https://example.invalid/fixture.zip",
                    new JSONObject(captured.body).getString("url"));
        }
    }

    public void testAmbientHttpCookieHandlerFailsClosed() throws Exception {
        CookieHandler previous = CookieHandler.getDefault();
        try (LocalHttp server = new LocalHttp(200, "", "{\"ok\":true,\"id\":\"fixture\"}")) {
            java.net.CookieManager ambient = new java.net.CookieManager();
            ambient.getCookieStore().add(new java.net.URI(server.endpoint()),
                    new java.net.HttpCookie("ambient", "synthetic"));
            CookieHandler.setDefault(ambient);
            try {
                ExternalDownloader.submitWithSettings(server.port(), "fixture-token", false, request());
                fail("Ambient HTTP cookies must not be sent");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("cookie handler"));
            }
            assertEquals(0, server.connections.get());
        } finally {
            CookieHandler.setDefault(previous);
        }
    }

    public void testExplicitGlobalOptInAndRevocation() throws Exception {
        try (LocalHttp server = new LocalHttp(200, "", "{\"ok\":true,\"id\":\"fixture\"}")) {
            ExternalDownloader.Request req = request();
            ExternalDownloader.submitWithSettings(server.port(), "fixture-token", true, req);
            assertEquals("fixture-session=synthetic", new JSONObject(server.take().body).getString("cookie"));
            // Reusing a captured Request must not bypass the next dispatch's disabled setting.
            ExternalDownloader.submitWithSettings(server.port(), "fixture-token", false, req);
            assertFalse(new JSONObject(server.take().body).has("cookie"));
        }
    }

    public void testSubmitRejectsAllRedirectsWithoutContactingLocation() throws Exception {
        for (int code : new int[]{301, 302, 303, 307, 308}) {
            try (LocalHttp destination = new LocalHttp(200, "", "{\"ok\":true,\"id\":\"leaked\"}");
                 LocalHttp source = new LocalHttp(code, destination.endpoint(), "")) {
                try {
                    ExternalDownloader.submitWithSettings(source.port(), "fixture-token", true, request());
                    fail("Redirect must fail: " + code);
                } catch (IllegalStateException expected) {
                    assertTrue(expected.getMessage().startsWith("HTTP " + code));
                }
                assertTrue(source.take().firstLine.startsWith("POST /add?token=fixture-token "));
                assertEquals("Location must never receive token/body", 0, destination.connections.get());
            }
        }
    }

    public void testPingRejectsAllRedirectsWithoutContactingLocation() throws Exception {
        for (int code : new int[]{301, 302, 303, 307, 308}) {
            try (LocalHttp destination = new LocalHttp(200, "", "{\"ok\":true,\"app\":\"felldl\"}");
                 LocalHttp source = new LocalHttp(code, destination.endpoint(), "")) {
                assertFalse(ExternalDownloader.pingWithPort(source.port()).ok);
                assertEquals("GET /ping HTTP/1.1", source.take().firstLine);
                assertEquals(0, destination.connections.get());
            }
        }
    }

    public void testDirectPingStillWorks() throws Exception {
        try (LocalHttp server = new LocalHttp(200, "", "{\"ok\":true,\"app\":\"felldl\",\"version\":\"fixture\"}")) {
            ExternalDownloader.PingResult result = ExternalDownloader.pingWithPort(server.port());
            assertTrue(result.ok);
            assertEquals("fixture", result.version);
            assertEquals("GET /ping HTTP/1.1", server.take().firstLine);
        }
    }

    private static ExternalDownloader.Request request() {
        ExternalDownloader.Request req = new ExternalDownloader.Request("https://example.invalid/fixture.zip");
        req.cookie = "fixture-session=synthetic";
        req.userAgent = "fixture-agent";
        return req;
    }

    private static final class Captured {
        final String firstLine;
        final String headers;
        final String body;
        Captured(String headers, String body) {
            this.firstLine = headers.substring(0, headers.indexOf("\r\n"));
            this.headers = headers;
            this.body = body;
        }
    }

    private static final class LocalHttp implements AutoCloseable {
        final ServerSocket listener;
        final AtomicInteger connections = new AtomicInteger();
        final BlockingQueue<Captured> requests = new LinkedBlockingQueue<>();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread worker;
        volatile boolean closed;

        LocalHttp(int code, String location, String body) throws Exception {
            listener = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
            worker = new Thread(() -> {
                while (!closed) {
                    try (Socket socket = listener.accept()) {
                        connections.incrementAndGet();
                        socket.setSoTimeout(3000);
                        InputStream in = socket.getInputStream();
                        ByteArrayOutputStream header = new ByteArrayOutputStream();
                        int n;
                        while ((n = in.read()) != -1) {
                            header.write(n);
                            byte[] bytes = header.toByteArray();
                            int len = bytes.length;
                            if (len >= 4 && bytes[len - 4] == '\r' && bytes[len - 3] == '\n'
                                    && bytes[len - 2] == '\r' && bytes[len - 1] == '\n') break;
                            if (len > 65536) throw new IllegalStateException("oversized fixture header");
                        }
                        // pingWithPort first performs a TCP-only reachability probe.
                        if (header.size() == 0) continue;
                        String headers = new String(header.toByteArray(), StandardCharsets.ISO_8859_1);
                        int length = 0;
                        for (String line : headers.split("\r\n")) {
                            if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                                length = Integer.parseInt(line.substring(line.indexOf(':') + 1).trim());
                            }
                        }
                        ByteArrayOutputStream payload = new ByteArrayOutputStream();
                        for (int i = 0; i < length; i++) {
                            int b = in.read();
                            if (b == -1) throw new IllegalStateException("truncated fixture body");
                            payload.write(b);
                        }
                        requests.add(new Captured(headers,
                                new String(payload.toByteArray(), StandardCharsets.UTF_8)));
                        byte[] response = body.getBytes(StandardCharsets.UTF_8);
                        String head = "HTTP/1.1 " + code + " Fixture\r\nContent-Type: application/json\r\n"
                                + "Content-Length: " + response.length + "\r\nConnection: close\r\n"
                                + (location.isEmpty() ? "" : "Location: " + location + "\r\n") + "\r\n";
                        OutputStream out = socket.getOutputStream();
                        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
                        out.write(response);
                        out.flush();
                    } catch (Throwable t) {
                        if (!closed) failure.compareAndSet(null, t);
                    }
                }
            }, "external-download-http-fixture");
            worker.start();
        }

        int port() { return listener.getLocalPort(); }
        String endpoint() { return "http://127.0.0.1:" + port() + "/redirect-target"; }
        Captured take() throws Exception {
            Captured result = requests.poll(5, TimeUnit.SECONDS);
            if (result == null) throw new AssertionError("No HTTP request; fixture failure=" + failure.get());
            return result;
        }
        @Override public void close() throws Exception {
            closed = true;
            listener.close();
            worker.join(4000);
            if (worker.isAlive()) throw new AssertionError("Fixture worker did not terminate");
            if (failure.get() != null) throw new AssertionError("Fixture failed", failure.get());
        }
    }
}
