package cn.czzu.mica;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import com.google.gson.reflect.TypeToken;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.Call;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Range downloader scoped to the visible Activity. It intentionally is not a persistent background service. */
final class MicaDownloads {
    static final long MAX_FILE = 128L * 1024 * 1024 * 1024;
    private static final class RangeUnsupported extends java.io.IOException { RangeUnsupported() { super("服务器忽略分段请求，回退单连接"); } }
    static class Segment { long start, end, done; Segment(long start, long end) { this.start = start; this.end = end; } }
    static class Item {
        String id = UUID.randomUUID().toString(), url, name, status = "queued", error, validator, finalUrl;
        long total, received;
        int connections = 1;
        boolean ranged;
        List<Segment> segments = new ArrayList<>();
        transient volatile boolean cancelled;
        transient AtomicLong bytes = new AtomicLong();
        transient List<Call> calls = new CopyOnWriteArrayList<>();
        transient List<Long> samples = new CopyOnWriteArrayList<>();
        transient long started, lastBytes, lastSample, speed;
    }
    private static final Pattern RANGE = Pattern.compile("^bytes (\\d+)-(\\d+)/(\\d+)$");
    private final MainActivity owner;
    private final File directory, metadata;
    private final List<Item> items = new ArrayList<>();
    private final ExecutorService queue = Executors.newFixedThreadPool(2);
    private final Map<String, Future<?>> running = new ConcurrentHashMap<>();
    private final PowerManager.WakeLock wakeLock;
    private final NotificationManager notifications;
    MicaDownloads(MainActivity owner) {
        this.owner = owner;
        File external = owner.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS); directory = external == null ? new File(owner.getFilesDir(), "downloads") : external;
        if (!directory.isDirectory()) directory.mkdirs(); metadata = new File(owner.getFilesDir(), "downloads.json");
        wakeLock = ((PowerManager) owner.getSystemService(android.content.Context.POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Mica:ForegroundDownloads"); wakeLock.setReferenceCounted(true);
        notifications = owner.getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel("mica-downloads", "Mica 前台下载进度", NotificationManager.IMPORTANCE_LOW));
        load();
    }
    File directory() { return directory; }
    private File partial(Item item) { return new File(directory, item.id + ".part"); }
    private File finished(Item item) { return new File(directory, item.id + "-" + item.name); }
    private synchronized void load() {
        if (!metadata.isFile()) return;
        try (InputStream in = new FileInputStream(metadata)) {
            List<Item> saved = SafeHttp.JSON.fromJson(SafeHttp.text(SafeHttp.limited(in, 2 * 1024 * 1024)), new TypeToken<List<Item>>(){}.getType());
            if (saved == null) return;
            for (Item item : saved) {
                if (items.size() >= 200 || item == null || item.id == null || !item.id.matches("[a-f0-9-]{36}") || !SafeHttp.webUrl(item.url)) continue;
                item.name = SafeHttp.filename(item.name); item.calls = new CopyOnWriteArrayList<>(); item.bytes = new AtomicLong(); item.cancelled = false;
                item.samples = new CopyOnWriteArrayList<>();
                if ("completed".equals(item.status) && finished(item).isFile()) { item.received = finished(item).length(); item.total = item.received; item.bytes.set(item.received); }
                else { item.status = "paused"; item.error = "上次会话已结束；继续时校验服务器后重新下载"; item.segments = new ArrayList<>(); item.bytes.set(0); item.received = 0; item.validator = null; item.finalUrl = null; item.ranged = false; partial(item).delete(); }
                items.add(item);
            }
        } catch (Exception ignored) { /* Corrupt metadata cannot create paths or restore a running job. */ }
    }
    String add(String raw) throws Exception {
        HttpUrl url = SafeHttp.url(raw, false);
        SafeHttp.publicHost(url);
        return enqueue(url);
    }
    private synchronized String enqueue(HttpUrl url) {
        SafeHttp.requireNetwork();
        if (items.size() >= 200) throw new IllegalStateException("下载任务已达上限，请清理旧任务");
        Item item = new Item(); item.url = url.toString(); item.name = SafeHttp.filename(url.pathSegments().get(url.pathSegments().size() - 1));
        item.bytes = new AtomicLong(); item.calls = new CopyOnWriteArrayList<>(); items.add(0, item); schedule(item); save(); owner.downloadsChanged(); return item.id;
    }
    synchronized Item byId(String id) { for (Item item : items) if (item.id.equals(id)) return item; throw new IllegalArgumentException("下载任务不存在"); }
    synchronized File completed(String id) {
        Item item = byId(id); if (!"completed".equals(item.status) || !finished(item).isFile()) throw new IllegalStateException("文件尚未完成或已被移除"); return finished(item);
    }
    private final DownloadGate gate=new DownloadGate();
    void setRateLimit(int kib) { gate.set(kib); }
    synchronized Map<String,Integer> batch(List<String> ids, String command) {
        if ("resume".equals(command) || "retry".equals(command)) SafeHttp.requireNetwork();
        if (queue.isShutdown() || !DownloadGate.supports(command) || ids==null || ids.isEmpty() || ids.size()>100
                || ids.stream().anyMatch(id->id==null || id.isBlank() || id.length()>64) || new java.util.HashSet<>(ids).size()!=ids.size())
            throw new IllegalArgumentException("请选择 1 至 100 个不同的下载任务");
        int changed=0;
        for (Item item:new ArrayList<>(items)) {
            if (!ids.contains(item.id) || !DownloadGate.eligible(command,item.status)) continue;
            if ("removeCompleted".equals(command)) items.remove(item);
            else if ("pause".equals(command)) pause(item);
            else {
                if (running.containsKey(item.id)) continue;
                item.cancelled=false; item.error=null; item.status="queued"; schedule(item);
            }
            changed++;
        }
        if (changed>0) {save(); owner.downloadsChanged(); postNotification();}
        return Map.of("changed",changed,"skipped",ids.size()-changed);
    }
    synchronized void action(String id, String command) throws Exception {
        Item item = byId(id);
        if (command.equals("pause")) { pause(item); save(); owner.downloadsChanged(); return; }
        if (command.equals("remove") || command.equals("cancel")) {
            pause(item); items.remove(item); partial(item).delete(); save(); owner.downloadsChanged(); return;
        }
        if (command.equals("resume") || command.equals("retry")) {
            SafeHttp.requireNetwork();
            if ("completed".equals(item.status) || running.containsKey(id)) return;
            item.cancelled = false; item.error = null; item.status = "queued"; schedule(item); save(); owner.downloadsChanged(); return;
        }
        throw new IllegalArgumentException("不支持的下载操作");
    }
    private void schedule(Item item) {
        // FutureTask is inserted before execution so even a very fast failure cannot leave stale running entries.
        java.util.concurrent.FutureTask<Void> task = new java.util.concurrent.FutureTask<>(() -> { execute(item); return null; });
        running.put(item.id, task); queue.execute(task);
    }
    private void pause(Item item) {
        if ("completed".equals(item.status)) return;
        item.cancelled = true; for (Call call : item.calls) call.cancel(); item.status = "paused"; item.speed = 0; gate.wake();
    }
    synchronized void pauseAll() { for (Item item : items) if ("downloading".equals(item.status) || "queued".equals(item.status)) pause(item); save(); notifications.cancel(71); owner.downloadsChanged(); }
    void shutdown() { pauseAll(); queue.shutdownNow(); }
    private OkHttpClient client(Proxy proxy) {
        boolean hasSchemeProxy = proxy.type() != Proxy.Type.DIRECT;
        okhttp3.EventListener guard = new okhttp3.EventListener() {
            @Override public void connectStart(Call call,java.net.InetSocketAddress address,Proxy routeProxy) {
                if (!hasSchemeProxy && address.getAddress() != null && !SafeHttp.isPublic(address.getAddress())) call.cancel();
            }
        };
        return new OkHttpClient.Builder().proxy(proxy).dns(SafeHttp.downloadDns()).eventListener(guard).followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build();
    }
    private static Response request(Item item, OkHttpClient client, String raw, String range, String ifRange) throws Exception {
        HttpUrl url = SafeHttp.url(raw, false);
        for (int redirects = 0; redirects <= 5; redirects++) {
            if (item.cancelled || Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException("下载已暂停");
            SafeHttp.publicHost(url);
            Request.Builder request = new Request.Builder().url(url).header("Accept-Encoding", "identity").header("User-Agent", "Mica/0.1.0 Android");
            if (range != null) request.header("Range", range); if (ifRange != null) request.header("If-Range", ifRange);
            Call call = client.newCall(request.build()); item.calls.add(call);
            if (item.cancelled) { call.cancel(); throw new java.io.InterruptedIOException("下载已暂停"); }
            Response response;
            try { response = call.execute(); } catch (Exception error) { item.calls.remove(call); throw error; }
            if (SafeHttp.redirect(response.code())) {
                String location = response.header("Location"); HttpUrl next = location == null ? null : url.resolve(location); response.close(); item.calls.remove(call);
                if (next == null || url.isHttps() && !next.isHttps()) throw new java.io.IOException("已阻止无效或不安全的下载重定向");
                url = SafeHttp.url(next.toString(), false); continue;
            }
            return response;
        }
        throw new java.io.IOException("下载重定向次数过多");
    }
    private void execute(Item item) {
        ExecutorService workers = null; OkHttpClient client = null; boolean acquired = false; Response probe = null;
        try {
            if (item.cancelled) return;
            item.status = "downloading"; item.started = System.currentTimeMillis(); item.lastSample = item.started; item.lastBytes = item.bytes.get();
            item.samples = new CopyOnWriteArrayList<>();
            wakeLock.acquire(2 * 60 * 60 * 1000L); acquired = true; owner.downloadsChanged();
            client = client(owner.proxyForDownloads());
            long size = 0; String validator = null, target, filename = item.name; boolean canRange = false;
            probe = request(item, client, item.url, "bytes=0-0", null);
            target = probe.request().url().toString();
            if (probe.body() == null) throw new java.io.IOException("下载响应没有内容");
            if (probe.code() == 206) {
                long[] range = parseRange(probe.header("Content-Range"));
                if (range[0] != 0 || range[1] != 0 || probe.body().contentLength() > 1) throw new java.io.IOException("服务器返回了错误的 Range 响应");
                size = range[2];
                byte[] one = SafeHttp.limited(probe.body().byteStream(), 1); if (one.length != 1) throw new java.io.IOException("Range 探测响应不完整");
                validator = strongValidator(probe); canRange = validator != null && size >= 2 * 1024 * 1024;
            } else if (probe.code() == 200) size = Math.max(0, probe.body().contentLength());
            else throw new java.io.IOException("下载请求失败（HTTP " + probe.code() + "）");
            String encoding = probe.header("Content-Encoding", "identity"); if (!encoding.equalsIgnoreCase("identity")) throw new java.io.IOException("下载服务器未遵守 identity 编码要求");
            String disposition = probe.header("Content-Disposition", ""); Matcher title = Pattern.compile("filename\\*=UTF-8''([^;]+)|filename=\"?([^\";]+)", Pattern.CASE_INSENSITIVE).matcher(disposition);
            if (title.find()) { try { filename = SafeHttp.filename(java.net.URLDecoder.decode(title.group(1) != null ? title.group(1) : title.group(2), "UTF-8")); } catch (Exception ignored) {} }
            if (size > MAX_FILE || size > 0 && size > directory.getUsableSpace() - 32L * 1024 * 1024) throw new java.io.IOException("文件过大或存储空间不足");
            boolean resume = canRange && item.ranged && validator.equals(item.validator) && target.equals(item.finalUrl) && size == item.total && partial(item).isFile() && validSegments(item, size);
            if (!resume) {
                item.bytes.set(0); item.received = 0; item.segments = new ArrayList<>();
                if (partial(item).exists() && !partial(item).delete()) throw new java.io.IOException("无法清理旧的下载片段");
                item.ranged = canRange; item.total = size; item.validator = validator; item.finalUrl = target; item.name = filename;
                int count = canRange ? owner.downloadConnections() : 1; item.connections = count;
                if (canRange) { long chunk = (size + count - 1) / count; for (int n = 0; n < count; n++) { long start = n * chunk; if (start < size) item.segments.add(new Segment(start, Math.min(size - 1, start + chunk - 1))); } }
                else item.segments.add(new Segment(0, size > 0 ? size - 1 : -1));
                try (RandomAccessFile out = new RandomAccessFile(partial(item), "rw")) { if (size > 0) out.setLength(size); }
            } else { long done = 0; for (Segment segment : item.segments) done += segment.done; item.bytes.set(done); }
            resetSampling(item, System.currentTimeMillis());
            item.connections = item.segments.size(); save(); owner.downloadsChanged();
            final OkHttpClient actualClient = client; final String actualTarget = target, actualValidator = validator;
            if (item.ranged) {
                workers = Executors.newFixedThreadPool(Math.min(16, item.segments.size())); List<Future<?>> futures = new ArrayList<>();
                for (Segment segment : item.segments) futures.add(workers.submit(() -> { try { if (segment.done <= segment.end - segment.start) transfer(item, segment, actualClient, actualTarget, actualValidator, null); } catch (Exception error) { throw new java.util.concurrent.CompletionException(error); } }));
                try { for (Future<?> future : futures) future.get(); }
                catch (Exception failure) {
                    Throwable cause = failure; while (cause.getCause() != null) cause = cause.getCause();
                    if (!(cause instanceof RangeUnsupported) || item.cancelled) throw failure;
                    for (Call call : item.calls) call.cancel(); workers.shutdownNow();
                    if (!workers.awaitTermination(8, TimeUnit.SECONDS)) throw new java.io.IOException("分段连接无法安全停止，请暂停后重试");
                    workers = null; item.calls.clear();
                    item.ranged = false; item.connections = 1; item.validator = null; item.bytes.set(0); item.received = 0;
                    item.segments = new ArrayList<>(); item.segments.add(new Segment(0,size > 0 ? size - 1 : -1));
                    try (RandomAccessFile out = new RandomAccessFile(partial(item),"rw")) { out.setLength(size); }
                    owner.downloadsChanged(); transfer(item,item.segments.get(0),client,target,null,null);
                }
            } else transfer(item, item.segments.get(0), client, target, null, probe);
            if (item.cancelled) return;
            item.received = item.bytes.get();
            if (item.total > 0 && item.received != item.total) throw new java.io.IOException("接收字节数与服务器声明不符，未生成完成文件");
            if (item.total == 0) item.total = item.received;
            if (!partial(item).renameTo(finished(item))) throw new java.io.IOException("下载已接收，但无法保存完成文件");
            item.status = "completed"; item.speed = 0; item.error = null;
        } catch (Exception error) {
            if (!item.cancelled) { item.status = "failed"; item.error = SafeHttp.error(error); }
        } finally {
            if (probe != null) probe.close();
            for (Call call : item.calls) call.cancel(); item.calls.clear(); if (workers != null) workers.shutdownNow();
            if (client != null) { client.dispatcher().cancelAll(); client.connectionPool().evictAll(); client.dispatcher().executorService().shutdown(); }
            if (acquired && wakeLock.isHeld()) wakeLock.release();
            item.received = item.bytes.get(); item.speed = 0; if (item.cancelled && !"completed".equals(item.status)) item.status = "paused";
            running.remove(item.id); save(); owner.downloadsChanged(); postNotification();
        }
    }
    private static long[] parseRange(String header) throws java.io.IOException {
        Matcher matcher = RANGE.matcher(header == null ? "" : header);
        if (!matcher.matches()) throw new java.io.IOException("服务器缺少正确的 Content-Range");
        try { long start = Long.parseLong(matcher.group(1)), end = Long.parseLong(matcher.group(2)), total = Long.parseLong(matcher.group(3)); if (start < 0 || end < start || total <= end || total > MAX_FILE) throw new Exception(); return new long[]{start, end, total}; } catch (Exception e) { throw new java.io.IOException("服务器 Range 长度无效"); }
    }
    private static String strongValidator(Response response) { String etag = response.header("ETag"); return etag != null && etag.startsWith("\"") && etag.endsWith("\"") && etag.length() < 1024 ? etag : null; }
    private static boolean validSegments(Item item, long size) {
        if (item.segments == null || item.segments.isEmpty() || item.segments.size() > 16) return false;
        long position = 0; for (Segment segment : item.segments) { if (segment.start != position || segment.end < segment.start || segment.done < 0 || segment.done > segment.end - segment.start + 1) return false; position = segment.end + 1; } return position == size;
    }
    static Response singleResponse(Item item, OkHttpClient client, String target, Response probe) throws Exception {
        // A server ignoring Range already sent the whole file. A second GET can
        // consume a one-time URL or return a different version of dynamic data.
        if (probe != null && probe.code() == 200) return probe;
        return request(item, client, target, null, null);
    }
    private void transfer(Item item, Segment segment, OkHttpClient client, String target, String validator, Response probe) throws Exception {
        if (item.cancelled) return;
        boolean ranged = validator != null;
        long offset = segment.start + segment.done;
        try (Response response = ranged ? request(item, client, target, "bytes=" + offset + "-" + segment.end, validator) : singleResponse(item, client, target, probe)) {
            if (response.body() == null) throw new java.io.IOException("下载响应为空");
            if (!response.request().url().toString().equals(target)) throw new java.io.IOException("下载目标发生变化，请重新开始");
            if (ranged) {
                if (response.code() == 200) throw new RangeUnsupported();
                if (response.code() != 206) throw new java.io.IOException("服务器已不支持 Range 或文件已变化，请重试");
                long[] got = parseRange(response.header("Content-Range"));
                if (got[0] != offset || got[1] != segment.end || got[2] != item.total || !validator.equals(strongValidator(response))) throw new java.io.IOException("Range 边界或 ETag 校验失败");
            } else if (response.code() != 200) throw new java.io.IOException("下载失败（HTTP " + response.code() + "）");
            if (!response.header("Content-Encoding", "identity").equalsIgnoreCase("identity")) throw new java.io.IOException("服务器响应编码不符合下载要求");
            long expected = ranged ? segment.end - offset + 1 : item.total;
            if (response.body().contentLength() >= 0 && expected > 0 && response.body().contentLength() != expected) throw new java.io.IOException("服务器文件长度已变化");
            try (InputStream stream = response.body().byteStream(); RandomAccessFile output = new RandomAccessFile(partial(item), "rw")) {
                output.seek(ranged ? offset : 0); byte[] buffer = new byte[65536]; int read; long transferred = 0;
                while ((read = stream.read(buffer)) != -1) {
                    if (item.cancelled || Thread.currentThread().isInterrupted()) return;
                    if (expected > 0 && transferred + read > expected || item.bytes.get() + read > MAX_FILE) throw new java.io.IOException("服务器发送了超出声明长度的文件");
                    for (int index = 0; index < read; ) {
                        if (item.cancelled || Thread.currentThread().isInterrupted()) return;
                        int slice = Math.min(16384, read - index);
                        gate.take(slice, () -> item.cancelled || Thread.currentThread().isInterrupted());
                        output.write(buffer, index, slice);
                        index += slice; transferred += slice; segment.done += slice; item.bytes.addAndGet(slice);
                    }
                    sample(item);
                }
                if (expected > 0 && transferred != expected) throw new java.io.IOException("下载连接提前结束，请继续或重试");
                output.getFD().sync();
            }
        }
    }
    static long speed(long bytes, long lastBytes, long elapsedMs) { return Math.max(0L, (bytes - lastBytes) * 1000 / Math.max(1L, elapsedMs)); }
    static void resetSampling(Item item, long now) { item.lastBytes = item.bytes.get(); item.lastSample = now; item.speed = 0; }
    private void sample(Item item) {
        long now = System.currentTimeMillis();
        synchronized (item) { if (now - item.lastSample < 500) return; long bytes = item.bytes.get(); item.speed = speed(bytes, item.lastBytes, now - item.lastSample); item.lastBytes = bytes; item.lastSample = now; item.received = bytes;
            item.samples.add(item.speed); while (item.samples.size() > 40) item.samples.remove(0); }
        owner.downloadsChanged(); postNotification();
    }
    synchronized List<Map<String, Object>> snapshot() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Item item : items) { Map<String, Object> value = new LinkedHashMap<>(); value.put("id", item.id); value.put("name", item.name); value.put("url", item.url); value.put("total", item.total); value.put("received", item.bytes.get()); value.put("speed", item.speed); value.put("samples", new ArrayList<>(item.samples)); value.put("connections", item.connections); value.put("status", item.status); if (item.error != null) value.put("error", item.error); if ("completed".equals(item.status)) value.put("path", finished(item).getAbsolutePath()); result.add(value); }
        return result;
    }
    private synchronized void save() {
        try { File temporary = new File(metadata.getParentFile(), "downloads.tmp"); try (FileOutputStream output = new FileOutputStream(temporary)) { output.write(SafeHttp.JSON.toJson(items).getBytes(StandardCharsets.UTF_8)); output.getFD().sync(); } temporary.renameTo(metadata); } catch (Exception ignored) {}
    }
    private synchronized void postNotification() {
        if (Build.VERSION.SDK_INT >= 33 && owner.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        Item current = null; int count = 0;
        for (Item item : items) if ("downloading".equals(item.status)) { current = item; count++; }
        if (current == null) { notifications.cancel(71); return; }
        Intent launch = new Intent(owner, MainActivity.class); PendingIntent pending = PendingIntent.getActivity(owner, 0, launch, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        int percent = current.total > 0 ? (int) Math.min(100, current.bytes.get() * 100 / current.total) : 0;
        Notification notification = new Notification.Builder(owner, "mica-downloads").setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(count > 1 ? "Mica · " + count + " 个前台下载" : current.name)
            .setContentText("仅应用前台运行，离开应用会暂停").setOnlyAlertOnce(true).setOngoing(true).setContentIntent(pending).setProgress(100, percent, current.total == 0).build();
        notifications.notify(71, notification);
    }
}
