package com.mica.browser.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 通用 UI 工具：尺寸、圆角、字体、涟漪。 */
public final class Ui {

    private Ui() {}

    public static float dp(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    public static int dpi(Context c, float v) {
        return Math.round(dp(c, v));
    }

    public static int sp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                c.getResources().getDisplayMetrics()));
    }

    /** 平板 / 大屏（最小宽度 ≥ 600dp）。 */
    public static boolean isWide(Context c) {
        return c.getResources().getConfiguration().smallestScreenWidthDp >= 600;
    }

    /** 当前屏幕宽度是否为横向大屏（≥ 900dp）。 */
    public static boolean isLandscapeWide(Context c) {
        return c.getResources().getConfiguration().screenWidthDp >= 900;
    }

    /** 内容最大宽度（dp 上限），用于平板居中排版。 */
    public static int maxContentWidth(Context c, int maxDp) {
        int w = c.getResources().getDisplayMetrics().widthPixels;
        return Math.min(w - dpi(c, 48), dpi(c, maxDp));
    }

    public static int alpha(int color, int a) {
        return (color & 0x00FFFFFF) | ((a & 0xFF) << 24);
    }

    public static int blend(int c1, int c2, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int a = (int) (Color.alpha(c1) + (Color.alpha(c2) - Color.alpha(c1)) * t);
        int r = (int) (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * t);
        int g = (int) (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * t);
        int b = (int) (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * t);
        return Color.argb(a, r, g, b);
    }

    public static GradientDrawable round(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    public static GradientDrawable roundStroke(int color, float radius, int strokeColor, float strokeW) {
        GradientDrawable d = round(color, radius);
        if (strokeW > 0) d.setStroke(Math.max(1, Math.round(strokeW)), strokeColor);
        return d;
    }

    /** 顶部圆角（底部直角），用于底部弹层。 */
    public static GradientDrawable roundTop(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
        return d;
    }

    public static GradientDrawable gradient(int[] colors, float radius) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors);
        d.setCornerRadius(radius);
        d.setDither(true);
        return d;
    }

    public static void ripple(View v, int rippleColor) {
        ((android.graphics.drawable.RippleDrawable) v.getBackground()).setColor(
                ColorStateList.valueOf(rippleColor));
    }

    /** 保留原有背景，只叠加涟漪。 */
    public static void rippleKeep(View v, int rippleColor) {
        Drawable base = v.getBackground();
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), base, null));
    }

    public static void addRipple(View v, Drawable base, int rippleColor) {
        RippleDrawable r = new RippleDrawable(ColorStateList.valueOf(rippleColor), base, null);
        v.setBackground(r);
    }

    public static TextView text(Context c, CharSequence s, float sizeSp, int color) {
        TextView tv = new TextView(c);
        tv.setText(s);
        tv.setTextSize(sizeSp);
        tv.setTextColor(color);
        tv.setIncludeFontPadding(false);
        return tv;
    }

    public static TextView boldText(Context c, CharSequence s, float sizeSp, int color) {
        TextView tv = text(c, s, sizeSp, color);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return tv;
    }

    public static TextView ellipsize(TextView tv) {
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        return tv;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    public static ViewGroup.LayoutParams match() {
        return new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
    }

    public static ViewGroup.LayoutParams wrap() {
        return new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    public static View spacer(Context c, int h) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, h));
        return v;
    }

    public static View divider(Context c, int color, int insetPx) {
        View v = new View(c);
        v.setBackgroundColor(color);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(dp(c, 0.7f))));
        lp.leftMargin = insetPx;
        lp.rightMargin = insetPx;
        v.setLayoutParams(lp);
        return v;
    }

    public static void setMargins(View v, int l, int t, int r, int b) {
        ViewGroup.LayoutParams p = v.getLayoutParams();
        if (p instanceof ViewGroup.MarginLayoutParams) {
            ((ViewGroup.MarginLayoutParams) p).setMargins(l, t, r, b);
            v.setLayoutParams(p);
        }
    }

    public static void setHeight(View v, int h) {
        ViewGroup.LayoutParams p = v.getLayoutParams();
        if (p == null) p = new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h);
        p.height = h;
        v.setLayoutParams(p);
    }
}
