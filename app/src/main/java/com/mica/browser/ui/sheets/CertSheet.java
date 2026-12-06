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
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;
import com.mica.browser.web.CertInfo;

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

    private static CertInfo.Result cached;
    private static String cachedUrl;

    private CertSheet(MainActivity a, Theme t, String url) {
        this.a = a;
        this.t = t;
        this.url = url;
        sheet = new Sheet(a, t);
        sheet.title("网站证书");
        sheet.maxHeightRatio(0.9f);
        content = sheet.body();
        content.setPadding(0, 0, 0, Ui.dpi(a, 20));
    }

    public static void show(MainActivity a, Theme t, String url) {
        CertSheet s = new CertSheet(a, t, url);
        s.build();
        s.sheet.show();
    }

    private void build() {
        content.removeAllViews();
        content.addView(header());

        CertInfo.Result r = cachedUrl != null && cachedUrl.equals(url) ? cached : null;
        if (r == null) {
            LinearLayout card = card();
            TextView tv = mono(card);
            tv.setText("正在握手读取证书链…");
            tv.setTextColor(t.textTertiary);
            content.addView(card);
            load();
            return;
        }
        if (!r.ok()) {
            LinearLayout card = card();
            TextView tv = mono(card);
            tv.setText("读取失败：" + r.error
                    + "\n\n常见原因：站点只在代理/内网可达、端口不是 443、或网络暂时不通。");
            tv.setTextColor(t.textTertiary);
            content.addView(card);
            content.addView(actions());
            return;
        }

        content.addView(section("连接"));
        LinearLayout conn = card();
        TextView ctv = mono(conn);
        ctv.setText("协议      " + r.protocol + "\n"
                + "加密套件  " + r.cipher + "\n"
                + "证书数量  " + r.chain.size() + " 张");
        content.addView(conn);

        for (int i = 0; i < r.chain.size(); i++) {
            CertInfo.Node n = r.chain.get(i);
            content.addView(section(i == 0 ? "服务器证书" : (i == 1 ? "中间证书" : "证书 " + (i + 1))));
            LinearLayout card = card();
            TextView tv = mono(card);
            StringBuilder sb = new StringBuilder();
            sb.append("主体      ").append(n.subject).append('\n');
            sb.append("颁发者    ").append(n.issuer).append('\n');
            sb.append("有效期    ").append(n.notBefore).append("  →  ").append(n.notAfter)
                    .append(n.expired ? "   （已过期）" : "").append('\n');
            sb.append("公钥      ").append(n.keyAlg).append('\n');
            sb.append("签名算法  ").append(n.sigAlg).append('\n');
            sb.append("序列号    ").append(n.serial).append('\n');
            if (!n.san.isEmpty()) sb.append("SAN       ").append(n.san).append('\n');
            sb.append("SHA-256   ").append(n.sha256);
            tv.setText(sb.toString());
            tv.setTextColor(t.textSecondary);
            if (n.expired) tv.setTextColor(0xFFE0575B);
            content.addView(card);
        }

        LinearLayout tip = card();
        tip.setBackground(Ui.round(t.dark ? 0x14FFFFFF : 0x0C000000, Ui.dpi(a, 14)));
        TextView tv = Ui.text(a, "证书由 Mica 直连站点抓取。如果正在使用代理，看到的可能是代理自己的证书。",
                11f, t.textTertiary);
        tv.setLineSpacing(Ui.dp(a, 3), 1f);
        tip.setPadding(Ui.dpi(a, 14), Ui.dpi(a, 12), Ui.dpi(a, 14), Ui.dpi(a, 12));
        tip.addView(tv);
        content.addView(tip);
        content.addView(actions());
    }

    private void load() {
        final String target = url;
        AppExecutors.run(() -> {
            CertInfo.Result r = CertInfo.fetch(target);
            a.runOnUiThread(() -> {
                cached = r;
                cachedUrl = target;
                if (sheet.isShown()) build();
            });
        });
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
        TextView sub = Ui.text(a, url.startsWith("https") ? "HTTPS · TLS" : "非 HTTPS", 11f, t.textTertiary);
        sub.setPadding(0, Ui.dpi(a, 3), 0, 0);
        col.addView(sub);
        return col;
    }

    private LinearLayout actions() {
        LinearLayout ops = Ui.row(a);
        ops.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 12), Ui.dpi(a, 16), 0);
        ops.addView(pill("复制详情", 0xFFFFFFFF, t.accent, v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    a.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("cert", dump()));
            a.toast("证书详情已复制");
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams g = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        g.leftMargin = Ui.dpi(a, 8);
        ops.addView(pill("重新读取", t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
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
