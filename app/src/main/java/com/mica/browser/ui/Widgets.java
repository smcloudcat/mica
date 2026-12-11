package com.mica.browser.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 常用控件构造。 */
public final class Widgets {

    private Widgets() {}

    /**
     * 圆形图标按钮。
     *
     * @param label 读屏用的中文名；图标是 Canvas 自绘的，不给名字 TalkBack 读不出东西。
     *              故意不提供不带 label 的重载 —— 让它成为编译期约束，新代码漏写会直接编译不过
     */
    public static FrameLayout iconButton(Context c, int icon, int color, int sizeDp,
                                         String label, View.OnClickListener l) {
        FrameLayout f = new FrameLayout(c);
        int s = Ui.dpi(c, sizeDp);
        f.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        IconView iv = new IconView(c, icon, color);
        int pad = Math.round(s * 0.27f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(s, s);
        iv.setLayoutParams(lp);
        f.addView(iv);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x00000000);
        Ui.addRipple(f, bg, 0x22888888);
        f.setOnClickListener(l);
        f.setClickable(true);
        if (label != null) A11y.label(f, label);
        return f;
    }

    /** 圆形玻璃按钮（带底色）。 */
    public static FrameLayout glassButton(Context c, Theme t, int icon, int sizeDp, int bgColor, View.OnClickListener l) {
        FrameLayout f = new FrameLayout(c);
        int s = Ui.dpi(c, sizeDp);
        f.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        GradientDrawable bg = Ui.round(bgColor, s / 2f);
        Ui.addRipple(f, bg, 0x33888888);
        IconView iv = new IconView(c, icon, t.textPrimary);
        iv.setLayoutParams(new FrameLayout.LayoutParams(s, s));
        f.addView(iv);
        f.setOnClickListener(l);
        f.setClickable(true);
        return f;
    }

    public static TextView chip(Context c, Theme t, String text, int color) {
        TextView tv = Ui.text(c, text, 10.5f, color);
        tv.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        int ph = Ui.dpi(c, 7), pv = Ui.dpi(c, 3);
        tv.setPadding(ph, pv, ph, pv);
        tv.setBackground(Ui.round(Ui.alpha(color, 28), Ui.dpi(c, 6)));
        return tv;
    }

