package com.mica.browser.vpn;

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
import android.os.SystemClock;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.app.AppExecutors;
import com.mica.browser.app.Logs;
import com.mica.browser.dns.DnsVpnService;
import com.mica.browser.i18n.I18n;
import com.mica.browser.proxy.MihomoCore;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import hev.htproxy.TProxyService;

/**
 * Other-app TUN -> native tun2socks -> the already-running mihomo mixed SOCKS5 port.
 * The entire Mica UID is excluded to avoid recapturing core egress: WebView keeps its
 * explicit proxy, and browser-native requests are NOT covered by this VPN.
 * Deliberately fail-open on failure/stop; this is not an always-on kill switch.
 */
public final class TunVpnService extends VpnService {
    public static final String ACTION_START = "com.mica.browser.vpn.START";
    public static final String ACTION_STOP = "com.mica.browser.vpn.STOP";
    private static final String CHANNEL = "mica_tun";
    private static final int NOTIFICATION = 0x4D54;
    private static final long START_TIMEOUT_MS = 5000;
    // Static serialization also prevents an old destroyed instance stopping a new native singleton.
    private static final ScheduledExecutorService SERIAL = Executors.newSingleThreadScheduledExecutor(
            AppExecutors.factory("tun-control"));
    private static final AtomicLong EPOCH = new AtomicLong();
    private static final String EXTRA_EPOCH = "requestEpoch";
    // A pending/starting session reserves the single system VPN slot immediately.
    // Confined to SERIAL except volatile publication used by DNS conflict checks.
    private static volatile boolean startReserved;
    // Confined to SERIAL; native itself is a process-wide singleton.
    private static volatile TunVpnService owner;
    private volatile boolean destroyed;
    private volatile long requestedEpoch;
    // Access to all following resource fields is confined to SERIAL.
    private ParcelFileDescriptor tun;
    private File configFile;
    private boolean nativeOwned;
    private ScheduledFuture<?> monitor;
    private int corePort;
    private long coreSession;

    /** Actual library loading and JNI registration probe, not an ABI filename guess. */
    public static boolean isAvailable() {
        try {
            TProxyService.TProxyIsReady();
            return true;
        } catch (LinkageError | RuntimeException error) {
            Logs.d("tun", "Native TUN library unavailable", error);
            return false;
        }
    }

    public static boolean isActive() {
        return startReserved || owner != null || TunState.isActive();
    }

    public static synchronized void start(Context context) {
        long epoch = EPOCH.incrementAndGet();
        startReserved = true;
        TunState.update(TunState.Status.STARTING, 0, "");
        try {
            context.startForegroundService(new Intent(context, TunVpnService.class)
                    .setAction(ACTION_START).putExtra(EXTRA_EPOCH, epoch));
        } catch (RuntimeException | LinkageError error) {
            if (EPOCH.compareAndSet(epoch, epoch + 1)) {
                startReserved = false;
                TunState.update(TunState.Status.FAILED, 0, detail(error));
            }
            throw error;
        }
    }

