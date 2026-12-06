package com.mica.browser.dns;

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
import com.mica.browser.R;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 本地 DNS 代理：通过 VpnService 只接管 DNS 流量（10.111.222.2:53），
 * 转发到用户选择的明文 DNS 或 DoH 服务器，实现应用内 DNS 切换。
 */
public class DnsVpnService extends VpnService {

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
    private ExecutorService pool;
    private volatile boolean running;

    private DatagramSocket udpSocket;
    private DohClient dohClient;
    private String mode = "udp";
    private String upstreamIp = "223.5.5.5";

    public static void start(Context ctx, String id, String mode, String ip, String doh, String label) {
        Intent i = new Intent(ctx, DnsVpnService.class);
        i.setAction(ACTION_START);
        i.putExtra(EXTRA_ID, id);
        i.putExtra(EXTRA_MODE, mode);
        i.putExtra(EXTRA_SERVER, ip);
        i.putExtra(EXTRA_DOH, doh);
        i.putExtra(EXTRA_LABEL, label);
        ctx.startForegroundService(i);
    }

    public static void stop(Context ctx) {
        Intent i = new Intent(ctx, DnsVpnService.class);
        i.setAction(ACTION_STOP);
        ctx.startService(i);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            shutdown();
            stopSelf();
            return START_NOT_STICKY;
        }
        mode = intent.getStringExtra(EXTRA_MODE);
        if (mode == null) mode = "udp";
        upstreamIp = intent.getStringExtra(EXTRA_SERVER);
        if (upstreamIp == null || upstreamIp.isEmpty()) upstreamIp = "223.5.5.5";
        String doh0 = intent.getStringExtra(EXTRA_DOH);
        String label = intent.getStringExtra(EXTRA_LABEL);
        String id = intent.getStringExtra(EXTRA_ID);

        startForegroundCompat(label != null ? label : "DNS 代理");

        DnsState.running = true;
        DnsState.mode = mode;
        DnsState.label = label == null ? "" : label;
        DnsState.serverId = id == null ? "custom" : id;

