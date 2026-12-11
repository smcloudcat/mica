package com.mica.browser.ui.sheets;

import com.mica.browser.app.Logs;
import com.mica.browser.app.AppExecutors;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.data.Prefs;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;
import com.mica.browser.web.CertInfo;
import com.mica.browser.web.CertTask;
import com.mica.browser.web.SiteSecurity;

/**
 * 证书面板：展示当前 HTTPS 站点的证书链。
 *
 * <p>证书要现连现取（WebView 不对外提供），所以先显示「读取中」，
 * 拿到结果后重建内容；整个过程在后台线程，不阻塞 UI。</p>
 */
public final class CertSheet {

    private final MainActivity a;
    private final Theme t;
    private final String url;
    private final Sheet sheet;
    private final LinearLayout content;
    private CertTask request;
    private boolean closed;
    /** 当前页被拦下的混合内容条数（由调用方从标签页带过来）。 */
    private final int blocked;

    private static CertInfo.Result cached;
    private static String cachedUrl;
    private static String cachedLocale;

    private final android.app.Application.ActivityLifecycleCallbacks lifecycle =
            new android.app.Application.ActivityLifecycleCallbacks() {
        @Override public void onActivityCreated(android.app.Activity activity, android.os.Bundle state) { }
        @Override public void onActivityStarted(android.app.Activity activity) { }
        @Override public void onActivityResumed(android.app.Activity activity) { }
        @Override public void onActivityPaused(android.app.Activity activity) { }
        @Override public void onActivityStopped(android.app.Activity activity) { }
        @Override public void onActivitySaveInstanceState(android.app.Activity activity, android.os.Bundle state) { }
        @Override public void onActivityDestroyed(android.app.Activity activity) {
            if (activity == a) close();
        }
    };

    private void close() {
        if (closed) return;
        closed = true;
        if (request != null) request.cancel();
        request = null;
        a.unregisterActivityLifecycleCallbacks(lifecycle);
    }

    private boolean canDeliver(CertTask task) {
        return !closed && request == task && sheet.isShown()
                && !a.isFinishing() && !a.isDestroyed()
                && sheet.overlayView().isAttachedToWindow();
    }

