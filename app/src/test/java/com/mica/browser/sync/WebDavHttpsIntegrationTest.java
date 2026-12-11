package com.mica.browser.sync;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** Real TLS/socket integration, with an isolated test-only trust store and loopback server. */
public class WebDavHttpsIntegrationTest {
    // Public fixture credentials and key-store password, never production secrets.
    private static final String USER = "test-user";
    private static final String PASSWORD = "test-password";
    private static final char[] STORE_PASSWORD = "test-only-password".toCharArray();
    private static final String AUTHORIZATION = "Basic " + Base64.getEncoder().encodeToString(
            (USER + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));

    private static final int SOCKET_TIMEOUT_MS = 5000;
    private static final int MAX_HEADER_BYTES = 32 * 1024;
    private SSLServerSocket server;
    private ExecutorService serverExecutor;
    private Thread acceptThread;
    private volatile boolean stopping;
    private final Set<SSLSocket> connections = ConcurrentHashMap.newKeySet();
    private final AtomicReference<Throwable> serverFailure = new AtomicReference<>();
    private SSLSocketFactory socketFactory;
    private String origin;
    private final Object stateLock = new Object();
    private byte[] body;
    private int version;
    private final AtomicInteger unauthorized = new AtomicInteger();
    private final AtomicInteger conflicts = new AtomicInteger();
    private final AtomicInteger redirectedRequests = new AtomicInteger();
    private final AtomicInteger redirectResponses = new AtomicInteger();
    private volatile String lastIfMatch;
    private volatile String lastIfNoneMatch;

