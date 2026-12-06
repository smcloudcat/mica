package com.mica.browser.ui.sheets;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.data.Prefs;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;
import com.mica.browser.web.NightMode;

/** 网页夜间：模式选择、定时区间、反色兜底。 */
public final class NightSheet {

    private NightSheet() {}

    public static void show(MainActivity a, Theme t) {
        Sheet s = new Sheet(a, t);
        s.title("网页夜间");
        s.subtitle(statusText(a));

        LinearLayout body = s.body();
        body.setPadding(0, 0, 0, Ui.dpi(a, 20));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = Ui.dpi(a, 16);
        clp.rightMargin = Ui.dpi(a, 16);

        int mode = Prefs.nightMode(a);

        // ---------------- 模式
        LinearLayout card1 = Widgets.card(a, t);
        card1.setLayoutParams(copyOf(clp));
        body.addView(card1);

        LinearLayout inner = Ui.column(a);
        inner.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 14), Ui.dpi(a, 20), Ui.dpi(a, 16));
        inner.addView(Ui.text(a, "何时变暗", 14f, t.textPrimary));

        LinearLayout chips = Ui.row(a);
        chips.setPadding(0, Ui.dpi(a, 12), 0, 0);
        String[] labels = {"跟随系统", "总是开启", "定时", "关闭"};
        int[] values = {Prefs.NIGHT_SYSTEM, Prefs.NIGHT_ALWAYS, Prefs.NIGHT_SCHEDULE, Prefs.NIGHT_OFF};
        for (int i = 0; i < labels.length; i++) {
            final int v = values[i];
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) lp.leftMargin = Ui.dpi(a, 8);
            chips.addView(chip(a, t, labels[i], mode == v, view -> {
                Prefs.setNightMode(a, v);
                a.applyWebSettings();
                a.reload();
                rebuild(a, t, s);
            }), lp);
        }
        inner.addView(chips);

        TextView hint = Ui.text(a, modeHint(a, mode), 11.5f, t.textTertiary);
        hint.setPadding(0, Ui.dpi(a, 12), 0, 0);
        hint.setLineSpacing(Ui.dp(a, 2.5f), 1f);
        inner.addView(hint);
        card1.addView(inner);

        // ---------------- 定时
        if (mode == Prefs.NIGHT_SCHEDULE) {
            LinearLayout card2 = Widgets.card(a, t);
            card2.setLayoutParams(copyOf(clp));
            body.addView(card2);
            card2.addView(hourRow(a, t, "开始时间", Prefs.nightStartHour(a), v -> {
                Prefs.setNightStartHour(a, v);
                a.applyWebSettings();
                a.reload();
            }));
            card2.addView(Ui.divider(a, t.divider, Ui.dpi(a, 20)));
            card2.addView(hourRow(a, t, "结束时间", Prefs.nightEndHour(a), v -> {
                Prefs.setNightEndHour(a, v);
                a.applyWebSettings();
                a.reload();
            }));
            LinearLayout tl = Ui.column(a);
            tl.setPadding(Ui.dpi(a, 20), 0, Ui.dpi(a, 20), Ui.dpi(a, 14));
            tl.addView(Ui.text(a, "当前区间 " + NightMode.scheduleLabel(a)
                    + (NightMode.inSchedule(
                    java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY),
                    Prefs.nightStartHour(a), Prefs.nightEndHour(a)) ? " · 已生效" : " · 未生效"),
                    11.5f, t.textTertiary));
            card2.addView(tl);
        }

        // ---------------- 兜底
        LinearLayout card3 = Widgets.card(a, t);
        card3.setLayoutParams(copyOf(clp));
        body.addView(card3);
        card3.addView(switchRow(a, t, Icons.BOLT, "强制反色兜底",
                "站点本身不支持深色时，用反色把页面压暗；已是深色的站点自动跳过",
                Prefs.nightForceInvert(a), v -> {
                    Prefs.setNightForceInvert(a, v);
                    a.applyWebSettings();
                    a.reload();
                }));

        LinearLayout tip = Ui.column(a);
        tip.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 4), Ui.dpi(a, 20), Ui.dpi(a, 16));
        tip.addView(Ui.text(a,
                "说明：系统级算法暗化只在应用本身处于深色主题时生效，"
                        + "所以浅色主题下需要靠反色兜底。图片和视频会被二次反色还原，不会变色。",
                11.5f, t.textTertiary));
        body.addView(tip);

        s.show();
    }

    // ---------------------------------------------------------------- 辅助

    private static String statusText(MainActivity a) {
        return NightMode.active(a) ? "当前已生效" : "当前未生效";
    }

    private static String modeHint(MainActivity a, int mode) {
        switch (mode) {
            case Prefs.NIGHT_ALWAYS:
                return "打开任何网页都会尝试压暗。";
            case Prefs.NIGHT_SCHEDULE:
                return "只在设定时段内生效，适合睡前固定关灯。";
            case Prefs.NIGHT_OFF:
                return "完全关闭，网页按站点自身配色显示。";
            case Prefs.NIGHT_SYSTEM:
            default:
                return "跟随系统深色模式；系统是浅色时网页也保持原色。";
        }
    }

    /** 0-23 点的小时选择（SeekBar，避免 24 个 chip 挤爆）。 */
    private static View hourRow(MainActivity a, Theme t, String title, int hour, IntConsumer onChange) {
        LinearLayout col = Ui.column(a);
        col.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 12), Ui.dpi(a, 20), Ui.dpi(a, 8));

        LinearLayout head = Ui.row(a);
        head.addView(Ui.text(a, title, 13.5f, t.textPrimary),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView val = Ui.boldText(a, String.format(java.util.Locale.CHINA, "%02d:00", hour),
                13f, t.accent);
        head.addView(val);
        col.addView(head);

        SeekBar bar = new SeekBar(a);
        bar.setMax(23);
        bar.setProgress(Math.max(0, Math.min(23, hour)));
        bar.setPadding(0, Ui.dpi(a, 10), 0, 0);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                val.setText(String.format(java.util.Locale.CHINA, "%02d:00", progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                onChange.accept(sb.getProgress());
            }
        });
        col.addView(bar);
        return col;
    }

    private static TextView chip(MainActivity a, Theme t, String text, boolean on,
                                 View.OnClickListener l) {
        TextView tv = Ui.boldText(a, text, 12.5f, on ? 0xFFFFFFFF : t.textSecondary);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dpi(a, 6), Ui.dpi(a, 9), Ui.dpi(a, 6), Ui.dpi(a, 9));
        tv.setBackground(on ? Ui.gradient(new int[]{t.accent, t.accent2}, Ui.dpi(a, 16))
                : Ui.round(t.dark ? 0x1AFFFFFF : 0x0F000000, Ui.dpi(a, 16)));
        tv.setOnClickListener(l);
        return tv;
    }

    private static View switchRow(MainActivity a, Theme t, int icon, String title, String sub,
                                  boolean value, BoolConsumer onChange) {
        Widgets.Toggle tg = new Widgets.Toggle(a)
                .colors(t.accent, t.dark ? 0x33FFFFFF : 0x22000000, 0xFFFFFFFF)
                .checked(value)
                .label(title);
        tg.setOnClickListener(v -> {
            tg.set(!tg.isChecked());
            onChange.accept(tg.isChecked());
        });
        LinearLayout row = Widgets.row(a, t, icon, title, sub, tg, null);
        row.setOnClickListener(v -> {
            tg.set(!tg.isChecked());
            onChange.accept(tg.isChecked());
        });
        Ui.addRipple(row, Ui.round(0x00000000, Ui.dpi(a, 14)),
                t.dark ? 0x18FFFFFF : 0x0D000000);
        return row;
    }

    private static void rebuild(MainActivity a, Theme t, Sheet old) {
        old.dismiss();
        a.postDelayed(() -> show(a, t), 130);
    }

    private static LinearLayout.LayoutParams copyOf(LinearLayout.LayoutParams src) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(src.width, src.height);
        p.leftMargin = src.leftMargin;
        p.rightMargin = src.rightMargin;
        return p;
    }

    interface BoolConsumer {
        void accept(boolean v);
    }

    interface IntConsumer {
        void accept(int v);
    }
}
