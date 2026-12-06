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
        s.title("请求详情");
        s.subtitle(r.method + " · " + r.typeText());

        LinearLayout body = s.body();
        body.setPadding(0, 0, 0, Ui.dpi(a, 20));

        // ---------------- 概览
        LinearLayout head = card(a, t);
        TextView overview = mono(a, t, 11.5f);
        overview.setText("方法    " + r.method + "\n"
                + "状态    " + r.statusText() + (r.respMessage != null ? " " + r.respMessage : "")
                + (r.headOnly ? "（HEAD 探测）" : "") + "\n"
                + "类型    " + r.typeText() + "\n"
                + "耗时    " + r.durationText() + "\n"
                + "大小    " + r.sizeText()
                + (r.protocol != null && !r.protocol.isEmpty() ? "  ·  " + r.protocol : "") + "\n"
                + "时间    " + r.timeText() + (r.mainFrame ? "  ·  主文档" : ""));
        head.addView(overview);

        head.addView(label(a, t, "URL", 10));
        TextView url = mono(a, t, 11f);
        url.setTextColor(t.textPrimary);
        url.setText(r.url);
        head.addView(url);

        head.addView(label(a, t, "发起者", 10));
        TextView init = mono(a, t, 11f);
        init.setText(r.initiatorText());
        head.addView(init);
        body.addView(head);

        // ---------------- 请求标头
        body.addView(Widgets.sectionTitle(a, t, "请求标头", "复制",
                v -> copy(a, headersText(r.requestHeaders))));
        LinearLayout reqCard = card(a, t);
        TextView reqHeaders = mono(a, t, 10.5f);
        reqHeaders.setText(r.requestHeaders.isEmpty() ? "（WebView 没有提供请求头）"
                : headersText(r.requestHeaders));
        reqCard.addView(reqHeaders);
        body.addView(reqCard);

        // ---------------- 响应
        body.addView(Widgets.sectionTitle(a, t, "响应标头", null, null));
        LinearLayout respCard = card(a, t);
        TextView respNote = Ui.text(a,
                "以下响应由本面板另发一次只读请求取得（GET + Range 或 HEAD），"
                        + "不是 WebView 那次请求的原始响应，状态行可能不同。",
                10.5f, t.textTertiary);
        respNote.setLineSpacing(Ui.dp(a, 2.5f), 1f);
        respNote.setPadding(0, 0, 0, Ui.dpi(a, 8));
        respCard.addView(respNote);
        TextView respHeaders = mono(a, t, 10.5f);
        respCard.addView(respHeaders);
        body.addView(respCard);

        body.addView(Widgets.sectionTitle(a, t, "响应预览", null, null));
        LinearLayout previewCard = card(a, t);
        TextView preview = mono(a, t, 10.5f);
        previewCard.addView(preview);
        body.addView(previewCard);

        LinearLayout ops = Ui.row(a);
        ops.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 12), Ui.dpi(a, 16), 0);
        ops.addView(pill(a, t, "复制 URL", 0xFFFFFFFF, t.accent, v -> copy(a, r.url)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        gap.leftMargin = Ui.dpi(a, 8);
        ops.addView(pill(a, t, "重新读取", t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
            r.probed = false;
            r.probing = false;
            load(a, s, t, r, respHeaders, preview);
        }), gap);
        body.addView(ops);

        LinearLayout ops2 = Ui.row(a);
        ops2.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 10), Ui.dpi(a, 16), 0);
        ops2.addView(pill(a, t, "复制响应头", t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary,
                v -> copy(a, r.respHeaders == null ? "" : headersText(r.respHeaders))),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams gap2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        gap2.leftMargin = Ui.dpi(a, 8);
        ops2.addView(pill(a, t, "复制响应体", t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary,
                v -> copy(a, r.preview == null ? "" : r.preview)), gap2);
        body.addView(ops2);

        s.show();
        load(a, s, t, r, respHeaders, preview);
    }

    /** 取响应：只有点开或点「重新读取」时才真的发一次只读请求。 */
    private static void load(MainActivity a, Sheet s, Theme t, NetRecord r,
                             TextView headers, TextView preview) {
        headers.setTextColor(t.textTertiary);
        headers.setText("正在读取响应头…");
        preview.setTextColor(t.textTertiary);
        preview.setText("正在读取响应体…");
        NetProbe.load(a, r, rec -> {
            if (rec.probeError != null) {
                headers.setTextColor(t.textTertiary);
                headers.setText(rec.probeError);
                preview.setTextColor(t.textTertiary);
                preview.setText("没有取到响应内容。");
                return;
            }
            headers.setTextColor(t.textSecondary);
            headers.setText(rec.respHeaders == null || rec.respHeaders.isEmpty()
                    ? "（没有响应头）" : headersText(rec.respHeaders));
            if (rec.previewBinary) {
                preview.setTextColor(t.textTertiary);
                preview.setText("二进制内容（" + rec.respMime + "，" + rec.sizeText()
                        + "），为节省流量不展示正文。");
            } else if (rec.preview == null || rec.preview.isEmpty()) {
                preview.setTextColor(t.textTertiary);
                preview.setText("响应体为空。");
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