    /** Does not instantiate an idle VPN service merely to stop it. */
    public static synchronized void stop(Context context) {
        long epoch = EPOCH.incrementAndGet();
        boolean pendingOrRunning = startReserved;
        startReserved = false;
        TunState.update(TunState.Status.STOPPING, 0, "");
        if (pendingOrRunning) {
            // Preserve delivery of an in-flight foreground START so it can meet
            // Android's foreground deadline, then process STOP on the same service.
            try {
                context.startService(new Intent(context, TunVpnService.class).setAction(ACTION_STOP)
                        .putExtra(EXTRA_EPOCH, epoch));
            } catch (RuntimeException error) {
                // The serial cleanup must still run if Android rejects command delivery.
                Logs.w("tun", "Could not deliver VPN stop command", error);
            }
        }
        SERIAL.execute(() -> {
            if (EPOCH.get() != epoch) return;
            // stopService alone does not destroy a still-bound VPN service.
            TunVpnService stopping = owner;
            boolean stopped = stopping == null || stopping.cleanup();
            if (EPOCH.get() != epoch) return;
            TunState.update(stopped ? TunState.Status.STOPPED : TunState.Status.FAILED, 0,
                    stopped ? "" : "Native tunnel stop failed; session retained");
            if (stopping != null) AppExecutors.main(() -> {
                if (EPOCH.get() != epoch) return;
                stopping.stopForeground(true);
                stopping.stopSelf();
            });
        });
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            long epoch = intent == null ? EPOCH.incrementAndGet()
                    : intent.getLongExtra(EXTRA_EPOCH, -1);
            if (epoch == EPOCH.get()) requestStop(epoch);
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(intent.getAction())) {
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        long epoch = intent.getLongExtra(EXTRA_EPOCH, -1);
        try {
            // Satisfy the foreground deadline BEFORE doing DNS/native/core work.
            foreground(R.string.tun_starting);
        } catch (Throwable error) {
            SERIAL.execute(() -> {
                if (EPOCH.get() != epoch) return;
                cleanup();
                releaseReservation(epoch);
                TunState.update(TunState.Status.FAILED, 0, detail(error));
            });
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (epoch != EPOCH.get()) {
            // A reordered old START must meet its foreground deadline, but must
            // not stop the service that now belongs to a newer reservation.
            if (!startReserved && owner == null) stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        requestedEpoch = epoch;
        SERIAL.execute(() -> begin(epoch, startId));
        return START_NOT_STICKY;
    }

    private static synchronized void releaseReservation(long epoch) {
        if (EPOCH.get() == epoch) startReserved = false;
    }

    private boolean current(long epoch) {
        return !destroyed && requestedEpoch == epoch && EPOCH.get() == epoch;
    }

    private void begin(long epoch, int startId) {
        if (!current(epoch)) return;
        try {
            if (owner != null && owner != this && !owner.cleanup()) {
                throw new IllegalStateException("Previous native tunnel could not be stopped");
            }
            owner = this;
            // Repeated START is a no-op for a healthy session, not a second native reader.
            if (monitor != null && tun != null && nativeOwned && coreValid()
                    && TProxyService.TProxyIsReady()) {
                if (monitor != null) monitor.cancel(false);
                TunState.update(TunState.Status.RUNNING, corePort, "");
                foreground(R.string.tun_running);
                monitor = SERIAL.scheduleWithFixedDelay(() -> monitor(epoch, startId),
                        250, 250, TimeUnit.MILLISECONDS);
                return;
            }
            if (!cleanup()) {
                throw new IllegalStateException("Native tunnel could not be stopped");
            }
            owner = this;
            if (!current(epoch)) throw new InterruptedException("VPN start cancelled");
            TunState.update(TunState.Status.STARTING, 0, "");
            corePort = MihomoCore.port();
            coreSession = MihomoCore.sessionGeneration();
            TunConfig config = new TunConfig(corePort);
            if (!coreValid()) throw new IllegalStateException("Mihomo core is not running");
            // Force actual JNI loading/registration before installing default routes.
            if (TProxyService.TProxyIsRunning()) {
                throw new IllegalStateException("Native tunnel already owned by another session");
            }
            DnsVpnService.stop(this);
            long deadline = SystemClock.elapsedRealtime() + START_TIMEOUT_MS;
            while (!DnsVpnService.isStopped()) {
                check(epoch);
                if (SystemClock.elapsedRealtime() >= deadline) {
                    throw new IllegalStateException("DNS VPN did not finish stopping");
                }
                TimeUnit.MILLISECONDS.sleep(25);
            }
            check(epoch);
            configFile = new File(getFilesDir(), "tun2socks.yaml");
            try (FileOutputStream out = new FileOutputStream(configFile)) {
                out.write(config.yaml().getBytes(StandardCharsets.UTF_8));
            }
            Builder builder = new Builder().setSession("Mica TUN")
                    .setMtu(TunConfig.MTU)
                    .addAddress(TunConfig.IPV4, 30)
                    .addAddress(TunConfig.IPV6, 126)
                    .addRoute("0.0.0.0", 0)
                    .addRoute("::", 0)
                    .addDnsServer(TunConfig.DNS)
                    .addDisallowedApplication(getPackageName())
                    .setBlocking(false);
            if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false);
            check(epoch);
            tun = builder.establish();
            if (tun == null) throw new IllegalStateException("VPN permission was not granted");
            check(epoch);
            // Native borrows this FD. Java never reads it, duplicates it, or detaches it.
            nativeOwned = true;
            if (!TProxyService.TProxyStartService(configFile.getAbsolutePath(), tun.getFd())) {
                throw new IllegalStateException("Native tunnel start failed");
            }
            deadline = SystemClock.elapsedRealtime() + START_TIMEOUT_MS;
            while (!TProxyService.TProxyIsReady()) {
                check(epoch);
                if (SystemClock.elapsedRealtime() >= deadline) {
                    throw new IllegalStateException("Native tunnel readiness timed out");
                }
                TimeUnit.MILLISECONDS.sleep(25);
            }
            check(epoch);
            TunState.update(TunState.Status.RUNNING, corePort, "");
            foreground(R.string.tun_running);
            monitor = SERIAL.scheduleWithFixedDelay(() -> monitor(epoch, startId),
                    250, 250, TimeUnit.MILLISECONDS);
        } catch (Throwable error) {
            fail(epoch, startId, error);
        }
    }

    private boolean coreValid() {
        return TunState.coreMatches(MihomoCore.isRunning(), MihomoCore.port(), corePort,
                MihomoCore.sessionGeneration(), coreSession);
    }

    private void check(long epoch) throws InterruptedException {
        if (!current(epoch)) throw new InterruptedException("VPN start cancelled");
        if (!coreValid()) throw new IllegalStateException("Mihomo core stopped or restarted");
    }

    private void monitor(long epoch, int startId) {
        if (!current(epoch)) return;
        try {
            check(epoch);
            if (!TProxyService.TProxyIsReady()) {
                throw new IllegalStateException("Native tunnel exited");
            }
        } catch (Throwable error) {
            fail(epoch, startId, error);
        }
    }

    private void fail(long epoch, int startId, Throwable error) {
        boolean stopped = cleanup();
        if (!current(epoch)) return;
        releaseReservation(epoch);
        Logs.w("tun", stopped ? "TUN stopped; system routes restored"
                : "Native stop failed; borrowed descriptor retained", error);
        TunState.update(TunState.Status.FAILED, 0, detail(error));
        AppExecutors.main(() -> {
            if (!current(epoch)) return;
            stopForeground(true);
            stopSelfResult(startId);
        });
    }

    private void requestStop(long epoch) {
        SERIAL.execute(() -> {
            if (EPOCH.get() != epoch) return;
            boolean ownsStatus = owner == null || owner == this;
            if (ownsStatus) TunState.update(TunState.Status.STOPPING, 0, "");
            boolean stopped = cleanup();
            if (ownsStatus && EPOCH.get() == epoch) {
                releaseReservation(epoch);
                TunState.update(stopped ? TunState.Status.STOPPED : TunState.Status.FAILED, 0,
                        stopped ? "" : "Native tunnel stop failed; session retained");
            }
        });
        if (EPOCH.get() == epoch) {
            stopForeground(true);
            stopSelf();
        }
    }

    /** Stop/join native before closing the Java-owned descriptor (one native reader). */
    private boolean cleanup() {
        if (monitor != null) {
            monitor.cancel(false);
            monitor = null;
        }
        if (nativeOwned) {
            // Do not close the borrowed FD or release singleton ownership if native stop
            // failed: the worker may still be reading it. A later start must fail closed.
            boolean stopped = false;
            try {
                stopped = TProxyService.TProxyStopService();
            } catch (Throwable error) {
                Logs.w("tun", "Native tunnel stop failed; retaining borrowed descriptor", error);
            }
            if (!stopped) return false;
            nativeOwned = false;
        }
        if (tun != null) {
            try {
                tun.close();
            } catch (Exception error) {
                Logs.d("tun", "Closing TUN descriptor failed", error);
            }
            tun = null;
        }
        if (configFile != null) {
            if (configFile.exists() && !configFile.delete()) {
                Logs.d("tun", "Could not remove stale native configuration");
            }
            configFile = null;
        }
        if (owner == this) owner = null;
        return true;
    }

    private void foreground(int message) {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL,
                I18n.s(R.string.tun_title), NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat).setContentTitle(I18n.s(R.string.tun_title))
                .setContentText(I18n.s(message)).setContentIntent(open).setOngoing(true);
        if (Build.VERSION.SDK_INT >= 31) {
            notification.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION, notification.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION, notification.build());
        }
    }

    private static String detail(Throwable error) {
        return error.getMessage() == null ? error.toString() : error.getMessage();
    }

    @Override public void onRevoke() {
        if (EPOCH.compareAndSet(requestedEpoch, requestedEpoch + 1)) {
            requestStop(requestedEpoch + 1);
        } else {
            // Revocation from an old instance must not cancel a newer START.
            SERIAL.execute(this::cleanup);
        }
    }

    @Override public void onDestroy() {
        destroyed = true;
        boolean ownsEpoch = EPOCH.compareAndSet(requestedEpoch, requestedEpoch + 1);
        long epoch = requestedEpoch + 1;
        SERIAL.execute(() -> {
            boolean stopped = cleanup();
            if (!ownsEpoch || EPOCH.get() != epoch || (owner != null && owner != this)) return;
            releaseReservation(epoch);
            if (!stopped) {
                TunState.update(TunState.Status.FAILED, 0,
                        "Native tunnel stop failed; session retained");
            } else if (TunState.status != TunState.Status.FAILED) {
                TunState.update(TunState.Status.STOPPED, 0, "");
            }
        });
        stopForeground(true);
        super.onDestroy();
    }
}
