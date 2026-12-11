package com.mica.browser.ui.sheets;

import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.data.Prefs;
import com.mica.browser.dns.DnsServer;
import com.mica.browser.dns.DnsState;
import com.mica.browser.ui.IconView;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;

import java.util.List;

/** DNS 切换面板。 */
public final class DnsSheet {

    private DnsSheet() {}

    public static void show(MainActivity a, Theme t) {
        Sheet s = new Sheet(a, t);
        s.title(I18n.s(R.string.dns_title));
        s.subtitle(I18n.s(R.string.dns_sub));

        LinearLayout body = s.body();
        body.setPadding(0, 0, 0, Ui.dpi(a, 22));

        // 状态卡
        LinearLayout status = Ui.column(a);
        GradientDrawable sbg = Ui.gradient(new int[]{
                Ui.blend(t.accent, 0xFF000000, 0.15f), t.accent2}, Ui.dpi(a, 22));
        status.setBackground(sbg);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(Ui.dpi(a, 16), Ui.dpi(a, 6), Ui.dpi(a, 16), Ui.dpi(a, 10));
        status.setLayoutParams(slp);
        status.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 16), Ui.dpi(a, 20), Ui.dpi(a, 16));

        LinearLayout head = Ui.row(a);
        IconView ic = new IconView(a, Icons.DNS, 0xFFFFFFFF);
        ic.setLayoutParams(new LinearLayout.LayoutParams(Ui.dpi(a, 26), Ui.dpi(a, 26)));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dpi(a, 26), Ui.dpi(a, 26));
        ilp.rightMargin = Ui.dpi(a, 12);
        head.addView(ic, ilp);
        LinearLayout col = Ui.column(a);
        String titleText = DnsState.running ? DnsState.label : I18n.s(R.string.dns_off_title);
        col.addView(Ui.boldText(a, titleText, 16f, 0xFFFFFFFF));
        String sub = DnsState.running
                ? I18n.s(R.string.dns_running_sub,
                "doh".equals(DnsState.mode) ? I18n.s(R.string.dns_mode_doh)
                        : I18n.s(R.string.dns_mode_udp), DnsState.queries)
                + (DnsState.lastLatencyMs > 0 ? " · " + DnsState.lastLatencyMs + "ms" : "")
                : I18n.s(R.string.dns_system_sub);
        col.addView(Ui.text(a, sub, 11.5f, 0xCCFFFFFF));
        head.addView(col, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        status.addView(head);

        LinearLayout actions = Ui.row(a);
        actions.setPadding(0, Ui.dpi(a, 14), 0, 0);
        TextView toggle = pillButton(a, t, DnsState.running ? I18n.s(R.string.dns_stop)
                        : I18n.s(R.string.dns_start),
                DnsState.running ? 0x33FFFFFF : 0xFFFFFFFF,
                DnsState.running ? 0xFFFFFFFF : t.accent);
        toggle.setOnClickListener(v -> {
            if (DnsState.running) {
                a.stopDnsService();
                a.postDelayed(() -> {
                    s.dismiss();
                    a.postDelayed(() -> show(a, t), 200);
                }, 260);
            } else {
                apply(a, t, s, Prefs.dnsId(a));
            }
        });
        actions.addView(toggle);
        status.addView(actions);

        if (DnsState.running && DnsState.errors > 0) {
            TextView err = Ui.text(a, I18n.s(R.string.dns_errors_fmt, DnsState.errors) +
                    (DnsState.lastError.isEmpty() ? "" : " · " + DnsState.lastError),
                    10.5f, 0xCCFFFFFF);
            err.setPadding(0, Ui.dpi(a, 8), 0, 0);
            status.addView(err);
        }
        body.addView(status);

        // 模式
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.dns_section_mode), null, null));
        LinearLayout modeRow = Ui.row(a);
        modeRow.setPadding(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), Ui.dpi(a, 6));
        String mode = Prefs.dnsMode(a);
        modeRow.addView(modeChip(a, t, I18n.s(R.string.dns_mode_udp), "udp".equals(mode), () -> {
            Prefs.setDnsMode(a, "udp");
            refresh(a, t, s);
        }), Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        mlp.leftMargin = Ui.dpi(a, 8);
        modeRow.addView(modeChip(a, t, I18n.s(R.string.dns_mode_doh), "doh".equals(mode), () -> {
            Prefs.setDnsMode(a, "doh");
            refresh(a, t, s);
        }), mlp);
        body.addView(modeRow);

        // 服务器列表
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.dns_section_servers), null, null));
        LinearLayout list = Widgets.card(a, t);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.setMargins(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), 0);
        list.setLayoutParams(llp);
        body.addView(list);

        String curId = Prefs.dnsId(a);
        List<DnsServer> presets = DnsServer.PRESETS;
        for (int i = 0; i < presets.size(); i++) {
            DnsServer d = presets.get(i);
            LinearLayout row = Ui.row(a);
            row.setPadding(Ui.dpi(a, 18), Ui.dpi(a, 13), Ui.dpi(a, 16), Ui.dpi(a, 13));

            LinearLayout txt = Ui.column(a);
            LinearLayout nameRow = Ui.row(a);
            nameRow.addView(Ui.text(a, d.name, 14.5f, t.textPrimary));
            if (d.hasDoh()) {
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.leftMargin = Ui.dpi(a, 8);
                nameRow.addView(Widgets.chip(a, t, "DoH", t.accent3), clp);
            }
            txt.addView(nameRow);
            String sub2 = d.desc;
            if ("custom".equals(d.id)) {
                String ip = Prefs.dnsCustomIp(a);
                String doh = Prefs.dnsCustomDoh(a);
                sub2 = "IP: " + (ip.isEmpty() ? I18n.s(R.string.dns_unset) : ip)
                        + " · DoH: " + (doh.isEmpty() ? I18n.s(R.string.dns_unset) : doh);
            } else if (!d.ip.isEmpty()) {
                sub2 = d.ip + " · " + d.desc;
            }
            TextView st = Ui.ellipsize(Ui.text(a, sub2, 11.5f, t.textSecondary));
            st.setPadding(0, Ui.dpi(a, 3), 0, 0);
            txt.addView(st);
            row.addView(txt, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            Widgets.Radio r = new Widgets.Radio(a).colors(t.accent, t.dark ? 0x44FFFFFF : 0x33000000);
            r.setChecked(d.id.equals(curId));
            row.addView(r);

            row.setOnClickListener(v -> {
                Prefs.setDnsId(a, d.id);
                if ("custom".equals(d.id)) {
                    editCustom(a, t, s);
                } else if ("system".equals(d.id)) {
                    a.stopDnsService();
                    refresh(a, t, s);
                } else {
                    apply(a, t, s, d.id);
                }
            });
            GradientDrawable rb = Ui.round(0x00000000, Ui.dpi(a, 14));
            Ui.addRipple(row, rb, t.dark ? 0x22FFFFFF : 0x12000000);
            list.addView(row);
            if (i < presets.size() - 1) list.addView(Ui.divider(a, t.divider, Ui.dpi(a, 18)));
        }

        // 日志
        List<String> logs = DnsState.logs();
        if (!logs.isEmpty()) {
            body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.dns_section_logs),
                    I18n.s(R.string.dns_clear), v -> {
                DnsState.clear();
                refresh(a, t, s);
            }));
            LinearLayout logCard = Widgets.card(a, t);
            LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            glp.setMargins(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), 0);
            logCard.setLayoutParams(glp);
            logCard.setPadding(Ui.dpi(a, 18), Ui.dpi(a, 12), Ui.dpi(a, 18), Ui.dpi(a, 12));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(6, logs.size()); i++) {
                sb.append(logs.get(i)).append("\n");
            }
            TextView logTv = Ui.text(a, sb.toString().trim(), 11f, t.textTertiary);
            logTv.setLineSpacing(Ui.dp(a, 3), 1f);
            logCard.addView(logTv);
            body.addView(logCard);
        }

        s.show();
    }

    private static void refresh(MainActivity a, Theme t, Sheet old) {
        old.dismiss();
        a.postDelayed(() -> show(a, t), 190);
    }

    private static void editCustom(MainActivity a, Theme t, Sheet old) {
        PromptSheet.show(a, t, I18n.s(R.string.dns_custom_title),
                I18n.s(R.string.dns_custom_ip_hint),
                Prefs.dnsCustomIp(a), I18n.s(R.string.common_next),
                android.text.InputType.TYPE_CLASS_TEXT,
                (value, ok) -> {
                    if (!ok) return;
                    Prefs.setDnsCustomIp(a, value);
                    PromptSheet.show(a, t, I18n.s(R.string.dns_custom_doh_title),
                            I18n.s(R.string.dns_custom_doh_hint), Prefs.dnsCustomDoh(a),
                            I18n.s(R.string.common_save),
                            android.text.InputType.TYPE_TEXT_VARIATION_URI,
                            (doh, ok2) -> {
                                if (ok2) Prefs.setDnsCustomDoh(a, doh);
                                apply(a, t, old, "custom");
                            });
                });
    }

    private static void apply(MainActivity a, Theme t, Sheet s, String id) {
        DnsServer d = DnsServer.byId(id);
        String ip = d.ip;
        String doh = d.doh;
        if ("custom".equals(id)) {
            ip = Prefs.dnsCustomIp(a);
            doh = Prefs.dnsCustomDoh(a);
        }
        String mode = Prefs.dnsMode(a);
        if ("doh".equals(mode) && (doh == null || doh.isEmpty())) {
            mode = "udp";
            Prefs.setDnsMode(a, "udp");
            a.toast(I18n.s(R.string.dns_no_doh_toast));
        }
        if ((ip == null || ip.isEmpty()) && (doh == null || doh.isEmpty())) {
            a.toast(I18n.s(R.string.dns_need_ip));
            return;
        }
        a.startDnsService(id, mode, ip, doh, d.name);
        // 先关掉当前面板，避免新旧两层弹层叠加
        if (s != null) s.dismiss();
        a.postDelayed(a::openDns, 800);
    }

    private static TextView pillButton(MainActivity a, Theme t, String text, int bg, int fg) {
        TextView tv = Ui.boldText(a, text, 13f, fg);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dpi(a, 18), Ui.dpi(a, 9), Ui.dpi(a, 18), Ui.dpi(a, 9));
        tv.setBackground(Ui.round(bg, Ui.dpi(a, 18)));
        return tv;
    }

    private static View modeChip(MainActivity a, Theme t, String text, boolean on, Runnable r) {
        TextView tv = Ui.boldText(a, text, 13f, on ? 0xFFFFFFFF : t.textSecondary);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, Ui.dpi(a, 11), 0, Ui.dpi(a, 11));
        GradientDrawable bg = on ? Ui.gradient(new int[]{t.accent, t.accent2}, Ui.dpi(a, 16))
                : Ui.roundStroke(t.dark ? 0x14FFFFFF : 0x0D000000, Ui.dpi(a, 16),
                t.dark ? 0x1FFFFFFF : 0x14000000, Ui.dp(a, 0.7f));
        tv.setBackground(bg);
        tv.setOnClickListener(v -> r.run());
        return tv;
    }
}
