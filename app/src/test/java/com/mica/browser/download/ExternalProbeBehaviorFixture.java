package com.mica.browser.download;

import com.mica.browser.update.UpdateTask;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Standalone JVM fixture: real ping/owner/task, fake transport blocks until disconnect. */
public final class ExternalProbeBehaviorFixture {
    private static final Queue<Fake> replies = new ArrayDeque<>();
    private static int opened;
    private static final class Fake extends HttpURLConnection {
        final boolean body;
        final int code;
        final CountDownLatch entered = new CountDownLatch(1), stopped = new CountDownLatch(1);
        boolean disconnected, streamClosed;
        Fake(boolean body, int code) throws Exception {
            super(new URL("http://127.0.0.1:8899/ping")); this.body = body; this.code = code;
        }
        public void connect() { }
        public boolean usingProxy() { return false; }
        public void disconnect() { disconnected = true; stopped.countDown(); }
        private void block() throws IOException {
            entered.countDown();
            try {
                if (!stopped.await(2, TimeUnit.SECONDS)) throw new AssertionError("Transport not disconnected");
            } catch (InterruptedException e) { throw new IOException(e); }
            throw new IOException("Disconnected");
        }
        public int getResponseCode() throws IOException { if (!body && code == 200) block(); return code; }
        public InputStream getInputStream() {
            return new InputStream() {
                public int read() throws IOException { block(); return -1; }
                public int read(byte[] b, int o, int n) throws IOException { return read(); }
                public void close() { streamClosed = true; }
            };
        }
    }
    private static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private static Fake enqueue(boolean body, int code) throws Exception {
        Fake fake = new Fake(body, code); replies.add(fake); return fake;
    }
    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> "http".equals(protocol) ? new URLStreamHandler() {
            protected URLConnection openConnection(URL url, Proxy proxy) throws IOException { return openConnection(url); }
            protected URLConnection openConnection(URL url) throws IOException {
                opened++; Fake fake = replies.poll();
                if (fake == null) throw new IOException("Unexpected request"); return fake;
            }
        } : null);
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            for (boolean body : new boolean[]{false, true}) {
                ExternalProbeOwner owner = new ExternalProbeOwner();
                UpdateTask task = owner.begin();
                require(owner.begin() == null, "Same owner must be single-flight");
                Fake fake = enqueue(body, 200);
                Future<?> result = worker.submit(() -> {
                    require(!ExternalDownloader.pingWithPort(8899, task).ok, "Cancelled result must fail");
                    task.finish();
                });
                require(fake.entered.await(1, TimeUnit.SECONDS), "Transport never entered");
                owner.close(); result.get(1, TimeUnit.SECONDS);
                require(fake.disconnected, "Close must disconnect blocked transport");
                require(!body || fake.streamClosed, "Blocked body stream must be closed");
                require(!owner.complete(task) && owner.begin() == null, "Closed owner must be silent");
                ExternalProbeOwner next = new ExternalProbeOwner();
                UpdateTask fresh = next.begin();
                require(fresh != null, "Old probe must not lock a new panel"); next.close(); fresh.finish();
            }
            for (boolean body : new boolean[]{false, true}) {
                Fake timeout = enqueue(body, 200);
                UpdateTask deadline = new UpdateTask(100);
                long start = System.nanoTime();
                require(!ExternalDownloader.pingWithPort(8899, deadline).ok, "Deadline must fail");
                require(timeout.disconnected && TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1500,
                        "Total deadline must abort headers/body"); deadline.finish();
            }
            UpdateTask cancelled = new UpdateTask(1000); cancelled.cancel(); int before = opened;
            require(!ExternalDownloader.pingWithPort(8899, cancelled).ok && opened == before,
                    "Pre-cancelled probe must not open network"); cancelled.finish();
            Fake rejected = enqueue(false, 503); UpdateTask failure = new UpdateTask(1000);
            require(!ExternalDownloader.pingWithPort(8899, failure).ok && rejected.disconnected,
                    "Non-200 must fail and clean connection"); failure.finish();
            ExternalProbeOwner completed = new ExternalProbeOwner(); UpdateTask queued = completed.begin();
            queued.finish(); completed.close();
            require(!completed.complete(queued), "Dismiss after finish must suppress queued callback");
            ExternalProbeOwner good = new ExternalProbeOwner(); UpdateTask done = good.begin(); done.finish();
            require(good.complete(done) && !good.complete(done), "Live owner delivers once");
            UpdateTask retry = good.begin(); require(retry != null, "Completed owner permits retry");
            good.close(); retry.finish();
            System.out.println("PASS: probe header/body disconnect, stream close, total deadline, pre-cancel, error cleanup, per-owner single-flight, stale queued callback, retry");
        } finally { worker.shutdownNow(); }
    }
}
