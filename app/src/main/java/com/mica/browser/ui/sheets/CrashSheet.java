package com.mica.browser.ui.sheets;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.app.CrashLog;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 崩溃日志面板：展示最近一次崩溃的堆栈，可复制或清空。 */
public final class CrashSheet {

    private final MainActivity a;
    private final Theme t;
    private final Sheet sheet;
    private final LinearLayout content;

    private CrashSheet(MainActivity a, Theme t) {
        this.a = a;
        this.t = t;
        sheet = new Sheet(a, t);
        sheet.title("崩溃日志");
        sheet.maxHeightRatio(0.9f);
        content = sheet.body();
        content.setPadding(0, 0, 0, Ui.dpi(a, 20));
    }

    public static void show(MainActivity a, Theme t) {
        CrashSheet s = new CrashSheet(a, t);
        s.build();
        s.sheet.show();
    }

    private void build() {
        content.removeAllViews();
        String text = CrashLog.latest(a);
        int count = CrashLog.count(a);

        content.addView(note(count));
        if (text.isEmpty()) {
            content.addView(emptyCard());
            return;
        }
        content.addView(section("最近一次崩溃"));
        content.addView(logCard(text));
        content.addView(actions(text));
    }

    private View note(int count) {
        TextView tv = Ui.text(a, count <= 0
                ? "只记录 Java 层未捕获异常，日志留在本机，不会自动上传。"
                : "本机共 " + count + " 份日志，只保留最近 5 份；日志不会自动上传。",
                12f, t.textTertiary);
        tv.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 12), Ui.dpi(a, 20), Ui.dpi(a, 4));
        tv.setLineSpacing(Ui.dp(a, 2), 1f);
        return tv;
    }

    private String latestTimeText() {
        long ts = CrashLog.latestTime(a);
        if (ts <= 0) return "";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(ts));
    }

    private View emptyCard() {
        LinearLayout card = card();
        LinearLayout col = Ui.column(a);
        col.setPadding(Ui.dpi(a, 18), Ui.dpi(a, 18), Ui.dpi(a, 18), Ui.dpi(a, 18));
        col.addView(Ui.boldText(a, "没有崩溃记录", 14f, t.textPrimary));
        TextView sub = Ui.text(a, "应用运行正常。如果遇到闪退，重新打开这里就能看到堆栈。",
                12f, t.textSecondary);
        sub.setPadding(0, Ui.dpi(a, 6), 0, 0);
        sub.setLineSpacing(Ui.dp(a, 2), 1f);
        col.addView(sub);
        card.addView(col);
        return card;
    }

    private View logCard(String text) {
        LinearLayout card = card();
        LinearLayout col = Ui.column(a);
        col.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 12), Ui.dpi(a, 16), Ui.dpi(a, 12));

        TextView meta = Ui.text(a, latestTimeText(), 11f, t.textTertiary);
        meta.setPadding(0, 0, 0, Ui.dpi(a, 8));
        col.addView(meta);

        TextView tv = Ui.text(a, text, 10.5f, t.textSecondary);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setLineSpacing(Ui.dp(a, 2.5f), 1f);
        tv.setTextIsSelectable(true);
        col.addView(tv);

        card.addView(col);
        return card;
    }

    private View actions(String text) {
        LinearLayout ops = Ui.row(a);
        ops.setPadding(Ui.dpi(a, 16), Ui.dpi(a, 12), Ui.dpi(a, 16), 0);

        ops.addView(pill("复制全部", 0xFFFFFFFF, t.accent, v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    a.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("crash", text));
            a.toast("崩溃日志已复制");
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        LinearLayout.LayoutParams g = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        g.leftMargin = Ui.dpi(a, 8);
        ops.addView(pill("清空日志", t.dark ? 0x1AFFFFFF : 0x0F000000, t.textPrimary, v -> {
            CrashLog.clear(a);
            a.toast("已清空崩溃日志");
            build();
        }), g);
        return ops;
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

    private TextView pill(String text, int bg, int fg, View.OnClickListener l) {
        TextView tv = Ui.boldText(a, text, 12.5f, fg);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dpi(a, 14), Ui.dpi(a, 9), Ui.dpi(a, 14), Ui.dpi(a, 9));
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(Ui.dpi(a, 12));
        d.setColor(bg);
        tv.setBackground(d);
        tv.setOnClickListener(l);
        return tv;
    }
}
