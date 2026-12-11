package com.mica.browser.ui.sheets;

import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.net.TunCoordinator;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.vpn.TunState;

/** Manual-only TUN controls. Polling belongs to the visible sheet, never the activity. */
public final class TunSheet {
    private TunSheet() {}

    public static void show(MainActivity a, Theme t, TunCoordinator coordinator) {
        Sheet sheet = new Sheet(a, t);
        sheet.title(I18n.s(R.string.tun_title));
        LinearLayout body = sheet.body();
        body.setPadding(Ui.dpi(a, 22), 0, Ui.dpi(a, 22), Ui.dpi(a, 22));
        TextView status = Ui.boldText(a, "", 16f, t.accent);
        body.addView(status);
        TextView description = Ui.text(a, I18n.s(R.string.tun_description), 13.5f, t.textSecondary);
        description.setPadding(0, Ui.dpi(a, 14), 0, Ui.dpi(a, 14));
        description.setLineSpacing(Ui.dp(a, 3), 1f);
        body.addView(description);
        TextView detail = Ui.text(a, "", 13f, t.textSecondary);
        detail.setPadding(0, 0, 0, Ui.dpi(a, 16));
        body.addView(detail);
        TextView action = Ui.boldText(a, "", 14f, 0xFFFFFFFF);
        action.setGravity(Gravity.CENTER);
        action.setBackground(Ui.gradient(new int[]{t.accent, t.accent2}, Ui.dpi(a, 22)));
        body.addView(action, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(a, 44)));
        action.setOnClickListener(v -> {
            if (TunCoordinator.isActive() || coordinator.isPermissionPending()) {
                coordinator.stop();
                return;
            }
            PromptSheet.confirm(a, t, I18n.s(R.string.tun_title), I18n.s(R.string.tun_confirm),
                    I18n.s(R.string.tun_start), coordinator::start);
        });

        Handler handler = new Handler(Looper.getMainLooper());
        Runnable refresh = new Runnable() {
            @Override public void run() {
                if (!sheet.isShown() || a.isFinishing() || a.isDestroyed()
                        || !body.isAttachedToWindow()) return;
                boolean pending = coordinator.isPermissionPending();
                boolean active = TunCoordinator.isActive();
                status.setText(pending ? I18n.s(R.string.tun_starting) : TunCoordinator.statusText());
                action.setText(I18n.s(active || pending ? R.string.tun_stop : R.string.tun_start));
                boolean stopping = TunState.status == TunState.Status.STOPPING;
                String unavailable = active || pending ? null : coordinator.unavailableReason();
                action.setEnabled(!stopping && (active || pending || unavailable == null));
                action.setAlpha(action.isEnabled() ? 1f : 0.45f);
                String error = TunState.lastError;
                String message = unavailable != null ? unavailable
                        : error == null || error.isEmpty() ? "" : I18n.s(R.string.tun_error_detail, error);
                detail.setText(message);
                detail.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
                handler.postDelayed(this, 500);
            }
        };
        sheet.onDismiss(() -> handler.removeCallbacksAndMessages(null));
        body.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) {
                handler.removeCallbacksAndMessages(null);
            }
        });
        sheet.show();
        handler.post(refresh);
    }
}