        final String doh = doh0;
        // 初始化可能涉及网络，放到后台线程，避免阻塞主线程
        AppExecutors.run(() -> {
            if ("doh".equals(mode) && doh != null && !doh.isEmpty()) {
                try {
                    // 传入上游 IP 作为候选，避免依赖域名解析（VPN 起来后解析会递归）
                    dohClient = new DohClient(doh, upstreamIp);
                    dohClient.presolve();
                    DnsState.addLog("DoH 就绪: " + dohClient.host());
                } catch (Throwable t) {
                    DnsState.lastError = "DoH 初始化失败: " + t.getMessage();
                    DnsState.addLog(DnsState.lastError);
                    dohClient = null;
                    mode = "udp";
                }
            }
            startProxy();
        });
        return START_STICKY;
    }

    private void startForegroundCompat(String label) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "DNS 代理",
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
        b.setContentTitle("Mica · DNS 代理运行中")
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
                Logs.w("dns", "带 FGS 类型的前台通知失败，已退回普通通知", e);
            }
        }
    }

    private void startProxy() {
        if (running) return;
        try {
            Builder b = new Builder();
            b.setSession("Mica DNS");
            b.addAddress(TUN_ADDR, 32);
            b.addDnsServer(TUN_DNS);
            b.addRoute(TUN_DNS, 32);
            b.setMtu(1500);
            b.setBlocking(true);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                b.setMetered(false);
            }
            tun = b.establish();
            if (tun == null) {
                DnsState.lastError = "VPN 未授权";
                DnsState.addLog("无法建立 TUN（未授权）");
                DnsState.running = false;
                stopSelf();
                return;
            }
            tunIn = new FileInputStream(tun.getFileDescriptor());
            tunOut = new FileOutputStream(tun.getFileDescriptor());
        } catch (Throwable t) {
            DnsState.lastError = t.getMessage() == null ? t.toString() : t.getMessage();
            DnsState.addLog("建立 TUN 失败: " + DnsState.lastError);
            DnsState.running = false;
            stopSelf();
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
        pool = Executors.newFixedThreadPool(6);
        // 收包循环不会自己结束（stop() 才让 running=false），必须独占线程而不是进池
        worker = AppExecutors.daemonThread("dns-loop", this::loop);
        worker.start();
        DnsState.addLog("DNS 代理已启动 · " + ("doh".equals(mode) ? "DoH" : "UDP " + upstreamIp));
    }

    private void loop() {
        byte[] buf = new byte[32768];
        while (running) {
            try {
                int len = tunIn.read(buf);
                if (len <= 0) continue;
                byte[] pkt = Arrays.copyOf(buf, len);
                if (len < 28) continue;
                if ((pkt[0] >> 4) != 4) continue;
                int ihl = IpPackets.headerLength(pkt);
                if (IpPackets.protocol(pkt) != 17) continue;
                if (IpPackets.dstPort(pkt, ihl) != 53) continue;
                final byte[] query = IpPackets.udpPayload(pkt);
                if (query.length < 12) continue;
                final byte[] raw = pkt;
                pool.execute(() -> handle(raw, query));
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
            if (answer == null || answer.length < 12) {
                DnsState.errors++;
                fail(rawPacket, query);
                return;
            }
            byte[] reply = IpPackets.buildUdpReply(rawPacket, answer);
            synchronized (this) {
                if (tunOut != null) {
                    tunOut.write(reply);
                }
            }
            DnsState.queries++;
            DnsState.lastLatencyMs = System.currentTimeMillis() - start;
        } catch (Throwable t) {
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
                if (tunOut != null) tunOut.write(reply);
            }
        } catch (Throwable e) {
            Logs.w("dns", "回写 DNS 响应失败，本次查询无结果", e);
        }
    }

    private byte[] resolve(byte[] query) throws Exception {
        if ("doh".equals(mode) && dohClient != null) {
            try {
                return dohClient.query(query);
            } catch (Throwable t) {
                DnsState.addLog("DoH 失败，回退 UDP: " + t.getMessage());
                return resolveUdp(query);
            }
        }
        return resolveUdp(query);
    }

    private byte[] resolveUdp(byte[] query) throws Exception {
        DatagramSocket sock = udpSocket;
        boolean owned = false;
        if (sock == null) {
            sock = new DatagramSocket();
            sock.setSoTimeout(4000);
            protect(sock);
            owned = true;
        }
        try {
            InetAddress addr = InetAddress.getByName(upstreamIp);
            synchronized (DnsVpnService.this) {
                sock.send(new DatagramPacket(query, query.length, addr, 53));
                byte[] res = new byte[4096];
                DatagramPacket in = new DatagramPacket(res, res.length);
                sock.receive(in);
                return Arrays.copyOf(in.getData(), in.getLength());
            }
        } finally {
            if (owned) sock.close();
        }
    }

    private void shutdown() {
        running = false;
        DnsState.running = false;
        try {
            if (worker != null) worker.interrupt();
        } catch (Exception e) {
            // 忽略：中断信号本身失败不影响后续 close 收尾
            Logs.d("dns", "interrupt worker 失败", e);
        }
        if (pool != null) pool.shutdownNow();
        try {
            if (tunIn != null) tunIn.close();
        } catch (Exception e) {
            Logs.d("dns", "关闭 tunIn 失败", e);
        }
        try {
            if (tunOut != null) tunOut.close();
        } catch (Exception e) {
            Logs.d("dns", "关闭 tunOut 失败", e);
        }
        try {
            if (tun != null) tun.close();
        } catch (Exception e) {
            Logs.d("dns", "关闭 tun 失败", e);
        }
        try {
            if (udpSocket != null) udpSocket.close();
        } catch (Exception e) {
            Logs.d("dns", "关闭 udpSocket 失败", e);
        }
        if (dohClient != null) dohClient.closeQuietly();
        tun = null;
        tunIn = null;
        tunOut = null;
        udpSocket = null;
        DnsState.addLog("DNS 代理已停止");
        stopForeground(true);
    }

    @Override
    public void onRevoke() {
        shutdown();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }
}
