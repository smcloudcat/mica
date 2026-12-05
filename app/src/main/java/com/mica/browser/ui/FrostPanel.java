package com.mica.browser.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.widget.FrameLayout;

/**
 * 自带磨砂背景的容器：背景单独交给一个铺满的子 View 绘制，
 * 因此高度可以正常 wrap_content（不会像独立 FrostView 那样被撑满）。
 *
 * <p>性能要点（这块直接决定弹层展开和内部滚动的流畅度）：</p>
 * <ul>
 *   <li>背景画在独立子 View 里 —— 面板内 ScrollView 滚动时只有内容层重绘，
 *       背景的 RenderNode 完全复用，不再每帧重画一遍模糊底。</li>
 *   <li>不用 {@code clipToOutline}：那会给整块面板套一层离屏图层，
 *       1360x992 每帧一次 saveLayer，实测 8~10ms。圆角改成 shader + Path 填充，
 *       抗锯齿由 Skia 处理，不需要离屏。</li>
 *   <li>渐变 / BitmapShader / Path / 坐标数组全部缓存复用，滚动路径零分配，
 *       也不要在每帧重建 Path（会让 GPU 侧的 tessellation 缓存失效）。</li>
 * </ul>
 */
public class FrostPanel extends FrameLayout {

    private static final long FADE_MS = 140;

    private final BackdropPainter painter;

    public FrostPanel(Context c) {
        super(c);
        setWillNotDraw(false);
        painter = new BackdropPainter(this);
    }

    public FrostPanel tint(int top, int bottom) {
        painter.setTint(top, bottom);
        return this;
    }

    /** 描边色（代替原来的 elevation 阴影，几乎零成本）。 */
    public FrostPanel edge(int color) {
        painter.edgeColor = color;
        invalidate();
        return this;
    }

    /** 四个角半径（像素）：左上、右上、右下、左下。 */
    public FrostPanel corners(float tl, float tr, float br, float bl) {
        painter.setCorners(tl, tr, br, bl);
        return this;
    }

    /** 背景每次取样更新 / 淡入推进时调用。 */
    void invalidateBackdrop() {
        invalidate();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        painter.draw(canvas, getWidth(), getHeight());
        super.dispatchDraw(canvas);
    }

    @Override
    protected void onDetachedFromWindow() {
        Backdrop.unregister(this);
        super.onDetachedFromWindow();
    }

    /** 背景绘制逻辑（着色器、Path、坐标全部缓存在这里）。 */
    static final class BackdropPainter {

        private final FrostPanel host;

        private final Paint shotPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private int tintTop = 0xD8FFFFFF;
        private int tintBottom = 0xF0F7F9FF;
        private int baseColor = 0xF6F8FC;
        int edgeColor = 0x14000000;

        private LinearGradient gradient;
        private int gradW, gradH, gradTop, gradBottom;

        private final float[] radii = new float[8];
        private boolean rounded;
        private final Path rrPath = new Path();
        private final Path edgePath = new Path();
        private int pathW, pathH;

        private BitmapShader shotShader;
        private final Matrix shotMatrix = new Matrix();
        private Bitmap shotFor;
        private int shotW, shotH;

        private final int[] loc = new int[2];
        private final int[] sloc = new int[2];
        private final Rect src = new Rect();
        private final RectF box = new RectF();

        private float fade = 0f;
        private Bitmap lastShot;
        private long fadeStart;

        BackdropPainter(FrostPanel host) {
            this.host = host;
        }

        void setTint(int top, int bottom) {
            this.tintTop = top;
            this.tintBottom = bottom;
            this.baseColor = 0xFF000000 | (bottom & 0xFFFFFF);
            this.gradient = null;
            host.invalidateBackdrop();
        }

        void setCorners(float tl, float tr, float br, float bl) {
            radii[0] = radii[1] = tl;
            radii[2] = radii[3] = tr;
            radii[4] = radii[5] = br;
            radii[6] = radii[7] = bl;
            rounded = tl > 0 || tr > 0 || br > 0 || bl > 0;
            gradient = null;
            shotShader = null;
            pathW = pathH = 0;
            host.invalidateBackdrop();
        }

        private void ensurePath(int w, int h) {
            if (pathW == w && pathH == h) return;
            pathW = w;
            pathH = h;
            box.set(0, 0, w, h);
            rrPath.reset();
            rrPath.addRoundRect(box, radii, Path.Direction.CW);
            // 描边用单独一份，避免每帧 reset 主 Path 打掉 GPU 的 tessellation 缓存
            float i = Math.max(1f, Ui.dp(host.getContext(), 0.7f)) / 2f;
            box.set(i, i, w - i, h - i);
            edgePath.reset();
            edgePath.addRoundRect(box, radii, Path.Direction.CW);
        }

