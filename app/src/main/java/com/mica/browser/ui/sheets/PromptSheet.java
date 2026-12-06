package com.mica.browser.ui.sheets;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.mica.browser.MainActivity;
import com.mica.browser.R;
import com.mica.browser.i18n.I18n;
import com.mica.browser.ui.IconView;
import com.mica.browser.ui.Sheet;
import com.mica.browser.ui.Theme;
import com.mica.browser.ui.Ui;

/** 输入弹层（地址、订阅、查找等）。 */
public final class PromptSheet {

    public interface Callback {
        void onResult(String value, boolean confirmed);
    }

    private PromptSheet() {}

    public static void show(MainActivity a, Theme t, String title, String hint, String initial, Callback cb) {
        show(a, t, title, hint, initial, I18n.s(R.string.common_ok), InputType.TYPE_CLASS_TEXT, cb);
    }

    public static void show(MainActivity a, Theme t, String title, String hint, String initial,
                            String actionText, int inputType, Callback cb) {
        Sheet s = new Sheet(a, t);
        s.title(title);

        LinearLayout body = s.body();

        FrameLayout field = new FrameLayout(a);
        GradientDrawable bg = Ui.roundStroke(
                t.dark ? 0x1FFFFFFF : 0x0F000000, Ui.dpi(a, 16),
                t.dark ? 0x22FFFFFF : 0x1A000000, Ui.dp(a, 0.8f));
        field.setBackground(bg);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dpi(a, 52));
        flp.leftMargin = Ui.dpi(a, 20);
        flp.rightMargin = Ui.dpi(a, 20);
        flp.bottomMargin = Ui.dpi(a, 16);
        field.setLayoutParams(flp);

        EditText et = new EditText(a);
        et.setBackground(null);
        et.setHint(hint);
        et.setText(initial == null ? "" : initial);
        et.setSingleLine(true);
        et.setTextSize(15f);
        et.setTextColor(t.textPrimary);
        et.setHintTextColor(t.textTertiary);
        et.setInputType(inputType);
        et.setPadding(Ui.dpi(a, 16), 0, Ui.dpi(a, 16), 0);
        field.addView(et, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        body.addView(field);

        LinearLayout btns = Ui.row(a);
        btns.setPadding(Ui.dpi(a, 20), 0, Ui.dpi(a, 20), Ui.dpi(a, 18));
        btns.setGravity(Gravity.END);
        TextView cancel = button(a, t, I18n.s(R.string.common_cancel), false);
        cancel.setOnClickListener(v -> {
            hideKeyboard(a, et);
            s.dismiss();
            cb.onResult("", false);
        });
        TextView ok = button(a, t, actionText, true);
        ok.setOnClickListener(v -> {
            hideKeyboard(a, et);
            String val = et.getText().toString().trim();
            s.dismiss();
            cb.onResult(val, true);
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(a, 42));
        blp.leftMargin = Ui.dpi(a, 10);
        btns.addView(cancel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(a, 42)));
        btns.addView(ok, blp);
        body.addView(btns);

        s.show();
        et.postDelayed(() -> {
            et.requestFocus();
            InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT);
        }, 260);
    }

    private static TextView button(MainActivity a, Theme t, String text, boolean primary) {
        TextView tv = Ui.boldText(a, text, 14f, primary ? 0xFFFFFFFF : t.textPrimary);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dpi(a, 20), 0, Ui.dpi(a, 20), 0);
        GradientDrawable bg = primary
                ? Ui.gradient(new int[]{t.accent, t.accent2}, Ui.dpi(a, 21))
                : Ui.round(t.dark ? 0x1FFFFFFF : 0x10000000, Ui.dpi(a, 21));
        tv.setBackground(bg);
        return tv;
    }

    private static void hideKeyboard(MainActivity a, EditText et) {
        InputMethodManager imm = (InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(et.getWindowToken(), 0);
    }

    /** 简单确认弹层。 */
    public static void confirm(MainActivity a, Theme t, String title, String message,
                               String actionText, Runnable onOk) {
        Sheet s = new Sheet(a, t);
        s.title(title);
        LinearLayout body = s.body();
        TextView msg = Ui.text(a, message, 13.5f, t.textSecondary);
        msg.setPadding(Ui.dpi(a, 22), 0, Ui.dpi(a, 22), Ui.dpi(a, 18));
        msg.setLineSpacing(Ui.dp(a, 3), 1f);
        body.addView(msg);
        LinearLayout btns = Ui.row(a);
        btns.setGravity(Gravity.END);
        btns.setPadding(Ui.dpi(a, 20), 0, Ui.dpi(a, 20), Ui.dpi(a, 18));
        TextView cancel = button(a, t, I18n.s(R.string.common_cancel), false);
        cancel.setOnClickListener(v -> s.dismiss());
        TextView ok = button(a, t, actionText, true);
        ok.setOnClickListener(v -> {
            s.dismiss();
            onOk.run();
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(a, 42));
        blp.leftMargin = Ui.dpi(a, 10);
        btns.addView(cancel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dpi(a, 42)));
        btns.addView(ok, blp);
        body.addView(btns);
        s.show();
    }

    public static IconView icon(MainActivity a, int type, int color, int sizeDp) {
        IconView v = new IconView(a, type, color);
        v.setLayoutParams(new LinearLayout.LayoutParams(Ui.dpi(a, sizeDp), Ui.dpi(a, sizeDp)));
        return v;
    }
}
