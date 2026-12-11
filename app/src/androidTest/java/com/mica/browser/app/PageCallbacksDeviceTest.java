package com.mica.browser.app;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.widget.FrameLayout;

import com.mica.browser.web.PageCallbacks;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/** Real Android callback/view behavior; synthetic Activity never opens a picker or network. */
@SuppressWarnings("deprecation")
public final class PageCallbacksDeviceTest extends InstrumentationTestCase {
    private static final class PickerActivity extends Activity {
        final List<Integer> requests = new ArrayList<>();
        boolean unavailable;
        PickerActivity(Context context) { attachBaseContext(context); }
        @Override public void startActivityForResult(Intent intent, int requestCode) {
            requests.add(requestCode);
            if (unavailable) throw new ActivityNotFoundException("synthetic missing picker");
        }
    }

    private static final class Result implements ValueCallback<Uri[]> {
        int calls;
        Uri[] value;
        @Override public void onReceiveValue(Uri[] result) { calls++; value = result; }
    }

    private static WebChromeClient.FileChooserParams params() {
        return new WebChromeClient.FileChooserParams() {
            public Intent createIntent() { return new Intent(Intent.ACTION_GET_CONTENT).setType("*/*"); }
            public String[] getAcceptTypes() { return new String[]{"*/*"}; }
            public String getFilenameHint() { return null; }
            public int getMode() { return MODE_OPEN; }
            public CharSequence getTitle() { return "synthetic"; }
            public boolean isCaptureEnabled() { return false; }
        };
    }

    private PageCallbacks.Host host(FrameLayout root, boolean[] dead) {
        return (PageCallbacks.Host) Proxy.newProxyInstance(PageCallbacks.Host.class.getClassLoader(),
                new Class<?>[]{PageCallbacks.Host.class}, (proxy, method, args) -> {
                    if (dead[0]) throw new AssertionError("Host access after dispose: " + method.getName());
                    if (method.getName().equals("overlayHost")) return root;
                    return null;
                });
    }

    public void testChooserReplacementCannotConsumeOldPickerResult() throws Throwable {
        runTestOnUiThread(() -> {
            PickerActivity activity = new PickerActivity(getInstrumentation().getTargetContext());
            PageCallbacks page = new PageCallbacks(activity, host(null, new boolean[1]));
            Result first = new Result();
            Result second = new Result();
            page.onShowFileChooser(null, first, params());
            int oldCode = activity.requests.get(0);
            page.onShowFileChooser(null, second, params());
            int newCode = activity.requests.get(1);
            assertTrue(oldCode != newCode);
            assertEquals(1, first.calls);
            assertNull(first.value);
            page.onActivityResult(oldCode, Activity.RESULT_OK,
                    new Intent().setData(Uri.parse("content://synthetic/old")));
            assertEquals(0, second.calls);
            Uri expected = Uri.parse("content://synthetic/new");
            page.onActivityResult(newCode, Activity.RESULT_OK, new Intent().setData(expected));
            assertEquals(1, second.calls);
            assertEquals(expected, second.value[0]);
            page.onActivityResult(newCode, Activity.RESULT_CANCELED, null);
            page.dispose();
            assertEquals(1, first.calls);
            assertEquals(1, second.calls);
        });
    }

    public void testMissingPickerDisposeAndLateResultCompleteExactlyOnce() throws Throwable {
        runTestOnUiThread(() -> {
            PickerActivity activity = new PickerActivity(getInstrumentation().getTargetContext());
            boolean[] dead = {false};
            PageCallbacks page = new PageCallbacks(activity, host(null, dead));
            activity.unavailable = true;
            Result failed = new Result();
            page.onShowFileChooser(null, failed, params());
            assertEquals(1, failed.calls);
            assertNull(failed.value);
            page.onActivityResult(activity.requests.get(0), Activity.RESULT_OK, new Intent());
            assertEquals(1, failed.calls);
            activity.unavailable = false;
            Result pending = new Result();
            page.onShowFileChooser(null, pending, params());
            int code = activity.requests.get(1);
            page.dispose();
            dead[0] = true;
            page.dispose();
            page.onActivityResult(code, Activity.RESULT_OK,
                    new Intent().setData(Uri.parse("content://synthetic/late")));
            assertEquals(1, pending.calls);
            assertNull(pending.value);
            Result late = new Result();
            page.onShowFileChooser(null, late, params());
            assertEquals(1, late.calls);
            assertNull(late.value);
            page.onExternalScheme("https://synthetic.invalid");
            page.onDownload("https://synthetic.invalid/file", "", "", null, 0);
            assertNull(page.createWindowWebView(null));
        });
    }

    public void testFullscreenRejectHideDisposeDetachExactlyOnce() throws Throwable {
        runTestOnUiThread(() -> {
            Context context = getInstrumentation().getTargetContext();
            FrameLayout root = new FrameLayout(context);
            boolean[] dead = {false};
            PageCallbacks page = new PageCallbacks(new PickerActivity(getInstrumentation().getTargetContext()), host(root, dead));
            int[] hidden = {0, 0, 0, 0};
            page.onFullscreen(new View(context), () -> hidden[0]++);
            assertTrue(page.isFullscreen());
            assertEquals(1, root.getChildCount());
            page.onFullscreen(new View(context), () -> hidden[1]++);
            assertEquals(1, hidden[1]);
            page.hideFullscreen();
            page.hideFullscreen();
            assertEquals(1, hidden[0]);
            assertFalse(page.isFullscreen());
            page.onFullscreen(new View(context), () -> hidden[2]++);
            page.dispose();
            dead[0] = true;
            page.dispose();
            page.onHideFullscreen();
            assertEquals(1, hidden[2]);
            assertEquals(0, root.getChildCount());
            assertFalse(page.isFullscreen());
            page.onFullscreen(new View(context), () -> hidden[3]++);
            assertEquals(1, hidden[3]);
            assertEquals(0, root.getChildCount());
        });
    }
}
