package cn.czzu.mica;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.print.PrintAttributes;
import android.print.PrintManager;
import android.webkit.WebView;
import java.io.OutputStream;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/** A local bitmap of the selected document; no page-facing URI or filesystem access. */
final class PageSave {
    static final int CODE=6106;
    private final Activity activity;
    private final Executor worker;
    private Bitmap pending;
    private BooleanSupplier current;
    private BiConsumer<Boolean,String> response;
    private boolean writing;
    private long started;
    PageSave(Activity host, Executor worker) { activity=host; this.worker=worker; }
    static boolean fits(int width,int height,long available) {
        return width>0 && width<=8192 && height>0 && height<=30000 && (long)width*height<=12000000 && (long)width*height*4+16777216L<=available;
    }
    boolean busy() { return pending!=null || writing; }
    @SuppressWarnings("deprecation") void start(WebView web,String format,BooleanSupplier valid,BiConsumer<Boolean,String> done) {
        if (busy() || !valid.getAsBoolean()) throw new IllegalStateException("页面已变化，或上次保存尚未完成");
        if ("pdf".equals(format)) {
            PrintManager printer=activity.getSystemService(PrintManager.class);
            if (printer==null || printer.print("Mica 网页",web.createPrintDocumentAdapter("Mica 网页"),new PrintAttributes.Builder().build())==null)
                throw new IllegalStateException("系统未提供打印服务");
            done.accept(true,null); return;
        }
        boolean viewport="png-viewport".equals(format);
        if (!viewport && !"png".equals(format)) throw new IllegalArgumentException("不支持的保存格式");
        int width=web.getWidth(),height=viewport?web.getHeight():(int)Math.ceil(web.getContentHeight()*(double)web.getScale());
        Runtime rt=Runtime.getRuntime();
        if (!fits(width,height,rt.maxMemory()-rt.totalMemory()+rt.freeMemory())) throw new IllegalStateException("页面过长、尚未就绪或内存不足，请使用打印 / PDF");
        try {
            pending=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(pending); canvas.drawColor(android.graphics.Color.WHITE);
            canvas.translate(web.getScrollX(),web.getScrollY()); web.draw(canvas);
            current=valid; response=done; started=android.os.SystemClock.elapsedRealtime();
            Intent picker=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("image/png").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_TITLE,"Mica-"+System.currentTimeMillis()+".png").putExtra(Intent.EXTRA_LOCAL_ONLY,true);
            activity.startActivityForResult(picker,CODE);
        } catch (OutOfMemoryError|RuntimeException e) { cancel(); throw new IllegalStateException("无法生成长截图或打开文件选择器"); }
    }
    void cancel() { if (pending!=null) pending.recycle(); pending=null; current=null; response=null; }
    void complete(int result, Intent data) {
        if (pending==null) return;
        BiConsumer<Boolean,String> done=response;
        Uri target=data==null?null:data.getData();
        if (result!=Activity.RESULT_OK || target==null) { cancel(); done.accept(false,null); return; }
        if (!current.getAsBoolean() || android.os.SystemClock.elapsedRealtime()-started>270000L || !"content".equals(target.getScheme()) || target.getUserInfo()!=null || target.getAuthority()==null || (activity.getPackageName()+".files").equals(target.getAuthority())) {
            cancel(); done.accept(false,"网页已变化、操作已超时或目标无效"); return;
        }
        Bitmap image=pending; pending=null; current=null; response=null; writing=true;
        worker.execute(()->{
            boolean ok=false;
            try (OutputStream out=activity.getContentResolver().openOutputStream(target,"w")) {
                if (out!=null && image.compress(Bitmap.CompressFormat.PNG,100,out)) { out.flush(); ok=true; }
            } catch (Exception|OutOfMemoryError e) { ok=false; }
            finally { image.recycle(); }
            final boolean saved=ok;
            activity.runOnUiThread(()->{writing=false;if(!activity.isDestroyed()) done.accept(saved,saved?null:"截图写入失败，请检查存储空间");});
        });
    }
}