    public static LinearLayout sectionTitle(Context c, Theme t, String title, String action, View.OnClickListener onAction) {
        LinearLayout row = Ui.row(c);
        row.setPadding(Ui.dpi(c, 22), Ui.dpi(c, 18), Ui.dpi(c, 22), Ui.dpi(c, 8));
        TextView tv = Ui.boldText(c, title, 12.5f, t.textTertiary);
        row.addView(tv, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (action != null) {
            TextView a = Ui.text(c, action, 12.5f, t.accent);
            a.setPadding(Ui.dpi(c, 8), Ui.dpi(c, 2), 0, Ui.dpi(c, 2));
            a.setOnClickListener(onAction);
            row.addView(a);
        }
        return row;
    }

    /** 列表项：图标 + 标题/副标题 + 右侧内容。 */
    public static LinearLayout row(Context c, Theme t, int icon, String title, String subtitle,
                                   View trailing, View.OnClickListener click) {
        LinearLayout row = Ui.row(c);
        row.setPadding(Ui.dpi(c, 20), Ui.dpi(c, 11), Ui.dpi(c, 16), Ui.dpi(c, 11));
        if (icon != 0) {
            FrameLayout iconWrap = new FrameLayout(c);
            int s = Ui.dpi(c, 34);
            iconWrap.setLayoutParams(new LinearLayout.LayoutParams(s, s));
            GradientDrawable bg = Ui.round(Ui.alpha(t.textPrimary, t.dark ? 14 : 10), Ui.dpi(c, 11));
            iconWrap.setBackground(bg);
            IconView iv = new IconView(c, icon, t.textSecondary);
            int is = Ui.dpi(c, 34);
            iv.setLayoutParams(new FrameLayout.LayoutParams(is, is));
            iconWrap.addView(iv);
            row.addView(iconWrap);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(s, s);
            lp.rightMargin = Ui.dpi(c, 14);
            iconWrap.setLayoutParams(lp);
        }
        LinearLayout text = Ui.column(c);
        TextView tv = Ui.text(c, title, 15f, t.textPrimary);
        tv.setSingleLine(false);
        tv.setMaxLines(2);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        text.addView(tv);
        if (subtitle != null && !subtitle.isEmpty()) {
            // 副标题给两行：英文普遍比中文长 1.5–2 倍，单行会在句尾把关键信息切掉
            TextView st = Ui.text(c, subtitle, 12f, t.textSecondary);
            st.setSingleLine(false);
            st.setMaxLines(2);
            st.setEllipsize(TextUtils.TruncateAt.END);
            st.setPadding(0, Ui.dpi(c, 2), 0, 0);
            text.addView(st);
        }
        row.addView(text, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (trailing != null) {
            // 尊重 trailing 自带的尺寸（否则普通 View 用 WRAP_CONTENT 会量成 0×0）
            ViewGroup.LayoutParams ex = trailing.getLayoutParams();
            int tw = ex != null ? ex.width : ViewGroup.LayoutParams.WRAP_CONTENT;
            int th = ex != null ? ex.height : ViewGroup.LayoutParams.WRAP_CONTENT;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(tw, th);
            lp.leftMargin = Ui.dpi(c, 10);
            row.addView(trailing, lp);
        }
        if (click != null) {
            row.setOnClickListener(click);
            row.setClickable(true);
            GradientDrawable bg = Ui.round(0x00000000, Ui.dpi(c, 14));
            Ui.addRipple(row, bg, t.dark ? 0x22FFFFFF : 0x14000000);
        }
        return row;
    }

    public static LinearLayout card(Context c, Theme t) {
        LinearLayout l = Ui.column(c);
        GradientDrawable bg = Ui.roundStroke(t.glassFill, Ui.dpi(c, 18),
                t.glassStroke, Ui.dp(c, 0.7f));
        l.setBackground(bg);
        l.setClipToOutline(true);
        l.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), Ui.dpi(c, 18));
            }
        });
        return l;
    }

    /** 自定义开关。 */
    public static class Toggle extends View {
        private boolean checked;
        private float progress;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int onColor = 0xFF5B7CF7;
        private int offColor = 0x33000000;
        private int thumbColor = 0xFFFFFFFF;
        private Runnable listener;

        public Toggle(Context c) {
            super(c);
            // 自绘开关默认不可聚焦，读屏直接跳过；显式打开
            setClickable(true);
            setFocusable(true);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        }

        /** 读屏播报用的名字（一般是所在行的标题）。 */
        public Toggle label(String text) {
            setContentDescription(text);
            return this;
        }

        /**
         * 报告成标准开关。
         *
         * <p>不覆盖这个方法的话，TalkBack 只会念「视图」，也不会播报开/关状态 ——
         * 用户按了也不知道现在是什么状态。</p>
         */
        @Override
        public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            A11y.describe(info, A11y.ROLE_SWITCH, true, checked);
        }

        public Toggle colors(int on, int off, int thumb) {
            this.onColor = on;
            this.offColor = off;
            this.thumbColor = thumb;
            return this;
        }

        public Toggle checked(boolean v) {
            checked = v;
            progress = v ? 1f : 0f;
            invalidate();
            return this;
        }

        public boolean isChecked() {
            return checked;
        }

        public Toggle onChange(Runnable r) {
            this.listener = r;
            return this;
        }

        public void set(boolean v) {
            if (checked == v) return;
            checked = v;
            animateTo(v ? 1f : 0f);
            if (listener != null) listener.run();
        }

        private void animateTo(float target) {
            android.animation.ValueAnimator va = android.animation.ValueAnimator.ofFloat(progress, target);
            va.setDuration(180);
            va.addUpdateListener(a -> {
                progress = (float) a.getAnimatedValue();
                invalidate();
            });
            va.start();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(Ui.dpi(getContext(), 42), Ui.dpi(getContext(), 25));
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float r = h / 2f;
            int col = Ui.blend(offColor, onColor, progress);
            paint.setColor(col);
            c.drawRoundRect(new RectF(0, 0, w, h), r, r, paint);
            float thumbR = r - Ui.dp(getContext(), 2.5f);
            float cx = thumbR + Ui.dp(getContext(), 2.5f) + progress * (w - 2 * thumbR - Ui.dp(getContext(), 5f));
            // 阴影改用叠加的半透明圆：setShadowLayer 只能走软件图层，
            // 而软件图层夹在滚动容器里会拖慢滑动
            paint.setColor(0x16000000);
            c.drawCircle(cx, h / 2f + Ui.dp(getContext(), 1f), thumbR * 1.08f, paint);
            paint.setColor(thumbColor);
            c.drawCircle(cx, h / 2f, thumbR, paint);
        }
    }

    /** 单选圆点。 */
    public static class Radio extends View {
        private boolean checked;
        private int accent = Color.BLUE;
        private int ring = 0x33000000;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public Radio(Context c) {
            super(c);
        }

        public Radio colors(int accent, int ring) {
            this.accent = accent;
            this.ring = ring;
            return this;
        }

        public void setChecked(boolean v) {
            checked = v;
            invalidate();
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(Ui.dpi(getContext(), 20), Ui.dpi(getContext(), 20));
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(cx, cy);
            if (checked) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(accent);
                c.drawCircle(cx, cy, r, paint);
                paint.setColor(0xFFFFFFFF);
                c.drawCircle(cx, cy, r * 0.42f, paint);
            } else {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Ui.dp(getContext(), 1.4f));
                paint.setColor(ring);
                c.drawCircle(cx, cy, r - Ui.dp(getContext(), 1f), paint);
            }
        }
    }

    public static View dot(Context c, Theme t) {
        View v = new View(c);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(t.textTertiary);
        v.setBackground(d);
        v.setLayoutParams(new LinearLayout.LayoutParams(Ui.dpi(c, 3), Ui.dpi(c, 3)));
        return v;
    }

    public static LinearLayout.LayoutParams centered(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static TextView label(Context c, Theme t, String s) {
        TextView tv = Ui.text(c, s, 13f, t.textSecondary);
        tv.setPadding(Ui.dpi(c, 22), Ui.dpi(c, 6), Ui.dpi(c, 22), Ui.dpi(c, 6));
        tv.setLineSpacing(Ui.dp(c, 3), 1f);
        return tv;
    }
}
