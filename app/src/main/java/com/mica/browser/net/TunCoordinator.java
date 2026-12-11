package com.mica.browser.net;

import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.proxy.MihomoCore;
import com.mica.browser.vpn.TunState;
import com.mica.browser.vpn.TunVpnService;

/** Owns only the explicit user request and VPN consent, never a persisted auto-start. */
public final class TunCoordinator {
    public static final int REQ_VPN = 0x23;

    public interface Host {
        void toast(String message);
    }

    private final Activity activity;
    private final Host host;
    private boolean permissionPending;
    private Boolean nativeAvailable;

    public TunCoordinator(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    public boolean isPermissionPending() {
        return permissionPending;
    }

    /** Includes transitions so DNS cannot replace a tunnel while it is being established. */
    public static boolean isActive() {
        return TunVpnService.isActive();
    }

    public static String statusText() {
        switch (TunState.status) {
            case STARTING: return I18n.s(R.string.tun_starting);
            case RUNNING: return I18n.s(R.string.tun_running);
            case STOPPING: return I18n.s(R.string.tun_stopping);
            case FAILED: return I18n.s(R.string.tun_failed);
            default: return I18n.s(R.string.tun_stopped);
        }
    }

    /** null means ready; load checks never start a native worker or a VPN. */
    public String unavailableReason() {
        if (!MihomoCore.bundled(activity)) return I18n.s(R.string.tun_lite_unavailable);
        int port = MihomoCore.port();
        if (!MihomoCore.isRunning() || port < 1 || port > 65535)
            return I18n.s(R.string.tun_core_required);
        // APK libraries cannot change during this activity lifetime. Cache the probe so
        // a missing ABI does not repeatedly throw/log on every visible-sheet refresh.
        if (nativeAvailable == null) {
            try {
                nativeAvailable = TunVpnService.isAvailable();
            } catch (RuntimeException | LinkageError e) {
                nativeAvailable = false;
            }
        }
        if (!nativeAvailable) return I18n.s(R.string.tun_native_unavailable);
        return null;
    }

    /** Called only after the explanatory PromptSheet has been confirmed. */
    public void start() {
        if (activity.isFinishing() || activity.isDestroyed() || permissionPending || isActive()) return;
        String reason = unavailableReason();
        if (reason != null) {
            host.toast(reason);
            return;
        }
        try {
            Intent consent = VpnService.prepare(activity);
            if (consent != null) {
                permissionPending = true;
                activity.startActivityForResult(consent, REQ_VPN);
            } else {
                startReadyService();
            }
        } catch (RuntimeException | LinkageError e) {
            permissionPending = false;
            host.toast(I18n.s(R.string.tun_failed));
        }
    }

    private void startReadyService() {
        if (activity.isFinishing() || activity.isDestroyed() || isActive()) return;
        // Permission can be open for minutes. The node/core may no longer exist on return.
        String reason = unavailableReason();
        if (reason != null) {
            host.toast(reason);
            return;
        }
        try {
            TunVpnService.start(activity.getApplicationContext());
            // The service alone publishes STARTING/RUNNING after actually doing the work.
            host.toast(I18n.s(R.string.tun_starting));
        } catch (RuntimeException | LinkageError e) {
            host.toast(I18n.s(R.string.tun_failed));
        }
    }

    public void stop() {
        permissionPending = false;
        try {
            TunVpnService.stop(activity.getApplicationContext());
        } catch (RuntimeException | LinkageError e) {
            host.toast(I18n.s(R.string.tun_failed));
        }
    }

    public boolean onActivityResult(int requestCode, int resultCode) {
        if (requestCode != REQ_VPN) return false;
        boolean requested = permissionPending;
        permissionPending = false;
        // Ignore stale/duplicate results and results after the user explicitly stopped.
        if (!requested) return true;
        if (resultCode == Activity.RESULT_OK) {
            startReadyService();
        } else {
            host.toast(I18n.s(R.string.tun_permission_needed));
        }
        return true;
    }

    public void destroy() {
        permissionPending = false;
    }
}
