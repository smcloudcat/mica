package com.mica.browser.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

/** 磨砂玻璃底：绘制模糊后的内容取样 + 玻璃染色。 */
public class FrostView extends View {

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int tintTop = 0xB8FFFFFF;
    private int tintBottom = 0xD2F7F9FF;
    private float tintAlpha = 1f;
    private boolean sheen = true;

    public FrostView(Context c) {
        super(c);
        Backdrop.register(this);
        setWillNotDraw(false);
    }

    public FrostView(Context c, AttributeSet a) {
        super(c, a);
        Backdrop.register(this);
    }

    public FrostView tint(int top, int bottom) {
        this.tintTop = top;
        this.tintBottom = bottom;
        invalidate();
        return this;
    }

    public FrostView tintAlpha(float a) {
        this.tintAlpha = a;
        invalidate();
        return this;
    }

    public FrostView sheen(boolean s) {
        this.sheen = s;
        invalidate();
        return this;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        Backdrop.register(this);
        post(Backdrop::requestRefresh);
    }

    @Override
    protected void onDetachedFromWindow() {
        Backdrop.unregister(this);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        Bitmap bmp = Backdrop.bitmap();
        if (bmp != null && !bmp.isRecycled() && Backdrop.valid()) {
            View src = Backdrop.source();
            if (src != null && src.getWidth() > 0) {
                int[] loc = new int[2];
                int[] sloc = new int[2];
                getLocationInWindow(loc);
                src.getLocationInWindow(sloc);
                float sx = bmp.getWidth() / (float) src.getWidth();
                float sy = bmp.getHeight() / (float) src.getHeight();
                Rect s = new Rect(
                        Math.round((loc[0] - sloc[0]) * sx),
                        Math.round((loc[1] - sloc[1]) * sy),
                        Math.round((loc[0] - sloc[0] + w) * sx),
                        Math.round((loc[1] - sloc[1] + h) * sy));
                s.left = Math.max(0, s.left);
                s.top = Math.max(0, s.top);
                s.right = Math.min(bmp.getWidth(), s.right);
                s.bottom = Math.min(bmp.getHeight(), s.bottom);
                if (s.width() > 0 && s.height() > 0) {
                    canvas.drawBitmap(bmp, s, new Rect(0, 0, w, h), paint);
                }
            }
        }
        tintPaint.setShader(new LinearGradient(0, 0, 0, h, tintTop, tintBottom, Shader.TileMode.CLAMP));
        tintPaint.setAlpha((int) (255 * tintAlpha));
        canvas.drawRect(0, 0, w, h, tintPaint);
        if (sheen) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new LinearGradient(0, 0, 0, Math.max(1, h * 0.5f),
                    0x22FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h * 0.5f, p);
        }
    }
}
