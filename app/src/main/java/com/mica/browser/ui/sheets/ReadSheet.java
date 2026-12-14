package com.mica.browser.ui.sheets;

import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.browser.BrowserTab;
import com.mica.browser.data.Prefs;
import com.mica.browser.ui.Icons;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;
import com.mica.browser.ui.Widgets;
import com.mica.browser.web.ReadMath;
import com.mica.browser.web.ReadMode;

/**
 * 阅读模式面板：字号、配色，以及一个直达开关。
 *
 * <p>字号/配色改动即时下发到已打开的阅读页（{@link MainActivity#applyReadStyle()}），
 * 所以面板不用关掉就能看到效果。
 */
public final class ReadSheet {

    private ReadSheet() {}

    public static void show(MainActivity a, Theme t) {
        Sheet s = new Sheet(a, t);
        s.title(I18n.s(R.string.menu_reader));

        BrowserTab cur = a.current();
        boolean canRead = cur != null && cur.web != null && !cur.isHome && !cur.error;
        s.subtitle(cur != null && cur.reading ? I18n.s(R.string.read_sub_reading)
                : (canRead ? I18n.s(R.string.read_sub_ready)
                        : I18n.s(R.string.read_sub_none)));

        LinearLayout body = s.body();
        body.setPadding(0, 0, 0, Ui.dpi(a, 20));

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.leftMargin = Ui.dpi(a, 16);
        clp.rightMargin = Ui.dpi(a, 16);

        // ---------------- 字号
        LinearLayout card1 = Widgets.card(a, t);
        card1.setLayoutParams(copyOf(clp));
        body.addView(card1);

        LinearLayout inner = Ui.column(a);
        inner.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 14), Ui.dpi(a, 20), Ui.dpi(a, 16));

        LinearLayout head = Ui.row(a);
        head.addView(Ui.text(a, I18n.s(R.string.read_font), 14f, t.textPrimary),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final int startPct = ReadMath.clampFont(Prefs.readFont(a));
        TextView val = Ui.boldText(a, startPct + "%", 13f, t.accent);
        head.addView(val);
        inner.addView(head);

        TextView preview = Ui.text(a, I18n.s(R.string.read_sample), 14f, t.textSecondary);
        preview.setTextSize(TypedValue.COMPLEX_UNIT_PX, ReadMath.pxOf(startPct));
        preview.setLineSpacing(Ui.dp(a, 4f), 1f);
        preview.setPadding(0, Ui.dpi(a, 10), 0, 0);
        inner.addView(preview);

        SeekBar bar = new SeekBar(a);
        bar.setMax((ReadMath.FONT_MAX - ReadMath.FONT_MIN) / ReadMath.FONT_STEP);
        bar.setProgress((startPct - ReadMath.FONT_MIN) / ReadMath.FONT_STEP);
        bar.setPadding(0, Ui.dpi(a, 10), 0, 0);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                int pct = ReadMath.clampFont(ReadMath.FONT_MIN + progress * ReadMath.FONT_STEP);
                val.setText(pct + "%");
                preview.setTextSize(TypedValue.COMPLEX_UNIT_PX, ReadMath.pxOf(pct));
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                int pct = ReadMath.clampFont(
                        ReadMath.FONT_MIN + sb.getProgress() * ReadMath.FONT_STEP);
                Prefs.setReadFont(a, pct);
                a.applyReadStyle();
            }
        });
        inner.addView(bar);

        TextView minMax = Ui.text(a, "80%", 11f, t.textTertiary);
        LinearLayout scale = Ui.row(a);
        scale.addView(minMax, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView maxText = Ui.text(a, "200%", 11f, t.textTertiary);
        maxText.setGravity(Gravity.END);
        scale.addView(maxText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        inner.addView(scale);
        card1.addView(inner);

        // ---------------- 配色
        LinearLayout card2 = Widgets.card(a, t);
        card2.setLayoutParams(copyOf(clp));
        body.addView(card2);

        LinearLayout inner2 = Ui.column(a);
        inner2.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 14), Ui.dpi(a, 20), Ui.dpi(a, 16));
        inner2.addView(Ui.text(a, I18n.s(R.string.read_colors), 14f, t.textPrimary));

        LinearLayout chips = Ui.row(a);
        chips.setPadding(0, Ui.dpi(a, 12), 0, 0);
        String[] labels = {I18n.s(R.string.read_theme_light),
                I18n.s(R.string.read_theme_sepia),
                I18n.s(R.string.read_theme_dark)};
        int[] values = {ReadMath.THEME_LIGHT, ReadMath.THEME_SEPIA, ReadMath.THEME_DARK};
        int curTheme = ReadMode.userTheme(a);
        for (int i = 0; i < labels.length; i++) {
            final int v = values[i];
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) lp.leftMargin = Ui.dpi(a, 8);
            chips.addView(chip(a, t, labels[i], curTheme == v, view -> {
                Prefs.setReadTheme(a, v);
                a.applyReadStyle();
                rebuild(a, t, s);
            }), lp);
        }
        inner2.addView(chips);
        card2.addView(inner2);

        // ---------------- 开关
        LinearLayout card3 = Widgets.card(a, t);
        card3.setLayoutParams(copyOf(clp));
        body.addView(card3);

        String volumeLabel = I18n.s(R.string.reader_volume);
        Widgets.Toggle volume = new Widgets.Toggle(a)
                .colors(t.accent, t.dark ? 0x33FFFFFF : 0x22000000, 0xFFFFFFFF)
                .checked(Prefs.readVolumeKeys(a)).label(volumeLabel);
        View.OnClickListener toggleVolume = v -> {
            volume.set(!volume.isChecked());
            Prefs.setReadVolumeKeys(a, volume.isChecked());
        };
        volume.setOnClickListener(toggleVolume);
        card3.addView(Widgets.row(a, t, Icons.CHEVRON_UP, volumeLabel,
                I18n.s(R.string.reader_volume_hint), volume, toggleVolume));
        card3.addView(Ui.divider(a, t.divider, Ui.dpi(a, 20)));

        String action = cur != null && cur.reading ? I18n.s(R.string.read_exit)
                : I18n.s(R.string.read_enter);
        String sub = canRead ? I18n.s(R.string.read_enter_sub)
                : I18n.s(R.string.read_no_page_sub);
        LinearLayout actionRow = Widgets.row(a, t, Icons.READ, action, sub, null, v -> {
            if (!canRead) {
                a.toast(I18n.s(R.string.read_need_page));
                return;
            }
            s.dismiss();
            a.postDelayed(a::toggleRead, 130);
        });
        if (!canRead) actionRow.setAlpha(0.55f);
        Ui.addRipple(actionRow, Ui.round(0x00000000, Ui.dpi(a, 14)),
                t.dark ? 0x18FFFFFF : 0x0D000000);
        card3.addView(actionRow);

        // ---------------- 说明
        LinearLayout tip = Ui.column(a);
        tip.setPadding(Ui.dpi(a, 20), Ui.dpi(a, 4), Ui.dpi(a, 20), Ui.dpi(a, 16));
        tip.addView(Ui.text(a, I18n.s(R.string.read_note), 11.5f, t.textTertiary));
        body.addView(tip);

        a.showSheet(s);
    }

    // ---------------------------------------------------------------- 辅助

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
}
