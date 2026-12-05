package com.mica.browser.ui;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.PixelCopy;
import android.view.View;
import android.view.Window;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 磨砂取样器：把「内容视图」缩小绘制到小图并做模糊，供顶部/底部玻璃条取用。
 * 只取内容层（WebView），因此不会出现玻璃条自我叠加的反馈。
 *
 * <p>弹层背景改走 {@link PixelCopy}：直接从 GPU 合成后的画面拷贝一次，
 * 不再用软件画布重绘整棵视图（含 WebView），避免展开时主线程卡住。</p>
 */
public final class Backdrop {

    private static final String TAG = "Backdrop";
    private static final float SCALE = 0.11f;
    /**
     * PixelCopy 的目标缩放比。比最终的 {@link #SCALE} 大一点，
     * 让 GPU 那次粗缩放不至于丢太多细节，剩下的精确缩小放在后台线程做。
     */
    private static final float SHOT_SCALE = 0.22f;
    private static final int BLUR_RADIUS = 4;
    private static final int BLUR_PASSES = 2;
    private static final long THROTTLE_MS = 220;
    /** 滚动结束后多久补一次取样。 */
    private static final long SCROLL_IDLE_MS = 160;

    private static final List<View> views = new ArrayList<>();
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static final ExecutorService BLUR_POOL = Executors.newSingleThreadExecutor();

    private static View source;
    private static Bitmap bitmap;
    private static Bitmap scratch;
    private static boolean valid;
    private static boolean scrolling;
    private static long lastCapture;
    private static boolean pending;

    // ---- 弹层背景（PixelCopy 取样）----
    private static View sheetSource;
    private static Bitmap sheetBitmap;
    private static boolean sheetValid;
    private static Bitmap shotBuf;
    private static Bitmap fullBuf;
    private static boolean shotBusy;
    private static final Runnable releaseBusy = () -> shotBusy = false;

    private Backdrop() {}

    public static void attachSource(View v) {
        source = v;
    }

    public static void attachSheetSource(View v) {
        sheetSource = v;
    }

    public static Bitmap sheetBitmap() {
        return sheetBitmap;
    }

    public static boolean sheetValid() {
        return sheetValid && sheetBitmap != null && !sheetBitmap.isRecycled();
    }

    /** 弹层取样的坐标基准视图（窗口 decor）。 */
    public static View sheetSourceView() {
        return sheetSource;
    }

    /**
     * 异步抓一帧当前窗口，作为弹层磨砂背景。
     *
     * <p>必须在把弹层加进视图树之前调用：PixelCopy 取的是最近一帧已经提交的画面，
     * 这样拿到的就是没有弹层的干净背景。</p>
     */
    public static void capture(final Activity act) {
        if (act == null || shotBusy) return;
        final Window win = act.getWindow();
        if (win == null) return;
        final View decor = win.getDecorView();
        final int w = decor.getWidth(), h = decor.getHeight();
        if (w <= 0 || h <= 0) return;

        // 关键：直接把画面拷到缩略尺寸。
        // 真机 2944x1840 的全尺寸 ARGB 是 21MB，PixelCopy 每次要在主线程外
        // 读回这么大一块（还伴随显存同步），实测能吃掉上百毫秒；
        // 而磨砂底最后也只用到 1/9 左右的分辨率，没必要读全量。
        final int tw = Math.max(8, Math.round(w * SHOT_SCALE));
        final int th = Math.max(8, Math.round(h * SHOT_SCALE));
        sheetSource = decor;
        shotBusy = true;
        // 兜底：回调万一不来，别把后续取样全堵死
        handler.postDelayed(releaseBusy, 2000);

        final Bitmap small;
        try {
            small = obtainShotBuf(tw, th);
        } catch (Throwable t) {
            shotBusy = false;
            return;
        }
        try {
            PixelCopy.request(win, small, result -> {
                if (result == PixelCopy.SUCCESS) {
                    processShot(small, tw, th);
                    return;
                }
                // 个别机型不支持缩放目标尺寸，退回全尺寸再拷一次
                Log.w(TAG, "PixelCopy 缩图失败：" + result + "，退回全尺寸");
                fallbackFullSize(win, w, h);
            }, handler);
        } catch (Throwable t) {
            Log.w(TAG, "PixelCopy 不可用：" + t);
            shotBusy = false;
        }
    }

    private static Bitmap obtainShotBuf(int w, int h) {
        if (shotBuf == null || shotBuf.isRecycled()
                || shotBuf.getWidth() != w || shotBuf.getHeight() != h) {
            if (shotBuf != null && !shotBuf.isRecycled()) shotBuf.recycle();
            shotBuf = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        }
        return shotBuf;
    }

    private static void fallbackFullSize(Window win, int w, int h) {
        final Bitmap full;
        try {
            if (fullBuf == null || fullBuf.isRecycled()
                    || fullBuf.getWidth() != w || fullBuf.getHeight() != h) {
                if (fullBuf != null && !fullBuf.isRecycled()) fullBuf.recycle();
                fullBuf = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            }
            full = fullBuf;
        } catch (Throwable t) {
            shotBusy = false;
            return;
        }
        try {
            PixelCopy.request(win, full, result -> {
                if (result != PixelCopy.SUCCESS) {
                    shotBusy = false;
                    Log.w(TAG, "PixelCopy 全尺寸也失败：" + result);
                    return;
                }
                // 缩到目标尺寸后再模糊（缩图在后台线程做）
                processShot(full, w, h);
            }, handler);
        } catch (Throwable t) {
            shotBusy = false;
        }
    }

