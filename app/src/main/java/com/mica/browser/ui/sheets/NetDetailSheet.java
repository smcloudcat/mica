package com.mica.browser.ui.sheets;

import com.mica.browser.app.Logs;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.devtools.NetProbe;
import com.mica.browser.devtools.NetRecord;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;

import java.util.Map;

/** 单条网络请求的详情：概览、请求标头、响应标头、响应预览。 */
public final class NetDetailSheet {

    private NetDetailSheet() {}

    public static void show(MainActivity a, Theme t, NetRecord r) {
        if (r == null) return;
        Sheet s = new Sheet(a, t);
        s.title(I18n.s(R.string.p34_net_title));
        s.subtitle(r.method + " · " + r.typeText());

        LinearLayout body = s.body();
        body.setPadding(0, 0, 0, Ui.dpi(a, 20));

        // ---------------- 概览
        LinearLayout head = card(a, t);
        TextView overview = mono(a, t, 11.5f);
        overview.setText(I18n.s(R.string.p34_net_overview,
                r.method, r.statusText(), r.respMessage != null ? " " + r.respMessage : "",
                r.headOnly ? I18n.s(R.string.p34_net_head_probe) : "", r.typeText(),
                r.durationText(), r.sizeText(),
                r.protocol != null && !r.protocol.isEmpty() ? "  ·  " + r.protocol : "",
                r.timeText(), r.mainFrame ? I18n.s(R.string.p34_net_main_document) : ""));
        head.addView(overview);

        head.addView(label(a, t, "URL", 10));
        TextView url = mono(a, t, 11f);
        url.setTextColor(t.textPrimary);
        url.setText(r.url);
        head.addView(url);

        head.addView(label(a, t, I18n.s(R.string.p34_net_initiator), 10));
        TextView init = mono(a, t, 11f);
        init.setText(r.initiatorText());
        head.addView(init);
        body.addView(head);

        // ---------------- 请求标头
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_net_request_headers), I18n.s(R.string.p34_net_copy),
                v -> copy(a, headersText(r.requestHeaders))));
        LinearLayout reqCard = card(a, t);
        TextView reqHeaders = mono(a, t, 10.5f);
        reqHeaders.setText(r.requestHeaders.isEmpty() ? I18n.s(R.string.p34_net_no_request_headers)
                : headersText(r.requestHeaders));
        reqCard.addView(reqHeaders);
        body.addView(reqCard);

        // ---------------- 响应
        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_net_response_headers), null, null));
        LinearLayout respCard = card(a, t);
        TextView respNote = Ui.text(a,
                I18n.s(R.string.p34_net_response_note),
                10.5f, t.textTertiary);
        respNote.setLineSpacing(Ui.dp(a, 2.5f), 1f);
        respNote.setPadding(0, 0, 0, Ui.dpi(a, 8));
        respCard.addView(respNote);
        TextView respHeaders = mono(a, t, 10.5f);
        respCard.addView(respHeaders);
        body.addView(respCard);

        body.addView(Widgets.sectionTitle(a, t, I18n.s(R.string.p34_net_response_preview), null, null));
        LinearLayout previewCard = card(a, t);
        TextView preview = mono(a, t, 10.5f);
        previewCard.addView(preview);
        body.addView(previewCard);

        LinearLayout ops = Ui.row(a);
        ops.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 12), Ui.dpi(a, 16), 0);
        ops.addView(pill(a, t, I18n.s(R.string.p34_net_copy_url), 0xFFFFFFFF, t.accent, v -> copy(a, r.url)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        gap.leftMargin = Ui.dpi(a, 8);
        ops.addView(pill(a, t, I18n.s(R.string.p34_net_reload), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
            r.probed = false;
            r.probing = false;
            load(a, s, t, r, respHeaders, preview);
        }), gap);
        body.addView(ops);

        LinearLayout ops2 = Ui.row(a);
        ops2.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 10), Ui.dpi(a, 16), 0);
        ops2.addView(pill(a, t, I18n.s(R.string.p34_net_copy_response_headers), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary,
                v -> copy(a, r.respHeaders == null ? "" : headersText(r.respHeaders))),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams gap2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        gap2.leftMargin = Ui.dpi(a, 8);
        ops2.addView(pill(a, t, I18n.s(R.string.p34_net_copy_response_body), t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary,
                v -> copy(a, r.preview == null ? "" : r.preview)), gap2);
        body.addView(ops2);

        s.show();
        load(a, s, t, r, respHeaders, preview);
    }

    /** 取响应：只有点开或点「重新读取」时才真的发一次只读请求。 */
    private static void load(MainActivity a, Sheet s, Theme t, NetRecord r,
                             TextView headers, TextView preview) {
        headers.setTextColor(t.textTertiary);
        headers.setText(I18n.s(R.string.p34_net_loading_headers));
        preview.setTextColor(t.textTertiary);
        preview.setText(I18n.s(R.string.p34_net_loading_body));
        NetProbe.load(a, r, rec -> {
            if (rec.probeError != null) {
                headers.setTextColor(t.textTertiary);
                headers.setText(rec.probeError);
                preview.setTextColor(t.textTertiary);
                preview.setText(I18n.s(R.string.p34_net_no_response));
                return;
            }
            headers.setTextColor(t.textSecondary);
            headers.setText(rec.respHeaders == null || rec.respHeaders.isEmpty()
                    ? I18n.s(R.string.p34_net_no_response_headers) : headersText(rec.respHeaders));
            if (rec.previewBinary) {
                preview.setTextColor(t.textTertiary);
                preview.setText(I18n.s(R.string.p34_net_binary_content, rec.respMime, rec.sizeText()));
            } else if (rec.preview == null || rec.preview.isEmpty()) {
                preview.setTextColor(t.textTertiary);
                preview.setText(I18n.s(R.string.p34_net_empty_body));
            } else {
                preview.setTextColor(t.textSecondary);
                preview.setText(rec.preview);
            }
            s.subtitle(rec.method + " · " + rec.typeText() + " · " + rec.statusText());
        });
    }

    // ---------------------------------------------------------------- 小工具

    private static LinearLayout card(MainActivity a, Theme t) {
        LinearLayout c = Widgets.card(a, t);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dpi(a, 16);
        lp.rightMargin = Ui.dpi(a, 16);
        lp.topMargin = Ui.dpi(a, 4);
        c.setLayoutParams(lp);
        c.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 12), Ui.dpi(a, 16), Ui.dpi(a, 12));
        return c;
    }

    private static TextView label(MainActivity a, Theme t, String text, int topDp) {
        TextView tv = Ui.text(a, text, 10.5f, t.textTertiary);
        tv.setPadding(0, Ui.dpi(a, topDp), 0, 0);
        return tv;
    }

    private static TextView mono(MainActivity a, Theme t, float size) {
        TextView tv = Ui.text(a, "", size, t.textSecondary);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setLineSpacing(Ui.dp(a, 2.5f), 1f);
        tv.setTextIsSelectable(true);
        return tv;
    }

    private static String headersText(Map<String, String> hs) {
        if (hs == null || hs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : hs.entrySet()) {
            sb.append(e.getKey()).append(": ").append(e.getValue()).append('\n');
        }
        return sb.toString().trim();
    }

    private static TextView pill(MainActivity a, Theme t, String text, int bg, int fg,
                                 View.OnClickListener l) {
        TextView tv = Ui.boldText(a, text, 12.5f, fg);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dpi(a, 14), Ui.dpi(a, 10), Ui.dpi(a, 14), Ui.dpi(a, 10));
        tv.setBackground(Ui.round(bg, Ui.dpi(a, 16)));
        Ui.addRipple(tv, Ui.round(bg, Ui.dpi(a, 16)), 0x22888888);
        tv.setOnClickListener(l);
        return tv;
    }

    private static void copy(Context c, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("mica", text));
        } catch (Throwable e) {
            Logs.w("ui", "复制到剪贴板失败", e);
        }
    }
}