    private CertSheet(MainActivity a, Theme t, String url, int blocked) {
        this.a = a;
        this.t = t;
        this.url = url;
        this.blocked = blocked;
        sheet = new Sheet(a, t) {
            @Override public void dismiss() {
                close(); // Cancel at dismiss, not after the exit animation.
                super.dismiss();
            }
        };
        sheet.overlayView().addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { }
            @Override public void onViewDetachedFromWindow(View v) { close(); }
        });
        a.registerActivityLifecycleCallbacks(lifecycle);
        sheet.title(I18n.s(R.string.menu_site_info));
        sheet.maxHeightRatio(0.9f);
        content = sheet.body();
        content.setPadding(0, 0, 0, Ui.dpi(a, 20));
    }

    public static void show(MainActivity a, Theme t, String url, int blocked) {
        CertSheet s = new CertSheet(a, t, url, blocked);
        s.build();
        s.sheet.show();
    }

    private void build() {
        content.removeAllViews();
        content.addView(header());
        content.addView(security());

        if (!url.startsWith("https")) {
            // 非 HTTPS 没有证书可读，只保留连接安全说明
            return;
        }

        CertInfo.Result r = cachedUrl != null && cachedUrl.equals(url)
                && I18n.localeTag().equals(cachedLocale) ? cached : null;
        if (r == null) {
            LinearLayout card = card();
            TextView tv = mono(card);
            tv.setText(I18n.s(R.string.cert_handshake));
            tv.setTextColor(t.textTertiary);
            content.addView(card);
            load();
            return;
        }
        if (!r.ok()) {
            LinearLayout card = card();
            TextView tv = mono(card);
            tv.setText(I18n.s(R.string.cert_read_fail, r.error));
            tv.setTextColor(t.textTertiary);
            content.addView(card);
            content.addView(actions());
            return;
        }

        content.addView(section(I18n.s(R.string.cert_sec_conn)));
        LinearLayout conn = card();
        TextView ctv = mono(conn);
        ctv.setText(I18n.s(R.string.cert_conn_block,
                r.protocol, r.cipher, r.chain.size()));
        content.addView(conn);

        for (int i = 0; i < r.chain.size(); i++) {
            CertInfo.Node n = r.chain.get(i);
            content.addView(section(i == 0 ? I18n.s(R.string.cert_sec_server)
                    : (i == 1 ? I18n.s(R.string.cert_sec_intermediate)
                    : I18n.s(R.string.cert_sec_chain, i + 1))));
            LinearLayout card = card();
            TextView tv = mono(card);
            StringBuilder sb = new StringBuilder();
            sb.append(I18n.s(R.string.cert_f_subject, n.subject)).append('\n');
            sb.append(I18n.s(R.string.cert_f_issuer, n.issuer)).append('\n');
            sb.append(I18n.s(R.string.cert_f_valid, n.notBefore, n.notAfter))
                    .append(n.expired ? I18n.s(R.string.cert_expired) : "")
                    .append('\n');
            sb.append(I18n.s(R.string.cert_f_key, n.keyAlg)).append('\n');
            sb.append(I18n.s(R.string.cert_f_sig, n.sigAlg)).append('\n');
            sb.append(I18n.s(R.string.cert_f_serial, n.serial)).append('\n');
            if (!n.san.isEmpty()) {
                sb.append(I18n.s(R.string.cert_f_san, n.san)).append('\n');
            }
            sb.append(I18n.s(R.string.cert_f_sha256, n.sha256));
            tv.setText(sb.toString());
            tv.setTextColor(t.textSecondary);
            if (n.expired) tv.setTextColor(0xFFE0575B);
            content.addView(card);
        }

        LinearLayout tip = card();
        tip.setBackground(Ui.round(t.dark ? 0x14FFFFFF : 0x0C000000, Ui.dpi(a, 14)));
        TextView tv = Ui.text(a, I18n.s(R.string.cert_tip),
                11f, t.textTertiary);
        tv.setLineSpacing(Ui.dp(a, 3), 1f);
        tip.setPadding(Ui.dpi(a, 14), Ui.dpi(a, 12), Ui.dpi(a, 14), Ui.dpi(a, 12));
        tip.addView(tv);
        content.addView(tip);
        content.addView(actions());
    }

    /**
     * 连接安全：明文提示 / 混合内容拦截情况 + 按站点放行。
     *
     * <p>放行是按主机记的（{@code mixed_allow} 集合），刷新后由
     * {@code SiteSecurity.applyTo} 在 onPageStarted 时生效。</p>
     */
    private View security() {
        LinearLayout wrap = Ui.column(a);
        wrap.addView(section(I18n.s(R.string.cert_sec_security)));
        String host = SiteSecurity.hostOf(url);
        boolean https = SiteSecurity.isHttps(url);
        boolean allowed = host != null && Prefs.mixedAllowed(a, host);

        LinearLayout card = card();
        card.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 12), Ui.dpi(a, 16), Ui.dpi(a, 12));
        TextView tv = Ui.text(a, "", 11.5f, t.textSecondary);
        tv.setLineSpacing(Ui.dp(a, 3), 1f);
        card.addView(tv);
        wrap.addView(card);

        if (!https) {
            tv.setTextColor(0xFFC08A3E);
            tv.setText(I18n.s(R.string.cert_plain));
            LinearLayout ops = Ui.row(a);
            ops.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 10), Ui.dpi(a, 16), 0);
            ops.addView(pill(I18n.s(R.string.cert_upgrade), 0xFFFFFFFF, t.accent, v -> {
                String up = SiteSecurity.upgradeToHttps(url);
                sheet.dismiss();
                a.loadUrl(up);
            }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            wrap.addView(ops);
            return wrap;
        }

        tv.setText(blocked > 0
                ? I18n.s(R.string.cert_mixed_blocked, blocked)
                : I18n.s(R.string.cert_mixed_clean));

        Widgets.Toggle tg = new Widgets.Toggle(a)
                .colors(t.accent, t.dark ? 0x33FFFFFF : 0x22000000, 0xFFFFFFFF)
                .checked(allowed)
                .label(I18n.s(R.string.cert_allow));
        tg.setOnClickListener(v -> applyMixed(tg, host));
        LinearLayout row = Widgets.row(a, t, Icons.WARNING, I18n.s(R.string.cert_allow),
                allowed ? I18n.s(R.string.cert_allow_on)
                        : I18n.s(R.string.cert_allow_off), tg, null);
        row.setOnClickListener(v -> applyMixed(tg, host));
        Ui.addRipple(row, Ui.round(0x00000000, Ui.dpi(a, 14)),
                t.dark ? 0x18FFFFFF : 0x0D000000);
        wrap.addView(row);
        return wrap;
    }

    /** 翻转开关 → 写偏好 → 关面板刷新（新策略在 onPageStarted 生效）。 */
    private void applyMixed(Widgets.Toggle tg, String host) {
        boolean now = !tg.isChecked();
        tg.set(now);
        Prefs.setMixedAllowed(a, host, now);
        a.toast(now ? I18n.s(R.string.cert_allow_toast_on)
                : I18n.s(R.string.cert_allow_toast_off));
        sheet.dismiss();
        a.reload();
    }

    private void load() {
        if (closed) return;
        if (request != null) request.cancel();
        final String target = url;
        final String locale = I18n.localeTag();
        CertTask task = new CertTask(expired -> a.runOnUiThread(() -> {
            if (!canDeliver(expired)) return;
            expired.deliverTimeout(() -> {
                CertInfo.Result failure = new CertInfo.Result();
                failure.error = "SocketTimeoutException: Certificate inspection deadline exceeded";
                accept(failure, target, locale);
            });
        }));
        request = task;
        try {
            task.attach(AppExecutors.io().submit(() -> {
                CertInfo.Result result;
                try {
                    result = CertInfo.fetch(target, task);
                } finally {
                    task.finish();
                }
                a.runOnUiThread(() -> {
                    if (!canDeliver(task)) return;
                    task.deliver(() -> accept(result, target, locale));
                });
            }));
        } catch (RuntimeException rejected) {
            task.cancel();
            CertInfo.Result failure = new CertInfo.Result();
            failure.error = rejected.getClass().getSimpleName();
            if (!closed) accept(failure, target, locale);
        }
    }

    private void accept(CertInfo.Result result, String target, String locale) {
        cached = result;
        cachedUrl = target;
        cachedLocale = locale;
        if (sheet.isShown()) build();
    }

    // ---------------------------------------------------------------- 组件

    private View header() {
        LinearLayout col = Ui.column(a);
        col.setPadding(Ui.dpi(a, 22), 0, Ui.dpi(a, 22), Ui.dpi(a, 8));
        String host = url;
        try {
            android.net.Uri u = android.net.Uri.parse(url);
            if (u.getHost() != null) host = u.getHost();
        } catch (Throwable e) {
            Logs.d("cert", "解析 URL 主机名失败", e);
        }
        TextView name = Ui.boldText(a, host, 13.5f, t.textPrimary);
        col.addView(name);
        TextView sub = Ui.text(a, url.startsWith("https") ? "HTTPS · TLS" : I18n.s(R.string.cert_not_https),
                11f, t.textTertiary);
        sub.setPadding(0, Ui.dpi(a, 3), 0, 0);
        col.addView(sub);
        return col;
    }

    private LinearLayout actions() {
        LinearLayout ops = Ui.row(a);
        ops.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 12), Ui.dpi(a, 16), 0);
        ops.addView(pill(I18n.s(R.string.cert_copy), 0xFFFFFFFF, t.accent, v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    a.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("cert", dump()));
            a.toast(I18n.s(R.string.cert_copied));
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams g = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        g.leftMargin = Ui.dpi(a, 8);
        ops.addView(pill(I18n.s(R.string.cert_reload), t.dark ? 0x1AFFFFFF : 0x0F000000,
                t.textPrimary, v -> {
            cached = null;
            cachedUrl = null;
            build();
        }), g);
        return ops;
    }

    private String dump() {
        CertInfo.Result r = cached;
        if (r == null) return "";
        StringBuilder sb = new StringBuilder();
        sb.append(r.host).append(':').append(r.port).append('\n')
                .append(r.protocol).append(" / ").append(r.cipher).append('\n');
        for (CertInfo.Node n : r.chain) {
            sb.append("\n[").append(n.subject).append("]\n")
                    .append("issuer: ").append(n.issuer).append('\n')
                    .append("valid: ").append(n.notBefore).append(" → ").append(n.notAfter).append('\n')
                    .append("key: ").append(n.keyAlg).append('\n')
                    .append("sig: ").append(n.sigAlg).append('\n')
                    .append("sha256: ").append(n.sha256).append('\n');
        }
        return sb.toString();
    }

    private View section(String title) {
        LinearLayout row = Ui.row(a);
        row.setPadding(Ui.dpi(a, 22), Ui.dpi(a, 14), Ui.dpi(a, 22), Ui.dpi(a, 6));
        row.addView(Ui.boldText(a, title, 11.5f, t.textTertiary));
        return row;
    }

    private LinearLayout card() {
        LinearLayout c = Widgets.card(a, t);
        ViewGroup.LayoutParams lp = c.getLayoutParams();
        if (lp instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) lp).setMargins(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), 0);
            c.setLayoutParams(lp);
        }
        return c;
    }

    private TextView mono(LinearLayout card) {
        card.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 12), Ui.dpi(a, 16), Ui.dpi(a, 12));
        TextView tv = Ui.text(a, "", 10.5f, t.textSecondary);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setLineSpacing(Ui.dp(a, 2.5f), 1f);
        tv.setTextIsSelectable(true);
        card.addView(tv);
        return tv;
    }

    private TextView pill(String text, int bg, int fg, View.OnClickListener l) {
        TextView tv = Ui.boldText(a, text, 12.5f, fg);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dpi(a, 14), Ui.dpi(a, 9), Ui.dpi(a, 14), Ui.dpi(a, 9));
        tv.setBackground(Ui.round(bg, Ui.dpi(a, 16)));
        tv.setOnClickListener(l);
        return tv;
    }
}
