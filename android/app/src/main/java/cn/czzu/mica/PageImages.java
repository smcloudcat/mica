package cn.czzu.mica;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Set;

/** Only freshly encoded pixels cross into chrome. Never expose source URIs, EXIF or paths. */
final class PageImages {
    private static final Set<String> TYPES = Set.of("image/jpeg","image/png","image/webp","image/heif","image/heic","image/avif");
    private PageImages() {}

    static boolean allowed(String type, boolean animated, int width, int height) {
        return !animated && type != null && TYPES.contains(type) && width > 0 && height > 0
            && width <= 16384 && height <= 16384 && (long)width * height <= 64000000;
    }
    static int fit(int side, int longest, int limit) {
        return longest <= limit ? side : Math.max(1,Math.round((float)side * limit / longest));
    }
    private static Bitmap scaled(Bitmap bitmap, int max, boolean opaque) {
        int width = bitmap.getWidth(), height = bitmap.getHeight(), longest = Math.max(width,height);
        Bitmap image = Bitmap.createBitmap(fit(width,longest,max),fit(height,longest,max),Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(image);
        if (opaque) canvas.drawColor(Color.WHITE);
        canvas.drawBitmap(bitmap,null,new Rect(0,0,image.getWidth(),image.getHeight()),new Paint(Paint.FILTER_BITMAP_FLAG));
        return image;
    }
    private static String encode(Bitmap image, boolean jpeg, int quality, int limit) {
        String prefix = jpeg ? "data:image/jpeg;base64," : "data:image/png;base64,";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!image.compress(jpeg ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG,quality,out)
                || out.size() == 0 || out.size() > (limit - prefix.length()) / 4 * 3) return null;
        return prefix + Base64.encodeToString(out.toByteArray(),Base64.NO_WRAP);
    }
    static String icon(Bitmap source) {
        if (source == null || source.isRecycled() || source.getWidth() > 512 || source.getHeight() > 512) return null;
        try {
            // WebView owns the input, including when already smaller than the target size.
            Bitmap copy = scaled(source,40,false);
            try { return encode(copy,false,100,12000); }
            finally { copy.recycle(); }
        } catch (RuntimeException invalid) { return null; }
    }
    /** Worker thread only. Decode once, with sampling, auto-orientation and partial-image rejection. */
    static String wallpaper(InputStream input) throws IOException {
        byte[] bytes = SafeHttp.limited(input,12 * 1024 * 1024);
        ImageDecoder.Source source = ImageDecoder.createSource(ByteBuffer.wrap(bytes));
        Bitmap bitmap = ImageDecoder.decodeBitmap(source,(decoder,info,ignored) -> {
            int width = info.getSize().getWidth(), height = info.getSize().getHeight(), longest = Math.max(width,height);
            if (!allowed(info.getMimeType(),info.isAnimated(),width,height)) throw new IllegalArgumentException();
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
            decoder.setTargetSize(fit(width,longest,1600),fit(height,longest,1600));
        });
        try {
            for (int edge : new int[]{1600,1200,896,640}) {
                Bitmap image = scaled(bitmap,edge,true);
                try {
                    String output = encode(image,true,edge == 1600 ? 84 : 76,700000);
                    if (output != null) return output;
                } finally { image.recycle(); }
            }
            throw new IOException();
        } finally { bitmap.recycle(); }
    }
}
