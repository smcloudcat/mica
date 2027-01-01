package cn.czzu.mica;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Main-thread request ownership; untrusted provider validation stays off the UI thread. */
final class WebFileChooser {
    private static final int FIRST_CODE = 6200, LAST_CODE = 32000;
    private static final java.util.concurrent.atomic.AtomicInteger sequence = new java.util.concurrent.atomic.AtomicInteger(FIRST_CODE);
    private final Activity owner;
    private final Consumer<String> notify;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Request pending;
    private boolean foreground, closed;
    private static final class Request {
        final int code;
        final Object document;
        final long started = SystemClock.elapsedRealtime();
        final ValueCallback<Uri[]> callback;
        final BooleanSupplier current;
        final List<String> types;
        final boolean multiple;
        final CancellationSignal cancellation = new CancellationSignal();
        boolean launching = true, received, resultReady;
        Uri[] result;
        Request(int code, Object document, ValueCallback<Uri[]> callback, BooleanSupplier current, List<String> types, boolean multiple) {
            this.code = code; this.document = document; this.callback = callback; this.current = current; this.types = types; this.multiple = multiple;
        }
    }
    WebFileChooser(Activity owner, Consumer<String> notify, int savedCode) {
        this.owner = owner; this.notify = notify;
        sequence.accumulateAndGet(savedCode, Math::max);
    }
    int nextCode() { return sequence.get(); }
    static boolean handles(int code) { return code >= FIRST_CODE && code <= LAST_CODE; }
    boolean busy() { return pending != null; }
    void start(Object document, ValueCallback<Uri[]> callback, WebChromeClient.FileChooserParams params, BooleanSupplier current) {
        if (pending != null || !foreground || closed || !current.getAsBoolean()) { callback.onReceiveValue(null); return; }
        Request request = null;
        try {
            int mode = params.getMode();
            if (mode != WebChromeClient.FileChooserParams.MODE_OPEN && mode != WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE)
                throw new IllegalArgumentException("暂不支持网页目录上传或保存请求");
            List<String> types = WebUploadPolicy.types(params.getAcceptTypes(), extension -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension));
            int code = sequence.getAndIncrement();
            if (!handles(code)) throw new IllegalStateException("本次会话文件选择次数已达上限，请重新打开浏览器");
            request = new Request(code, document, callback, current, types, mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE);
            pending = request;
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(types.size() == 1 ? types.get(0) : "*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, request.multiple);
            if (types.size() > 1) intent.putExtra(Intent.EXTRA_MIME_TYPES, types.toArray(new String[0]));
            owner.startActivityForResult(intent, code);
            final Request launched = request;
            main.postDelayed(() -> finish(launched, null), launched, WebUploadPolicy.LIFETIME_MS);
        } catch (RuntimeException unavailable) {
            if (request != null) finish(request, null); else callback.onReceiveValue(null);
            notify.accept("无法选择此类型的文件，请检查系统文件选择器");
        }
    }
    boolean pause() {
        foreground = false;
        if (pending == null) return false;
        if (pending.launching) { pending.launching = false; return true; }
        cancel(); return false;
    }
    void resume() { foreground = true; if (pending != null && pending.resultReady) deliver(pending); }
    void cancelDocument(Object document) { if (pending != null && pending.document == document) cancel(); }
    void cancel() { if (pending != null) finish(pending, null); }
    void close() { closed = true; cancel(); worker.shutdownNow(); main.removeCallbacksAndMessages(null); }
    void complete(int code, int result, Intent data) {
        Request request = pending;
        if (request == null || request.code != code || request.received || closed) return;
        request.received = true;
        request.launching = false;
        if (result != Activity.RESULT_OK || data == null) { finish(request, null); return; }
        if (!valid(request)) { finish(request, null); return; }
        List<String> raw = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            if (clip.getItemCount() > WebUploadPolicy.MAX_FILES) { reject(request); return; }
            for (int i = 0; i < clip.getItemCount(); i++) raw.add(clip.getItemAt(i).getUri() == null ? null : clip.getItemAt(i).getUri().toString());
        } else if (data.getData() != null) raw.add(data.getData().toString());
        final List<String> selected;
        try { selected = WebUploadPolicy.selection(raw, request.multiple, owner.getPackageName() + ".files"); }
        catch (IllegalArgumentException unsafe) { reject(request); return; }
        worker.execute(() -> {
            Uri[] uris = new Uri[selected.size()];
            boolean accepted = true;
            try {
                for (int i = 0; i < selected.size(); i++) {
                    request.cancellation.throwIfCanceled();
                    Uri uri = Uri.parse(selected.get(i));
                    ProviderInfo provider = owner.getPackageManager().resolveContentProvider(uri.getAuthority(), 0);
                    if (provider == null || provider.applicationInfo == null || provider.applicationInfo.uid == android.os.Process.myUid()
                            || owner.checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED)
                        throw new SecurityException();
                    String type = owner.getContentResolver().getType(uri);
                    if (type == null || "application/octet-stream".equals(type)) {
                        try (Cursor cursor = owner.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null, request.cancellation)) {
                            if (cursor != null && cursor.moveToFirst()) {
                                String name = cursor.getString(0);
                                int dot = name == null ? -1 : name.lastIndexOf('.');
                                if (dot >= 0) type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot+1).toLowerCase(java.util.Locale.ROOT));
                            }
                        }
                    }
                    if (!WebUploadPolicy.accepts(request.types, type == null && request.types.equals(List.of("*/*")) ? "application/octet-stream" : type)) throw new SecurityException();
                    try (AssetFileDescriptor descriptor = owner.getContentResolver().openAssetFileDescriptor(uri, "r", request.cancellation)) {
                        if (descriptor == null) throw new SecurityException();
                    }
                    uris[i] = uri;
                }
            } catch (Exception failed) { accepted = false; }
            final boolean ok = accepted;
            main.post(() -> {
                if (pending != request || closed) return;
                if (!ok) { reject(request); return; }
                request.result = uris; request.resultReady = true;
                if (foreground) deliver(request);
            });
        });
        main.postDelayed(() -> { if (pending == request && !request.resultReady) reject(request); }, request, 30000);
    }
    private boolean valid(Request request) { return !closed && request.current.getAsBoolean() && WebUploadPolicy.current(request.started, SystemClock.elapsedRealtime()); }
    private void deliver(Request request) { finish(request, foreground && valid(request) ? request.result : null); }
    private void reject(Request request) { finish(request, null); if (!closed) notify.accept("所选文件不可读取、类型不符或数量超限，请重新选择"); }
    private void finish(Request request, Uri[] value) {
        if (pending != request) return;
        pending = null;
        main.removeCallbacksAndMessages(request);
        request.cancellation.cancel();
        request.result = null;
        request.callback.onReceiveValue(value);
    }
}
