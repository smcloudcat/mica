package com.mica.browser.dns;

import org.junit.Test;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Loopback-only regression: peer accepts TCP but never answers the TLS handshake. */
public class DohShutdownTest {
    @Test public void closeCancelsHandshakeAndQueuedQueriesWithoutRetry() throws Exception {
        try (ServerSocket server = new ServerSocket()) {
            server.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), 0));
            server.setSoTimeout(2000);
            DohClient client = new DohClient("https://127.0.0.1:" + server.getLocalPort() + "/dns-query", "127.0.0.1");
            ExecutorService queries = Executors.newFixedThreadPool(6);
            ExecutorService closer = Executors.newSingleThreadExecutor();
            Socket accepted = null;
            List<Future<Boolean>> results = new ArrayList<>();
            try {
                results.add(queries.submit(() -> failsClosed(client)));
                accepted = server.accept();
                accepted.setSoTimeout(2000);
                // A TLS record proves query holds its monitor and is blocked in handshake I/O.
                assertEquals(22, accepted.getInputStream().read());
                for (int i = 0; i < 5; i++) results.add(queries.submit(() -> failsClosed(client)));
                Future<?> close = closer.submit(client::closeQuietly);
                close.get(2, TimeUnit.SECONDS);
                for (Future<Boolean> result : results) assertTrue(result.get(2, TimeUnit.SECONDS));
                client.closeQuietly();
                assertTrue("close must be terminal, not reconnect", failsClosed(client));
                assertNull("transport detached", field(client, "rawSocket"));
                assertNull("TLS socket detached", field(client, "sslSocket"));
                server.setSoTimeout(150);
                try {
                    Socket retried = server.accept();
                    retried.close();
                    fail("cancelled query retried the upstream");
                } catch (java.net.SocketTimeoutException expected) { }
            } finally {
                client.closeQuietly();
                if (accepted != null) accepted.close();
                queries.shutdownNow();
                closer.shutdownNow();
                assertTrue(queries.awaitTermination(2, TimeUnit.SECONDS));
                assertTrue(closer.awaitTermination(2, TimeUnit.SECONDS));
            }
        }
    }

    @Test public void closeCancelsBlockedResponseRead() throws Exception {
        try (ServerSocket server = new ServerSocket()) {
            server.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), 0));
            DohClient client = new DohClient("https://127.0.0.1/", "127.0.0.1");
            ExecutorService executor = Executors.newFixedThreadPool(2);
            try (Socket transport = new Socket("127.0.0.1", server.getLocalPort());
                 Socket peer = server.accept()) {
                // Bypass TLS only in this fixture to isolate the real HTTP response read path.
                javax.net.ssl.SSLSocket tls = (javax.net.ssl.SSLSocket)
                        javax.net.ssl.SSLSocketFactory.getDefault().createSocket(
                                "127.0.0.1", server.getLocalPort());
                try (Socket unusedTlsPeer = server.accept()) {
                    setField(client, "rawSocket", transport);
                    setField(client, "sslSocket", tls);
                    setField(client, "in", transport.getInputStream());
                    setField(client, "out", transport.getOutputStream());
                    Future<Boolean> query = executor.submit(() -> failsClosed(client));
                    peer.setSoTimeout(2000);
                    java.io.InputStream input = peer.getInputStream();
                    int matched = 0;
                    byte[] end = new byte[]{13, 10, 13, 10};
                    while (matched < end.length) {
                        int b = input.read();
                        assertTrue(b >= 0);
                        matched = b == end[matched] ? matched + 1 : (b == 13 ? 1 : 0);
                    }
                    for (int i = 0; i < 12; i++) assertTrue(input.read() >= 0);
                    // Query is now waiting for a response the peer deliberately never sends.
                    executor.submit(client::closeQuietly).get(2, TimeUnit.SECONDS);
                    assertTrue(query.get(2, TimeUnit.SECONDS));
                } finally { tls.close(); }
            } finally {
                client.closeQuietly();
                executor.shutdownNow();
                assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));
            }
        }
    }

    private static void setField(Object instance, String name, Object value) throws Exception {
        java.lang.reflect.Field field = instance.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(instance, value);
    }

    @Test public void controlFailureIsContainedAndDoesNotPublishStopped() {
        java.util.concurrent.atomic.AtomicBoolean stopped = new java.util.concurrent.atomic.AtomicBoolean();
        assertFalse(DnsVpnService.runControlSafely(() -> {
            Runnable cleanup = () -> { throw new IllegalStateException("injected cleanup deadline"); };
            cleanup.run();
            stopped.set(true);
        }));
        assertFalse(stopped.get());
        assertTrue(DnsVpnService.runControlSafely(() -> stopped.set(true)));
        assertTrue(stopped.get());
    }

    @Test public void waitsHaveDeadlineAndRestoreInterrupt() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Thread worker = new Thread(() -> {
            try { release.await(); } catch (InterruptedException ignored) { }
        }, "dns-test-blocked");
        worker.start();
        executor.submit(() -> { try { release.await(); } catch (InterruptedException ignored) { } });
        executor.shutdown();
        try {
            Thread.currentThread().interrupt();
            assertFalse(DnsVpnService.joinUntil(worker, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50)));
            assertTrue(Thread.interrupted());
            Thread.currentThread().interrupt();
            assertFalse(DnsVpnService.awaitUntil(executor, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50)));
            assertTrue(Thread.interrupted());
        } finally {
            Thread.interrupted();
            release.countDown();
            worker.join(2000);
            assertFalse(worker.isAlive());
            assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));
        }
        assertTrue(DnsVpnService.joinUntil(worker, System.nanoTime()));
        assertTrue(DnsVpnService.awaitUntil(executor, System.nanoTime()));
    }

    private static boolean failsClosed(DohClient client) {
        try { client.query(new byte[12]); return false; }
        catch (IOException expected) { return true; }
    }

    private static Object field(Object instance, String name) throws Exception {
        java.lang.reflect.Field field = instance.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(instance);
    }
}