        void draw(Canvas canvas, int w, int h) {
            if (w <= 0 || h <= 0) return;
            if (rounded) ensurePath(w, h);

            Bitmap bmp = Backdrop.sheetBitmap();
            boolean has = bmp != null && !bmp.isRecycled() && Backdrop.sheetValid();
            if (has) {
                if (bmp != lastShot) {
                    lastShot = bmp;
                    fade = 0f;
                    fadeStart = System.currentTimeMillis();
                }
                if (fade < 1f) {
                    long el = System.currentTimeMillis() - fadeStart;
                    fade = Math.min(1f, el / (float) FADE_MS);
                    if (fade < 1f) host.invalidateBackdrop();
                }
            } else {
                fade = 0f;
            }

            if (has && fade > 0.01f) {
                drawShot(canvas, bmp, w, h);
            }

            // tint 渐变（着色器缓存）
            if (gradient == null || gradW != w || gradH != h
                    || gradTop != tintTop || gradBottom != tintBottom) {
                gradient = new LinearGradient(0, 0, 0, h, tintTop, tintBottom, Shader.TileMode.CLAMP);
                gradW = w;
                gradH = h;
                gradTop = tintTop;
                gradBottom = tintBottom;
            }
            tintPaint.setShader(gradient);
            if (rounded) {
                canvas.drawPath(rrPath, tintPaint);
            } else {
                canvas.drawRect(0, 0, w, h, tintPaint);
            }
            tintPaint.setShader(null);

            // 取样未就绪时用实色底补上，保证面板不透出清晰内容
            if (fade < 0.99f) {
                basePaint.setColor(baseColor);
                basePaint.setAlpha(Math.round(0xE8 * (1f - fade)));
                if (rounded) {
                    canvas.drawPath(rrPath, basePaint);
                } else {
                    canvas.drawRect(0, 0, w, h, basePaint);
                }
            }

            // 极淡描边勾出边界（代替阴影）
            if (rounded && edgeColor != 0) {
                edgePaint.setStyle(Paint.Style.STROKE);
                edgePaint.setStrokeWidth(Math.max(1f, Ui.dp(host.getContext(), 0.7f)));
                edgePaint.setColor(edgeColor);
                canvas.drawPath(edgePath, edgePaint);
            }
        }

        /** 用 BitmapShader 把模糊底铺成圆角矩形（有抗锯齿，且不需要离屏图层）。 */
        private void drawShot(Canvas canvas, Bitmap bmp, int w, int h) {
            View srcView = Backdrop.sheetSourceView();
            if (srcView == null || srcView.getWidth() <= 0 || srcView.getHeight() <= 0) return;

            host.getLocationInWindow(loc);
            srcView.getLocationInWindow(sloc);
            float sx = bmp.getWidth() / (float) srcView.getWidth();
            float sy = bmp.getHeight() / (float) srcView.getHeight();
            src.set(
                    Math.round((loc[0] - sloc[0]) * sx),
                    Math.round((loc[1] - sloc[1]) * sy),
                    Math.round((loc[0] - sloc[0] + w) * sx),
                    Math.round((loc[1] - sloc[1] + h) * sy));
            src.left = Math.max(0, src.left);
            src.top = Math.max(0, src.top);
            src.right = Math.min(bmp.getWidth(), src.right);
            src.bottom = Math.min(bmp.getHeight(), src.bottom);
            if (src.width() <= 0 || src.height() <= 0) return;

            if (shotShader == null || shotFor != bmp || shotW != w || shotH != h) {
                shotShader = new BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                shotFor = bmp;
                shotW = w;
                shotH = h;
            }
            // 把 bmp 的 src 区域映射到 0,0,w,h
            float kx = w / (float) src.width();
            float ky = h / (float) src.height();
            shotMatrix.setScale(kx, ky);
            shotMatrix.postTranslate(-src.left * kx, -src.top * ky);
            shotShader.setLocalMatrix(shotMatrix);

            shotPaint.setShader(shotShader);
            shotPaint.setAlpha(Math.round(255 * fade));
            if (rounded) {
                canvas.drawPath(rrPath, shotPaint);
            } else {
                canvas.drawRect(0, 0, w, h, shotPaint);
            }
            shotPaint.setShader(null);
        }
    }
}