    @Before public void startLoopbackHttpsServer() throws Exception {
        KeyStore serverKeys = KeyStore.getInstance("PKCS12");
        try (InputStream input = getClass().getResourceAsStream("/sync/localhost-test.p12")) {
            assertNotNull("Missing test-only TLS fixture", input);
            serverKeys.load(input, STORE_PASSWORD);
        }
        X509Certificate certificate = (X509Certificate) serverKeys.getCertificate("localhost-test");
        certificate.checkValidity();
        certificate.checkValidity(Date.from(Instant.parse("2026-12-06T00:00:00Z")));
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(serverKeys, STORE_PASSWORD);
        SSLContext serverTls = SSLContext.getInstance("TLS");
        serverTls.init(keys.getKeyManagers(), null, null);

        KeyStore trustedCertificates = KeyStore.getInstance(KeyStore.getDefaultType());
        trustedCertificates.load(null, null);
        trustedCertificates.setCertificateEntry("localhost-test", certificate);
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(trustedCertificates);
        SSLContext clientTls = SSLContext.getInstance("TLS");
        clientTls.init(null, trust.getTrustManagers(), null);
        socketFactory = clientTls.getSocketFactory();

        server = (SSLServerSocket) serverTls.getServerSocketFactory().createServerSocket();
        server.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), 0));
        serverExecutor = Executors.newFixedThreadPool(4);
        origin = "https://127.0.0.1:" + server.getLocalPort();
        acceptThread = new Thread(this::acceptConnections, "webdav-test-accept");
        acceptThread.start();
    }

    private void acceptConnections() {
        try {
            while (!stopping) {
                SSLSocket socket = (SSLSocket) server.accept();
                connections.add(socket);
                serverExecutor.execute(() -> {
                    try (SSLSocket connection = socket) {
                        connection.setSoTimeout(SOCKET_TIMEOUT_MS);
                        connection.startHandshake();
                        handle(new TestExchange(connection));
                    } catch (Exception failure) {
                        if (!stopping) serverFailure.compareAndSet(null, failure);
                    } finally {
                        connections.remove(socket);
                    }
                });
            }
        } catch (Exception failure) {
            if (!stopping) serverFailure.compareAndSet(null, failure);
        }
    }

    @After public void stopLoopbackHttpsServer() throws Exception {
        stopping = true;
        if (server != null) server.close();
        if (acceptThread != null) {
            acceptThread.join(SOCKET_TIMEOUT_MS);
            assertFalse("Server accept thread did not terminate", acceptThread.isAlive());
        }
        // Closing accepted sockets also unblocks TLS handshakes and request reads.
        for (SSLSocket connection : connections) connection.close();
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
            assertTrue("Server executor did not terminate", serverExecutor.awaitTermination(5, TimeUnit.SECONDS));
        }
        if (serverFailure.get() != null) throw new AssertionError("Loopback HTTPS server failed", serverFailure.get());
    }

    private WebDavClient client(String path, String password) {
        return new WebDavClient(origin + path, USER, password, url -> {
            // Explicitly bypass machine proxies; retain the platform hostname verifier.
            HttpsURLConnection connection = (HttpsURLConnection) url.openConnection(Proxy.NO_PROXY);
            connection.setSSLSocketFactory(socketFactory);
            return connection;
        });
    }

    private WebDavClient client() { return client("/sync.json", PASSWORD); }

    @Test public void createsDownloadsAndConditionallyOverwritesOverRealHttps() throws Exception {
        WebDavClient client = client();
        WebDavClient.Remote missing = client.get();
        assertNull(missing.body);
        assertNull(missing.etag);
        byte[] original = "{\"title\":\"测试书签\"}".getBytes(StandardCharsets.UTF_8);
        client.put(original, missing);
        assertEquals("*", lastIfNoneMatch);
        assertNull(lastIfMatch);
        WebDavClient.Remote first = client.get();
        assertArrayEquals(original, first.body);
        assertEquals("\"v1\"", first.etag);
        byte[] replacement = "{\"title\":\"updated\"}".getBytes(StandardCharsets.UTF_8);
        client.put(replacement, first);
        assertEquals(first.etag, lastIfMatch);
        assertNull(lastIfNoneMatch);
        WebDavClient.Remote second = client.get();
        assertArrayEquals(replacement, second.body);
        assertEquals("\"v2\"", second.etag);
        assertEquals(0, conflicts.get());
        assertEquals(0, unauthorized.get());
    }

    @Test public void concurrentCreatesYieldExactlyOne412WithoutClobberingWinner() throws Exception {
        raceUploads(client().get());
    }

    @Test public void concurrentUpdatesYieldExactlyOne412WithoutClobberingWinner() throws Exception {
        WebDavClient client = client();
        client.put("seed".getBytes(StandardCharsets.UTF_8), client.get());
        raceUploads(client.get());
    }

    private void raceUploads(WebDavClient.Remote previous) throws Exception {
        ExecutorService writers = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        byte[] left = "left-writer".getBytes(StandardCharsets.UTF_8);
        byte[] right = "right-writer".getBytes(StandardCharsets.UTF_8);
        try {
            Future<Boolean> first = writers.submit(() -> uploadAfterBarrier(previous, left, ready, start));
            Future<Boolean> second = writers.submit(() -> uploadAfterBarrier(previous, right, ready, start));
            assertTrue("Writers were not ready", ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            boolean firstWon = first.get(20, TimeUnit.SECONDS);
            boolean secondWon = second.get(20, TimeUnit.SECONDS);
            assertTrue("Exactly one conditional PUT must win", firstWon ^ secondWon);
            assertEquals("The losing PUT must receive HTTP 412", 1, conflicts.get());
            WebDavClient.Remote result = client().get();
            assertArrayEquals(firstWon ? left : right, result.body);
            assertEquals(previous.body == null ? "\"v1\"" : "\"v2\"", result.etag);
        } finally {
            start.countDown();
            writers.shutdownNow();
            assertTrue("Writer executor did not terminate", writers.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private boolean uploadAfterBarrier(WebDavClient.Remote previous, byte[] data,
                                       CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) throw new IOException("Writer barrier timed out");
        try {
            client().put(data, previous);
            return true;
        } catch (WebDavClient.ConflictException expected) {
            return false;
        }
    }

    @Test public void neverFollowsGetOrPutRedirectsOverRealHttps() throws Exception {
        for (int status : new int[]{301, 302, 303, 307, 308}) {
            WebDavClient client = client("/redirect/" + status, PASSWORD);
            assertThrows(IOException.class, client::get);
            assertThrows(IOException.class, () -> client.put(new byte[]{1}, new WebDavClient.Remote(null, null)));
        }
        assertEquals(10, redirectResponses.get());
        assertEquals("Redirect targets must never receive requests or credentials", 0, redirectedRequests.get());
        assertNull(client().get().body);
    }

    @Test public void wrongBasicCredentialsReceive401AndCannotReadOrWrite() throws Exception {
        WebDavClient valid = client();
        byte[] original = "private-test-data".getBytes(StandardCharsets.UTF_8);
        valid.put(original, valid.get());
        WebDavClient invalid = client("/sync.json", "wrong-test-password");
        IOException getError = assertThrows(IOException.class, invalid::get);
        IOException putError = assertThrows(IOException.class,
                () -> invalid.put(new byte[]{9}, new WebDavClient.Remote(null, null)));
        assertEquals("Both bad-credential requests must receive HTTP 401", 2, unauthorized.get());
        assertFalse(getError.getMessage().contains(origin));
        assertFalse(putError.getMessage().contains("wrong-test-password"));
        assertArrayEquals(original, valid.get().body);
        assertEquals("\"v1\"", valid.get().etag);
    }

    private void handle(TestExchange exchange) throws IOException {
        try {
            String path = exchange.path;
            if ("/redirect-target.json".equals(path)) redirectedRequests.incrementAndGet();
            if (!AUTHORIZATION.equals(exchange.requestHeaders.get("Authorization"))) {
                unauthorized.incrementAndGet();
                exchange.responseHeaders.put("WWW-Authenticate", "Basic realm=\"test-only\"");
                respond(exchange, 401, null);
                return;
            }
            if (path.startsWith("/redirect/")) {
                // Consume streaming PUT bodies before replying, as a real server would.
                readBody(exchange);
                exchange.responseHeaders.put("Location", origin + "/redirect-target.json");
                redirectResponses.incrementAndGet();
                respond(exchange, Integer.parseInt(path.substring("/redirect/".length())), null);
                return;
            }
            if (!"/sync.json".equals(path) && !"/redirect-target.json".equals(path)) {
                respond(exchange, 404, null);
                return;
            }
            if ("GET".equals(exchange.method)) {
                synchronized (stateLock) {
                    if (body == null) respond(exchange, 404, null);
                    else {
                        exchange.responseHeaders.put("ETag", etag());
                        respond(exchange, 200, body);
                    }
                }
            } else if ("PUT".equals(exchange.method)) {
                byte[] uploaded = readBody(exchange);
                synchronized (stateLock) {
                    lastIfMatch = exchange.requestHeaders.get("If-Match");
                    lastIfNoneMatch = exchange.requestHeaders.get("If-None-Match");
                    boolean allowed = body == null
                            ? "*".equals(lastIfNoneMatch) && lastIfMatch == null
                            : etag().equals(lastIfMatch) && lastIfNoneMatch == null;
                    if (!allowed) {
                        conflicts.incrementAndGet();
                        respond(exchange, 412, null);
                        return;
                    }
                    boolean created = body == null;
                    body = uploaded;
                    version++;
                    exchange.responseHeaders.put("ETag", etag());
                    respond(exchange, created ? 201 : 204, null);
                }
            } else respond(exchange, 405, null);
        } finally {
            exchange.close();
        }
    }

    private String etag() { return "\"v" + version + "\""; }

    private static byte[] readBody(TestExchange exchange) {
        return exchange.requestBody;
    }

    private static void respond(TestExchange exchange, int status, byte[] data) throws IOException {
        OutputStream output = exchange.socket.getOutputStream();
        StringBuilder headers = new StringBuilder("HTTP/1.1 ").append(status).append(" Test response\r\n")
                .append("Connection: close\r\n")
                .append("Content-Length: ").append(data == null ? 0 : data.length).append("\r\n");
        for (Map.Entry<String, String> header : exchange.responseHeaders.entrySet()) {
            headers.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
        }
        output.write(headers.append("\r\n").toString().getBytes(StandardCharsets.US_ASCII));
        if (data != null) output.write(data);
        output.flush();
    }

    /** Deliberately minimal HTTP/1.1: one fixed-length request per TLS connection. */
    private static final class TestExchange {
        final SSLSocket socket;
        final String method;
        final String path;
        final Map<String, String> requestHeaders = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        final Map<String, String> responseHeaders = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        final byte[] requestBody;

        TestExchange(SSLSocket socket) throws IOException {
            this.socket = socket;
            InputStream input = socket.getInputStream();
            int[] remaining = {MAX_HEADER_BYTES};
            String[] request = readLine(input, remaining).split(" ", -1);
            if (request.length != 3 || !"HTTP/1.1".equals(request[2]) || !request[1].startsWith("/")) {
                throw new IOException("Invalid test request line");
            }
            method = request[0];
            path = request[1];
            String line;
            while (!(line = readLine(input, remaining)).isEmpty()) {
                int colon = line.indexOf(':');
                if (colon <= 0) throw new IOException("Invalid test request header");
                String name = line.substring(0, colon).trim();
                if (requestHeaders.put(name, line.substring(colon + 1).trim()) != null) {
                    throw new IOException("Duplicate test request header");
                }
            }
            if (requestHeaders.containsKey("Transfer-Encoding")) {
                throw new IOException("Test server only supports fixed-length bodies");
            }
            int length;
            try {
                length = Integer.parseInt(requestHeaders.getOrDefault("Content-Length", "0"));
            } catch (NumberFormatException failure) {
                throw new IOException("Invalid test request length", failure);
            }
            if (length < 0 || length > WebDavClient.MAX_BYTES) throw new IOException("Test request body too large");
            requestBody = new byte[length];
            int offset = 0;
            while (offset < length) {
                int count = input.read(requestBody, offset, length - offset);
                if (count == -1) throw new EOFException("Incomplete test request body");
                offset += count;
            }
        }

        void close() throws IOException { socket.close(); }

        private static String readLine(InputStream input, int[] remaining) throws IOException {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            while (remaining[0]-- > 0) {
                int next = input.read();
                if (next == -1) throw new EOFException("Incomplete test request headers");
                if (next == '\n') {
                    byte[] bytes = line.toByteArray();
                    if (bytes.length == 0 || bytes[bytes.length - 1] != '\r') {
                        throw new IOException("Invalid test request line ending");
                    }
                    return new String(bytes, 0, bytes.length - 1, StandardCharsets.US_ASCII);
                }
                line.write(next);
            }
            throw new IOException("Test request headers too large");
        }
    }
}