    /** 缩图 + 模糊放到后台线程，模糊完再回主线程发布。 */
    private static void processShot(final Bitmap buf, final int w, final int h) {
        BLUR_POOL.execute(() -> {
            Bitmap small = null;
            try {
                int tw = Math.max(8, Math.round(w * SCALE));
                int th = Math.max(8, Math.round(h * SCALE));
                Bitmap src = buf;
                if (buf.getWidth() != tw || buf.getHeight() != th) {
                    small = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
                    Canvas c = new Canvas(small);
                    c.drawBitmap(buf, null, new Rect(0, 0, tw, th),
                            new Paint(Paint.FILTER_BITMAP_FLAG));
                    src = small;
                }
                Bitmap blurred = Blur.boxBlur(src, BLUR_RADIUS, BLUR_PASSES);
                if (blurred != src) {
                    if (small != null && small != blurred) small.recycle();
                    small = null;
                } else if (small != null) {
                    small = null;
                }
                final Bitmap out = blurred;
                final boolean ok = hasContent(out);
                handler.post(() -> publishShot(out, ok));
            } catch (Throwable t) {
                if (small != null && !small.isRecycled()) small.recycle();
                handler.post(() -> shotBusy = false);
            }
        });
    }

    private static void publishShot(Bitmap out, boolean ok) {
        handler.removeCallbacks(releaseBusy);
        shotBusy = false;
        if (!ok) {
            // 取到黑屏/空白（个别机型 Secure Surface），保留上一张，别把面板刷黑
            if (!out.isRecycled()) out.recycle();
            return;
        }
        if (sheetBitmap != null && sheetBitmap != out && !sheetBitmap.isRecycled()) {
            sheetBitmap.recycle();
        }
        sheetBitmap = out;
        sheetValid = true;
        for (View v : new ArrayList<>(views)) v.invalidate();
    }

    public static void register(View v) {
        if (!views.contains(v)) views.add(v);
    }

    public static void unregister(View v) {
        views.remove(v);
    }

    public static Bitmap bitmap() {
        return bitmap;
    }

    public static View source() {
        return source;
    }

    public static boolean valid() {
        return valid && bitmap != null && !bitmap.isRecycled();
    }

    public static void requestRefresh() {
        if (pending) return;
        long dt = System.currentTimeMillis() - lastCapture;
        if (dt >= THROTTLE_MS) {
            refreshNow();
        } else {
            pending = true;
            handler.postDelayed(() -> {
                pending = false;
                refreshNow();
            }, THROTTLE_MS - dt);
        }
    }

    /**
     * 网页滚动期间不再取样。
     *
     * <p>把 WebView 软绘制到小图是很重的操作，每帧做会让滚动掉帧，
     * 偶尔还会画到空白帧导致玻璃条忽明忽暗。滚动时沿用上一张模糊图即可，
     * 停下后再补一次取样。</p>
     */
    public static void onScroll() {
        scrolling = true;
        handler.removeCallbacks(idleRefresh);
        handler.postDelayed(idleRefresh, SCROLL_IDLE_MS);
    }

    private static final Runnable idleRefresh = () -> {
        scrolling = false;
        refreshNow();
    };

    public static boolean scrolling() {
        return scrolling;
    }

    public static void refreshNow() {
        if (scrolling) return;
        if (source == null || source.getWidth() <= 0 || source.getHeight() <= 0) return;
        lastCapture = System.currentTimeMillis();
        int w = Math.max(8, Math.round(source.getWidth() * SCALE));
        int h = Math.max(8, Math.round(source.getHeight() * SCALE));
        try {
            if (scratch == null || scratch.getWidth() != w || scratch.getHeight() != h || scratch.isRecycled()) {
                if (scratch != null && !scratch.isRecycled()) scratch.recycle();
                scratch = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            }
            Blur.drawScaled(source, scratch);
            Bitmap blurred = Blur.boxBlur(scratch, BLUR_RADIUS, BLUR_PASSES);
            // 取到空白帧时保留上一张，避免玻璃条亮度跳变
            if (!hasContent(blurred)) {
                if (blurred != scratch) blurred.recycle();
                return;
            }
            if (bitmap != null && bitmap != blurred && !bitmap.isRecycled()) bitmap.recycle();
            bitmap = blurred;
            valid = true;
        } catch (Throwable t) {
            valid = bitmap != null && !bitmap.isRecycled();
        }
        for (View v : new ArrayList<>(views)) v.invalidate();
    }

    private static boolean hasContent(Bitmap b) {
        int w = b.getWidth(), h = b.getHeight();
        int stepX = Math.max(1, w / 12), stepY = Math.max(1, h / 12);
        int opaque = 0, total = 0;
        for (int y = 0; y < h; y += stepY) {
            for (int x = 0; x < w; x += stepX) {
                int c = b.getPixel(x, y);
                total++;
                if ((c >>> 24) > 12) opaque++;
            }
        }
        return total > 0 && opaque * 100 / total > 40;
    }

    /** 画到给定画布上（供弹层整体取背景）。 */
    public static void drawInto(Canvas c, View target) {
        if (!valid()) return;
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        int[] loc = new int[2];
        int[] sloc = new int[2];
        target.getLocationInWindow(loc);
        source.getLocationInWindow(sloc);
        float sx = bitmap.getWidth() / (float) source.getWidth();
        float sy = bitmap.getHeight() / (float) source.getHeight();
        Rect src = new Rect(
                (int) ((loc[0] - sloc[0]) * sx), (int) ((loc[1] - sloc[1]) * sy),
                (int) ((loc[0] - sloc[0] + target.getWidth()) * sx),
                (int) ((loc[1] - sloc[1] + target.getHeight()) * sy));
        Rect dst = new Rect(0, 0, target.getWidth(), target.getHeight());
        c.drawBitmap(bitmap, src, dst, p);
    }
}
