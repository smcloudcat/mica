package com.mica.browser.net;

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
        Intent prep = VpnService.prepare(activity);
        if (prep != null) {
            pendingAction = () -> DnsVpnService.start(activity, id, mode, ip, doh, label);
            activity.startActivityForResult(prep, REQ_VPN);
        } else {
            DnsVpnService.start(activity, id, mode, ip, doh, label);
            host.toast("正在启动 DNS 代理…");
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

    public void stop() {
        DnsVpnService.stop(activity);
        DnsState.running = false;
        host.toast("DNS 代理已停止");
        host.onDnsStateChanged();
    }

    /** @return 是否消费了这次结果（属于 VPN 授权） */
    public boolean onActivityResult(int requestCode, int resultCode) {
        if (requestCode != REQ_VPN) return false;
        if (resultCode == Activity.RESULT_OK && pendingAction != null) {
            pendingAction.run();
            host.toast("正在启动 DNS 代理…");
        } else {
            host.toast("未授权 VPN，DNS 切换需要该权限");
        }
        pendingAction = null;
        return true;
    }
}
