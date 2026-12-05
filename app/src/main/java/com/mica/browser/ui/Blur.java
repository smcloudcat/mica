package com.mica.browser.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;

/** 模糊算法：多次盒式模糊逼近高斯。 */
public final class Blur {

    private Blur() {}

    public static Bitmap boxBlur(Bitmap src, int radius, int passes) {
        if (radius < 1) return src;
        int w = src.getWidth(), h = src.getHeight();
        int[] pix = new int[w * h];
        src.getPixels(pix, 0, w, 0, 0, w, h);
        int[] tmp = new int[w * h];
        for (int i = 0; i < passes; i++) {
            blurHorizontal(pix, tmp, w, h, radius);
            blurVertical(tmp, pix, w, h, radius);
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(pix, 0, w, 0, 0, w, h);
        return out;
    }

    private static void blurHorizontal(int[] in, int[] out, int w, int h, int r) {
        int div = r * 2 + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int a = 0, rr = 0, gg = 0, bb = 0;
            for (int i = -r; i <= r; i++) {
                int x = clamp(i, 0, w - 1);
                int c = in[row + x];
                a += (c >>> 24); rr += (c >> 16) & 0xFF; gg += (c >> 8) & 0xFF; bb += c & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                out[row + x] = ((a / div) << 24) | ((rr / div) << 16) | ((gg / div) << 8) | (bb / div);
                int addX = clamp(x + r + 1, 0, w - 1);
                int subX = clamp(x - r, 0, w - 1);
                int add = in[row + addX], sub = in[row + subX];
                a += (add >>> 24) - (sub >>> 24);
                rr += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                gg += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                bb += (add & 0xFF) - (sub & 0xFF);
            }
        }
    }

    private static void blurVertical(int[] in, int[] out, int w, int h, int r) {
        int div = r * 2 + 1;
        for (int x = 0; x < w; x++) {
            int a = 0, rr = 0, gg = 0, bb = 0;
            for (int i = -r; i <= r; i++) {
                int y = clamp(i, 0, h - 1);
                int c = in[y * w + x];
                a += (c >>> 24); rr += (c >> 16) & 0xFF; gg += (c >> 8) & 0xFF; bb += c & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                out[y * w + x] = ((a / div) << 24) | ((rr / div) << 16) | ((gg / div) << 8) | (bb / div);
                int addY = clamp(y + r + 1, 0, h - 1);
                int subY = clamp(y - r, 0, h - 1);
                int add = in[addY * w + x], sub = in[subY * w + x];
                a += (add >>> 24) - (sub >>> 24);
                rr += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                gg += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                bb += (add & 0xFF) - (sub & 0xFF);
            }
        }
    }

    private static int clamp(int v, int min, int max) {
        return v < min ? min : (v > max ? max : v);
    }

    /** 直接把视图缩略绘制到小图上，用于磨砂取样。 */
    public static void drawScaled(android.view.View src, Bitmap dst) {
        Canvas c = new Canvas(dst);
        c.drawColor(0x00000000);
        float sx = dst.getWidth() / (float) Math.max(1, src.getWidth());
        float sy = dst.getHeight() / (float) Math.max(1, src.getHeight());
        c.scale(sx, sy);
        src.draw(c);
    }

    public static Bitmap scaleDown(Bitmap src, int w, int h) {
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        c.drawBitmap(src, null, new android.graphics.Rect(0, 0, w, h), p);
        return out;
    }
}
