package com.mica.browser.net;

import com.mica.browser.R;
import com.mica.browser.i18n.I18n;

import android.app.Activity;
import android.content.Intent;
import android.net.VpnService;

import com.mica.browser.dns.DnsState;
import com.mica.browser.dns.DnsVpnService;

/**
 * DNS 代理（VpnService）的启停与授权回调。
 *
 * <p>VpnService.prepare() 可能要先弹系统授权，授权结果通过 onActivityResult 回来，
 * 这段状态（pendingAction）原来挂在 Activity 里，跟窗口/标签逻辑混在一起。
 */
public final class DnsCoordinator {

    public static final int REQ_VPN = 0x22;

    public interface Host {
        void toast(String msg);

        /** DNS 状态变了：刷新首页状态栏摘要。 */
        void onDnsStateChanged();
    }

    private final Activity activity;
    private final Host host;
    private Runnable pendingAction;

    public DnsCoordinator(Activity activity, Host host) {
        this.activity = activity;
        this.host = host;
    }

    public void start(String id, String mode, String ip, String doh, String label) {
        if (com.mica.browser.vpn.TunState.isActive()) {
            host.toast(I18n.s(R.string.tun_dns_conflict));
            return;
        }
        pendingAction = null;
        try {
            Runnable action = () -> DnsVpnService.start(activity, id, mode, ip, doh, label);
            Intent prep = VpnService.prepare(activity);
            if (prep != null) {
                pendingAction = action;
                activity.startActivityForResult(prep, REQ_VPN);
            } else {
                startReadyService(action);
            }
        } catch (RuntimeException | LinkageError e) {
            pendingAction = null;
            host.toast(I18n.s(R.string.tun_failed));
        }
        // Android 13+ 前台服务通知需要运行时权限，失败也不影响功能
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                activity.requestPermissions(
                        new String[]{"android.permission.POST_NOTIFICATIONS"}, 0x33);
            }
        } catch (Throwable t) {
            android.util.Log.w("MicaDns", "请求通知权限失败", t);
        }
    }

    private void startReadyService(Runnable action) {
        try {
            action.run();
            host.toast(I18n.s(R.string.p34_module_dns_starting));
        } catch (RuntimeException | LinkageError e) {
            host.toast(I18n.s(R.string.tun_failed));
        }
    }

    public void stop() {
        pendingAction = null;
        DnsVpnService.stop(activity);
        DnsState.running = false;
        host.toast(I18n.s(R.string.p34_module_dns_stopped));
        host.onDnsStateChanged();
    }

    /** @return 是否消费了这次结果（属于 VPN 授权） */
    public boolean onActivityResult(int requestCode, int resultCode) {
        if (requestCode != REQ_VPN) return false;
        Runnable action = pendingAction;
        pendingAction = null;
        // Ignore stale/duplicate results and results after an explicit stop or destroy.
        if (action == null) return true;
        if (resultCode == Activity.RESULT_OK
                && !com.mica.browser.vpn.TunState.isActive()) {
            startReadyService(action);
        } else {
            host.toast(I18n.s(R.string.p34_module_vpn_permission_needed));
        }
        return true;
    }

    public void destroy() {
        pendingAction = null;
    }
}
