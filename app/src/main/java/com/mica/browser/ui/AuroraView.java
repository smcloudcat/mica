package com.mica.browser.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;
import android.view.animation.LinearInterpolator;

import java.lang.ref.WeakReference;

/**
 * 首页极光渐变背景。
 *
 * <p>这块曾经是全 App 卡顿的主因，踩过的坑按顺序：</p>
 * <ul>
 *   <li>{@code LAYER_TYPE_SOFTWARE} + 每帧全屏重绘：整块渐变在 CPU 上光栅化。</li>
 *   <li>直接在全屏尺寸铺 4 个渐变：GPU 每帧要填两千万像素，首页静止时 93% 的帧超 deadline。</li>
 *   <li>改成"每帧软件画到小图"：渐变填充在 CPU 上要 20ms，主线程直接死。</li>
 *   <li>改成"预渲染贴图 + 每帧 4 次 drawBitmap"：还是 65% 的帧超时。</li>
 * </ul>
 *
 * <p>最终方案：渐变只在尺寸变化时预渲染<b>一次</b>，之后的"流动"全靠
 * {@code scale} / {@code translation} 属性动画 —— 只更新 RenderNode 的变换矩阵，
 * 完全不触发 onDraw，等于零重绘。极光本来就是模糊装饰，
 * 整体缓慢漂移 + 呼吸缩放看起来完全一样。</p>
 */
public class AuroraView extends View {

    /** 属性动画的刷新间隔：80ms ≈ 12fps，缓慢漂移够用了。 */
    private static final long FRAME_MS = 80;
    /** 预渲染贴图相对真实尺寸的缩放比。极光本身模糊，放大看不出。 */
    private static final float TEX_SCALE = 0.25f;
    /** overscan：放大一点，漂移时才不会露边。 */
    private static final float OVERSCAN = 1.16f;

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

    private float phase;
    private ValueAnimator anim;
    private int bgTop, bgBottom;

    private Bitmap bgTex;
    private final Bitmap[] blobTex = new Bitmap[3];
    private final float[] blobR = new float[3];

    private final Rect dstRect = new Rect();
    private long lastInvalidate;

    private static WeakReference<AuroraView> last;

    public AuroraView(Context c) {
        super(c);
        last = new WeakReference<>(this);
        setScaleX(OVERSCAN);
        setScaleY(OVERSCAN);
    }

    public void colors(int bgTop, int bgBottom) {
        this.bgTop = bgTop;
        this.bgBottom = bgBottom;
        releaseTex();
        invalidate();
    }

    /** 弹层打开时把极光停掉：视觉上已经被遮住，没必要继续吃 GPU。 */
    public static void pauseAll() {
        AuroraView v = last == null ? null : last.get();
        if (v != null) v.pause();
    }

    public static void resumeAll() {
        AuroraView v = last == null ? null : last.get();
        if (v != null) v.resume();
    }

    private void pause() {
        if (anim != null && anim.isStarted() && !anim.isPaused()) anim.pause();
    }

    private void resume() {
        if (anim != null && anim.isPaused()) anim.resume();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        last = new WeakReference<>(this);
        setScaleX(OVERSCAN);
        setScaleY(OVERSCAN);
        if (anim == null) {
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(26000);
            anim.setRepeatCount(ValueAnimator.INFINITE);
            anim.setInterpolator(new LinearInterpolator());
            anim.addUpdateListener(a -> {
                phase = (float) a.getAnimatedValue();
                long now = SystemClock.uptimeMillis();
                if (now - lastInvalidate < FRAME_MS) return;
                lastInvalidate = now;
                applyDrift();
            });
            anim.start();
        }
    }

    /** 只改变换矩阵：不触发 onDraw，不重绘任何像素。 */
    private void applyDrift() {
        double d = phase * 2 * Math.PI;
        float wobble = (float) (0.035 * Math.sin(d));
        float driftX = (float) (0.028 * Math.sin(d + 1.1));
        float driftY = (float) (0.022 * Math.cos(d * 0.8));
        setScaleX(OVERSCAN + wobble * 0.5f);
        setScaleY(OVERSCAN + wobble * 0.5f);
        setTranslationX(getWidth() * driftX);
        setTranslationY(getHeight() * driftY);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        releaseTex();
    }

    private void releaseTex() {
        if (bgTex != null && !bgTex.isRecycled()) bgTex.recycle();
        bgTex = null;
        for (int i = 0; i < blobTex.length; i++) {
            if (blobTex[i] != null && !blobTex[i].isRecycled()) blobTex[i].recycle();
            blobTex[i] = null;
        }
    }

    /** 预渲染：整个生命周期里基本只跑一次。 */
    private void buildTex(int w, int h) {
        releaseTex();
        try {
            int bw = Math.max(16, Math.round(w * TEX_SCALE));
            int bh = Math.max(16, Math.round(h * TEX_SCALE));
            bgTex = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bgTex);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new LinearGradient(0, 0, bw * 0.4f, bh, bgTop, bgBottom,
                    Shader.TileMode.CLAMP));
            c.drawRect(0, 0, bw, bh, p);
            p.setShader(null);

            float[] r = {w * 0.75f, w * 0.70f, w * 0.85f};
            int[] color = {0xFF7C8CFF, 0xFFB58CFF, 0xFF63E0CE};
            int[] mask = {0x4A000000, 0x3A000000, 0x3A000000};
            for (int i = 0; i < 3; i++) {
                blobR[i] = Math.max(1f, r[i]);
                int size = Math.max(8, Math.round(blobR[i] * 2 * TEX_SCALE));
                Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                Canvas bc = new Canvas(b);
                Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
                int core = (color[i] & 0x00FFFFFF) | (mask[i] & 0xFF000000);
                bp.setShader(new RadialGradient(size / 2f, size / 2f, size / 2f,
                        new int[]{core, 0x00FFFFFF}, new float[]{0f, 1f}, Shader.TileMode.CLAMP));
                bc.drawRect(0, 0, size, size, bp);
                blobTex[i] = b;
            }
        } catch (Throwable t) {
            releaseTex();
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (bgTex == null || blobTex[0] == null) buildTex(w, h);
        if (bgTex == null) return;

        dstRect.set(0, 0, w, h);
        c.drawBitmap(bgTex, null, dstRect, paint);

        drawBlob(c, 0, w * 0.22f, h * 0.16f);
        drawBlob(c, 1, w * 0.85f, h * 0.30f);
        drawBlob(c, 2, w * 0.55f, h * 0.80f);
    }

    private void drawBlob(Canvas c, int i, float cx, float cy) {
        Bitmap b = blobTex[i];
        if (b == null) return;
        float r = blobR[i];
        dstRect.set(Math.round(cx - r), Math.round(cy - r),
                Math.round(cx + r), Math.round(cy + r));
        c.drawBitmap(b, null, dstRect, paint);
    }
}
