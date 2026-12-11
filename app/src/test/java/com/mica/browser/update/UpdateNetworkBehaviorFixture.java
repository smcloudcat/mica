package com.mica.browser.update;

import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.*;

/** Standalone JVM behavior fixture: javac UpdateTask/UpdateTransport/UpdatePolicy plus this file. */
public final class UpdateNetworkBehaviorFixture {
    private static final Queue<Fake> responses = new ArrayDeque<>();
    private static int opened;
    private static final ScheduledThreadPoolExecutor TIMER = new ScheduledThreadPoolExecutor(1);
    private static UpdateTask task(long budgetMillis) { return new UpdateTask(budgetMillis, TIMER); }
    private static class Fake extends HttpURLConnection {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch stopped = new CountDownLatch(1);
        final boolean headersBlock, bodyBlock;
        final int code;
        volatile boolean disconnected;
        Fake(boolean headersBlock, boolean bodyBlock, int code) throws Exception {
            super(new URL("https://fixture.test/update"));
            this.headersBlock = headersBlock; this.bodyBlock = bodyBlock; this.code = code;
        }
        public void disconnect() { disconnected = true; stopped.countDown(); }
        public boolean usingProxy() { return false; }
        public void connect() {}
        void awaitStop() throws IOException {
            entered.countDown();
            try {
                if (!stopped.await(3, TimeUnit.SECONDS)) throw new AssertionError("Blocked operation was not aborted");
            } catch (InterruptedException e) { throw new IOException(e); }
            throw new IOException("disconnected");
        }
        public int getResponseCode() throws IOException { if (headersBlock) awaitStop(); return code; }
        public String getHeaderField(String key) { return "Location".equals(key) ? "https://fixture.test/next" : null; }
        public long getContentLengthLong() { return bodyBlock ? -1 : 3; }
        public InputStream getInputStream() {
            return bodyBlock ? new InputStream() {
                public int read() throws IOException { awaitStop(); return -1; }
                public int read(byte[] b, int o, int n) throws IOException { return read(); }
            } : new ByteArrayInputStream(new byte[]{1, 2, 3});
        }
    }
    private static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private static void failure(RunnableWithException operation) throws Exception {
        try { operation.run(); throw new AssertionError("Expected failure"); }
        catch (IOException | SecurityException | IllegalArgumentException expected) { }
    }
    interface RunnableWithException { void run() throws Exception; }
    private static Fake enqueue(boolean h, boolean b, int c) throws Exception {
        Fake fake = new Fake(h, b, c); responses.add(fake); return fake;
    }
    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> "https".equals(protocol) ? new URLStreamHandler() {
            protected URLConnection openConnection(URL url) throws IOException {
                opened++;
                Fake next = responses.poll();
                if (next == null) throw new IOException("Unexpected fixture request");
                return next;
            }
        } : null);
        File directory = Files.createTempDirectory("update-network-test").toFile();
        File target = new File(directory, "update.apk");
        try {
            Fake headers = enqueue(true, false, 200);
            UpdateTask deadline = task(100);
            long start = System.nanoTime();
            failure(() -> UpdateTransport.download("https://fixture.test/update", target, null, deadline));
            require(headers.disconnected, "Deadline must disconnect blocked headers");
            require(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1500, "Total deadline exceeded tolerance");
            int before = opened;
            failure(() -> UpdateTransport.open("https://fixture.test/fallback", 8000, deadline));
            require(opened == before, "Expired operation must not open fallback");
            deadline.finish();

            Fake body = enqueue(false, true, 200);
            UpdateTask cancel = task(3000);
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                Future<?> worker = executor.submit(() -> {
                    try { failure(() -> UpdateTransport.download("https://fixture.test/update", target, null, cancel)); }
                    catch (Exception e) { throw new RuntimeException(e); }
                });
                require(body.entered.await(1, TimeUnit.SECONDS), "Body fixture did not begin");
                cancel.cancel(); worker.get(1, TimeUnit.SECONDS);
                require(body.disconnected && cancel.isCancelled(), "Cancel must abort body immediately");
                require(!target.exists(), "Cancelled download must not publish target");
            } finally { cancel.finish(); executor.shutdownNow(); }

            Fake redirect = enqueue(false, false, 302);
            Fake stalled = enqueue(true, false, 200);
            UpdateTask chain = task(100);
            failure(() -> UpdateTransport.download("https://fixture.test/start", target, null, chain));
            require(redirect.disconnected && stalled.disconnected, "Redirect chain must clean every connection");
            chain.finish();

            Fake success = enqueue(false, false, 200);
            UpdateTask good = task(1000);
            UpdateTransport.download("https://fixture.test/update", target, null, good);
            good.finish();
            require(target.length() == 3 && success.disconnected, "Success must commit and disconnect");
            require(directory.list().length == 1, "Temporary files leaked");
            good.cancel();
            require(good.isCancelled(), "Cancel after finish must suppress queued callbacks");
            UpdateTask rejected = task(1000);
            before = opened;
            failure(() -> UpdateTransport.open("http://fixture.test/insecure", 8000, rejected));
            require(opened == before, "HTTP must fail before opening connection");
            rejected.finish();
            UpdateTask preCancelled = task(1000);
            preCancelled.cancel();
            Fake notAttached = new Fake(false, false, 200);
            failure(() -> preCancelled.attach(notAttached));
            require(notAttached.disconnected, "Cancel-before-attach must close new connection");
            preCancelled.finish();
            UpdateTask ownership = task(1000);
            Fake old = new Fake(false, false, 200), current = new Fake(false, false, 200);
            ownership.attach(old); ownership.detach(old); ownership.attach(current);
            ownership.detach(old); ownership.cancel();
            require(current.disconnected, "Stale detach must not lose active connection");
            ownership.finish();
            System.out.println("PASS: deadline headers/body, fallback budget, redirect cleanup, cancellation, commit, HTTPS, attachment races");
        } finally {
            TIMER.shutdownNow();
            for (File file : directory.listFiles()) file.delete();
            directory.delete();
        }
    }
}
