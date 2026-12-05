package com.mica.browser.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** 单色线条图标视图。 */
public class IconView extends View {

    private int type;
    private int color = 0xFF000000;
    private float strokeRatio = 0.075f;
    private float paddingRatio = 0.23f;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public IconView(Context c) {
        super(c);
        paint.setColor(color);
    }

    public IconView(Context c, int type, int color) {
        this(c);
        this.type = type;
        this.color = color;
        paint.setColor(color);
    }

    public IconView setType(int t) {
        this.type = t;
        invalidate();
        return this;
    }

    public int getType() {
        return type;
    }

    public IconView setIconColor(int c) {
        this.color = c;
        paint.setColor(c);
        invalidate();
        return this;
    }

    public IconView stroke(float ratio) {
        this.strokeRatio = ratio;
        invalidate();
        return this;
    }

    public IconView padding(float ratio) {
        this.paddingRatio = ratio;
        invalidate();
        return this;
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        // 默认 24dp；避免 WRAP_CONTENT 下被量成 0×0 而“消失”
        int def = Ui.dpi(getContext(), 24);
        setMeasuredDimension(resolveSize(def, widthSpec), resolveSize(def, heightSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        float side = Math.min(w, h);
        if (side <= 0) return;
        float inner = side * (1f - 2f * paddingRatio);
        float strokeW = inner * strokeRatio;
        paint.setStrokeWidth(strokeW);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);

        int save = canvas.save();
        canvas.translate((w - inner) / 2f, (h - inner) / 2f);
        canvas.scale(inner, inner);
        Paint p = paint;
        // 在单位坐标系内绘制：strokeWidth 需换算回单位坐标
        p.setStrokeWidth(strokeW / inner);
        Icons.draw(canvas, type, p);
        Icons.drawDots(canvas, type, p, strokeW / inner);
        canvas.restoreToCount(save);
    }
}
