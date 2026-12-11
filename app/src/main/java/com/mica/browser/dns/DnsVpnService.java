package com.mica.browser.dns;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import com.mica.browser.app.Logs;
import com.mica.browser.app.AppExecutors;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;

import com.mica.browser.MainActivity;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 本地 DNS 代理：通过 VpnService 只接管 DNS 流量（10.111.222.2:53），
 * 转发到用户选择的明文 DNS 或 DoH 服务器，实现应用内 DNS 切换。
 */
public class DnsVpnService extends VpnService {

    // Resource creation/teardown is serialized across service instances. A stopped barrier
    // is released only after the old reader AND all upstream tasks have actually exited.
    private static final ExecutorService CONTROL = Executors.newSingleThreadExecutor(
            AppExecutors.factory("dns-control"));
    private static final AtomicLong EPOCH = new AtomicLong();
    private static final java.util.concurrent.atomic.AtomicInteger LIVE =
            new java.util.concurrent.atomic.AtomicInteger();
    private static volatile DnsVpnService statusOwner;
    private static final String EXTRA_EPOCH = "requestEpoch";
    private volatile boolean stopping;
    private boolean initialized;
    private boolean released;
    private volatile long requestedEpoch;
    private volatile boolean destroyRequested;

    public static boolean isStopped() { return LIVE.get() == 0; }

    @Override public void onCreate() {
        super.onCreate();
        LIVE.incrementAndGet();
    }

    public static final String ACTION_START = "com.mica.browser.dns.START";
    public static final String ACTION_STOP = "com.mica.browser.dns.STOP";
    public static final String EXTRA_MODE = "mode";       // udp | doh
    public static final String EXTRA_SERVER = "server";   // 上游 IP（udp 模式）
    public static final String EXTRA_DOH = "doh";         // DoH 地址
    public static final String EXTRA_LABEL = "label";
    public static final String EXTRA_ID = "id";

    private static final String CHANNEL_ID = "mica_dns";
    private static final int NOTIFICATION_ID = 0x4D43;
    private static final String TUN_ADDR = "10.111.222.1";
    private static final String TUN_DNS = "10.111.222.2";

    private ParcelFileDescriptor tun;
    private FileInputStream tunIn;
    private FileOutputStream tunOut;
    private Thread worker;
    private static final int DNS_WORKERS = 6;
    private static final int DNS_QUEUE_CAPACITY = 32;
    private DnsRequestExecutor pool;
    private volatile boolean running;

    private DatagramSocket udpSocket;
    private DohClient dohClient;
    private String mode = "udp";
    private String upstreamIp = "223.5.5.5";

    public static void start(Context ctx, String id, String mode, String ip, String doh, String label) {
        if (com.mica.browser.vpn.TunVpnService.isActive()) return;
        Intent i = new Intent(ctx, DnsVpnService.class);
        i.setAction(ACTION_START);
        i.putExtra(EXTRA_EPOCH, EPOCH.incrementAndGet());
        i.putExtra(EXTRA_ID, id);
        i.putExtra(EXTRA_MODE, mode);
        i.putExtra(EXTRA_SERVER, ip);
        i.putExtra(EXTRA_DOH, doh);
        i.putExtra(EXTRA_LABEL, label);
        ctx.startForegroundService(i);
    }

    public static void stop(Context ctx) {
        EPOCH.incrementAndGet(); // Also invalidates a START intent not yet delivered.
        if (LIVE.get() > 0) {
            // The system binds an established VpnService. stopService alone can
            // leave it bound, so onDestroy never runs to close the TUN. Request
            // teardown explicitly before stopping the started-service lifetime.
            ctx.startService(new Intent(ctx, DnsVpnService.class).setAction(ACTION_STOP));
        } else {
            ctx.stopService(new Intent(ctx, DnsVpnService.class));
        }
    }

    private boolean current(long epoch) {
        return !stopping && requestedEpoch == epoch && EPOCH.get() == epoch
                && !com.mica.browser.vpn.TunVpnService.isActive();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Even an invalidated START was delivered through startForegroundService.
        // Acknowledge its foreground deadline before deciding whether it is still current.
        if (intent != null && ACTION_START.equals(intent.getAction())) {
            String foregroundLabel = intent.getStringExtra(EXTRA_LABEL);
            try {
                startForegroundCompat(foregroundLabel != null ? foregroundLabel
                        : I18n.s(R.string.p34_network_dns_proxy));
            } catch (Throwable error) {
                Logs.w("dns", "Foreground DNS service failed", error);
                shutdown();
                stopSelfResult(startId);
                return START_NOT_STICKY;
            }
        }
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            shutdown();
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        final long epoch = intent.getLongExtra(EXTRA_EPOCH, -1);
        if (!ACTION_START.equals(intent.getAction()) || epoch != EPOCH.get()
                || stopping || com.mica.browser.vpn.TunState.isActive()) {
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        requestedEpoch = epoch;
        final String requestedMode = intent.getStringExtra(EXTRA_MODE);
        final String ip = intent.getStringExtra(EXTRA_SERVER);
        final String doh = intent.getStringExtra(EXTRA_DOH);
        final String label = intent.getStringExtra(EXTRA_LABEL);
        final String id = intent.getStringExtra(EXTRA_ID);
        executeControl(() -> {
            if (!current(epoch)) return;
            // Do not replace configuration until all old tasks have stopped using it.
            if (initialized) {
                cleanupResources();
                initialized = false;
            }
            if (!current(epoch)) return;
            initialized = true;
            statusOwner = this;
            mode = requestedMode == null ? "udp" : requestedMode;
            upstreamIp = ip == null || ip.isEmpty() ? "223.5.5.5" : ip;
            DnsState.running = true;
            DnsState.mode = mode;
            DnsState.label = label == null ? "" : label;
            DnsState.serverId = id == null ? "custom" : id;
            if ("doh".equals(mode) && doh != null && !doh.isEmpty()) {
                try {
                    dohClient = new DohClient(doh, upstreamIp);
                    dohClient.presolve();
                    if (!current(epoch)) {
                        dohClient.closeQuietly();
                        dohClient = null;
                        cleanupResources();
                        return;
                    }
                    DnsState.addLog("DoH 就绪: " + dohClient.host());
                } catch (Throwable t) {
                    if (current(epoch)) {
                        DnsState.lastError = I18n.s(R.string.p34_network_doh_init_failed, t.getMessage());
                        DnsState.addLog(DnsState.lastError);
                    }
                    if (dohClient != null) dohClient.closeQuietly();
                    dohClient = null;
                    mode = "udp";
                }
            }
            // stop() may have arrived during blocking hostname resolution.
            if (current(epoch)) startProxy(epoch, startId);
        });
        return START_NOT_STICKY;
    }

    private void startForegroundCompat(String label) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, I18n.s(R.string.p34_network_dns_proxy),
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setContentTitle(I18n.s(R.string.p34_network_dns_notification))
                .setContentText(label)
                .setSmallIcon(R.drawable.ic_stat)
                .setOngoing(true)
                .setContentIntent(pi);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        Notification n = b.build();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION_ID, n);
            }
        } catch (Throwable t) {
            // 某些 ROM 上 foregroundServiceType 校验严格，退回普通前台通知，避免崩溃
            try {
                startForeground(NOTIFICATION_ID, n);
            } catch (Throwable e) {
                Logs.w("dns", "DNS foreground notification failed", e);
                throw new IllegalStateException("Cannot start foreground DNS service", e);
            }
        }
    }

    private void startProxy(long epoch, int startId) {
        if (running || !current(epoch)) return;
        try {
            Builder b = new Builder();
            b.setSession("Mica DNS");
            b.addAddress(TUN_ADDR, 32);
            b.addDnsServer(TUN_DNS);
            b.addRoute(TUN_DNS, 32);
            b.setMtu(1500);
            // A blocking TUN read can survive close() on another thread, keeping
            // cleanup's join (and the DNS -> TUN barrier) stuck indefinitely.
            b.setBlocking(false);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                b.setMetered(false);
            }
            tun = b.establish();
            if (tun == null) {
                DnsState.lastError = I18n.s(R.string.p34_network_vpn_unauthorized);
                DnsState.addLog("无法建立 TUN（未授权）");
                DnsState.running = false;
                cleanupResources();
                stopSelfResult(startId);
                return;
            }
            tunIn = new FileInputStream(tun.getFileDescriptor());
            tunOut = new FileOutputStream(tun.getFileDescriptor());
        } catch (Throwable t) {
            DnsState.lastError = t.getMessage() == null ? t.toString() : t.getMessage();
            DnsState.addLog("建立 TUN 失败: " + DnsState.lastError);
            DnsState.running = false;
            cleanupResources();
            stopSelfResult(startId);
            return;
        }

        // 无论 DoH 还是明文，都准备一个受保护的上游 UDP socket 作为回退
        try {
            udpSocket = new DatagramSocket();
            udpSocket.setSoTimeout(4000);
            protect(udpSocket);
        } catch (Exception e) {
            DnsState.addLog("上游 UDP 初始化失败: " + e.getMessage());
        }
        running = true;
        pool = new DnsRequestExecutor(DNS_WORKERS, DNS_QUEUE_CAPACITY,
                AppExecutors.factory("dns-upstream"));
        // 收包循环不会自己结束（stop() 才让 running=false），必须独占线程而不是进池
        worker = AppExecutors.daemonThread("dns-loop", this::loop);
        worker.start();
        DnsState.addLog("DNS 代理已启动 · " + ("doh".equals(mode) ? "DoH" : "UDP " + upstreamIp));
    }

    private void loop() {
        byte[] buf = new byte[32768];
        while (running) {
            try {
                // FileInputStream/IoBridge can poll on EAGAIN even for an
                // O_NONBLOCK FD. Read through Os directly so stop can join us.
                int len = android.system.Os.read(tun.getFileDescriptor(), buf, 0, buf.length);
                if (len <= 0) {
                    Thread.sleep(30);
                    continue;
                }
                byte[] pkt = Arrays.copyOf(buf, len);
                if (len < 28) continue;
                if ((pkt[0] >> 4) != 4) continue;
                int ihl = IpPackets.headerLength(pkt);
                if (IpPackets.protocol(pkt) != 17) continue;
                if (IpPackets.dstPort(pkt, ihl) != 53) continue;
                final byte[] query = IpPackets.udpPayload(pkt);
                if (query.length < 12) continue;
                final byte[] raw = pkt;
                // On saturation, drop and let the caller retry. Even SERVFAIL would
                // write the TUN from this reader and could stall further admission.
                pool.tryExecute(() -> handle(raw, query));
            } catch (Throwable t) {
                if (!running) break;
                try {
                    Thread.sleep(30);
                } catch (InterruptedException e) {
                    // 忽略：关闭过程中被唤醒，循环头部会检查 running 退出
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    private void handle(byte[] rawPacket, byte[] query) {
        long start = System.currentTimeMillis();
        try {
            byte[] answer = resolve(query);
            if (!running || stopping) return;
            if (answer == null || answer.length < 12) {
                DnsState.errors++;
                fail(rawPacket, query);
                return;
            }
            byte[] reply = IpPackets.buildUdpReply(rawPacket, answer);
            synchronized (this) {
                if (running && !stopping && tunOut != null) {
                    tunOut.write(reply);
                }
            }
            DnsState.queries++;
            DnsState.lastLatencyMs = System.currentTimeMillis() - start;
        } catch (Throwable t) {
            if (!running || stopping) return;
            DnsState.errors++;
            String m = t.getMessage();
            DnsState.lastError = m == null ? t.toString() : m;
            fail(rawPacket, query);
        }
    }

    /** 上游失败时回一个 SERVFAIL，避免调用方长时间挂起。 */
    private void fail(byte[] rawPacket, byte[] query) {
        try {
            byte[] body = IpPackets.dnsFail(query);
            if (body == null) return;
            byte[] reply = IpPackets.buildUdpReply(rawPacket, body);
            synchronized (this) {
                if (running && !stopping && tunOut != null) tunOut.write(reply);
            }
        } catch (Throwable e) {
            Logs.w("dns", "回写 DNS 响应失败，本次查询无结果", e);
        }
    }

    private byte[] resolve(byte[] query) throws Exception {
        requireRunning();
        if ("doh".equals(mode) && dohClient != null) {
            try {
                return dohClient.query(query);
            } catch (Throwable t) {
                requireRunning();
                DnsState.addLog("DoH 失败，回退 UDP: " + t.getMessage());
                return resolveUdp(query);
            }
        }
        return resolveUdp(query);
    }

    private void requireRunning() throws java.io.IOException {
        if (!running || stopping || Thread.currentThread().isInterrupted()) {
            throw new java.io.IOException("DNS proxy stopped");
        }
    }

    private byte[] resolveUdp(byte[] query) throws Exception {
        requireRunning();
        DatagramSocket sock = udpSocket;
        // Never create untracked fallback sockets: cleanup must be able to cancel every receive.
        if (sock == null) throw new java.io.IOException("DNS UDP socket unavailable");
        InetAddress addr = InetAddress.getByName(upstreamIp);
        synchronized (sock) {
            requireRunning();
            sock.send(new DatagramPacket(query, query.length, addr, 53));
            byte[] res = new byte[4096];
            DatagramPacket in = new DatagramPacket(res, res.length);
            sock.receive(in);
            requireRunning();
            return Arrays.copyOf(in.getData(), in.getLength());
        }
    }

    private void executeControl(Runnable action) {
        CONTROL.execute(() -> {
            if (!runControlSafely(action)) {
                // Keep LIVE/statusOwner and resource references intact: the barrier must
                // not open after failed cleanup, but an uncaught error must not kill the app.
                stopping = true;
                running = false;
            }
        });
    }

    static boolean runControlSafely(Runnable action) {
        try {
            action.run();
            return true;
        } catch (Throwable failure) {
            DnsState.lastError = "DNS lifecycle cleanup failed: " + failure;
            Logs.w("dns", DnsState.lastError, failure);
            return false;
        }
    }

    private void shutdown() {
        stopping = true;
        running = false;
        stopForeground(true);
        // Defer teardown behind any in-flight DNS initialization on the same serial lane.
        executeControl(() -> {
            cleanupResources();
            if (statusOwner == this) {
                statusOwner = null;
                DnsState.running = false;
                DnsState.addLog("DNS 代理已停止");
            }
        });
    }

    /** Must run on CONTROL, after the worker and every upstream task have stopped. */
    private void cleanupResources() {
        // Drain any writer before closing the shared FD; no task may touch a reused FD.
        synchronized (this) { running = false; }
        Thread oldWorker = worker;
        if (oldWorker != null) oldWorker.interrupt();
        try {
            if (tun != null) tun.close(); // Closing the VPN FD wakes the blocking reader.
        } catch (Exception e) {
            Logs.d("dns", "关闭 tun 失败", e);
        }
        if (pool != null) pool.shutdownNow();
        try {
            if (udpSocket != null) udpSocket.close();
        } catch (Exception e) {
            Logs.d("dns", "关闭 udpSocket 失败", e);
        }
        if (dohClient != null) dohClient.closeQuietly();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        if (!joinUntil(oldWorker, deadline)
                || !awaitUntil(pool == null ? null : pool.executor(), deadline)) {
            // Fail closed: retain ownership/barrier and never publish stopped while an old task lives.
            throw new IllegalStateException("DNS threads did not stop after network cancellation");
        }
        closeQuietly(tunIn, "tunIn");
        closeQuietly(tunOut, "tunOut");
        try {
            if (tun != null) tun.close();
        } catch (Exception e) {
            Logs.d("dns", "关闭 tun 失败", e);
        }
        tun = null;
        tunIn = null;
        tunOut = null;
        worker = null;
        pool = null;
        udpSocket = null;
        dohClient = null;
        initialized = false;
    }

    static boolean joinUntil(Thread thread, long deadline) {
        if (thread == null || thread == Thread.currentThread()) return true;
        boolean interrupted = false;
        try {
            while (thread.isAlive()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) return false;
                try { TimeUnit.NANOSECONDS.timedJoin(thread, remaining); }
                catch (InterruptedException e) { interrupted = true; }
            }
            return true;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    static boolean awaitUntil(ExecutorService executor, long deadline) {
        if (executor == null) return true;
        boolean interrupted = false;
        try {
            while (!executor.isTerminated()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) return false;
                try { executor.awaitTermination(remaining, TimeUnit.NANOSECONDS); }
                catch (InterruptedException e) { interrupted = true; }
            }
            return true;
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(java.io.Closeable closeable, String name) {
        try { if (closeable != null) closeable.close(); }
        catch (Exception e) { Logs.d("dns", "关闭 " + name + " 失败", e); }
    }

    @Override
    public void onRevoke() {
        shutdown();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        stopping = true;
        running = false;
        stopForeground(true);
        executeControl(() -> {
            cleanupResources();
            if (statusOwner == this) {
                statusOwner = null;
                DnsState.running = false;
                DnsState.addLog("DNS 代理已停止");
            }
            if (!released) {
                released = true;
                LIVE.decrementAndGet();
            }
        });
        super.onDestroy();
    }
}
