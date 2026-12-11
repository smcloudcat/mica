package com.mica.browser.plugin;

import android.test.InstrumentationTestCase;
import android.webkit.WebView;
import com.mica.browser.devtools.DevTools;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Uses synthetic metadata only, never the user's tabs or credentials. */
@SuppressWarnings("deprecation")
public final class BridgeIsolationDeviceTest extends InstrumentationTestCase {
    public static final class Probe {
        private final CountDownLatch done;
        private final AtomicReference<String> failure;
        Probe(CountDownLatch done, AtomicReference<String> failure) {
            this.done = done;
            this.failure = failure;
        }
        @android.webkit.JavascriptInterface public void result(String result) {
            if (!"|".equals(result)) failure.set(result);
            done.countDown();
        }
    }

    public void testAllFrameBridgeCannotReadGlobalMetadata() throws Exception {
        AtomicReference<WebView> ref = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> failure = new AtomicReference<>();
        getInstrumentation().runOnMainSync(() -> {
            WebView web = new WebView(getInstrumentation().getTargetContext());
            ref.set(web);
            web.getSettings().setJavaScriptEnabled(true);
            DevTools.setCurrent(web);
            DevTools.setMeta(web, "https://private.invalid/?secret=fake-test", "Private test title");
            PluginBridge bridge = new PluginBridge(null);
            bridge.attach(web);
            web.addJavascriptInterface(bridge, "Mica");
            web.addJavascriptInterface(new Probe(done, failure), "Probe");
            web.setWebViewClient(new android.webkit.WebViewClient());
            web.loadDataWithBaseURL("https://parent.invalid/", "<iframe sandbox='allow-scripts' srcdoc=\"<script>Probe.result(Mica.url()+'|'+Mica.title())</script>\"></iframe>", "text/html", "UTF-8", null);
        });
        try {
            assertTrue("Cross-origin frame did not complete", done.await(8, TimeUnit.SECONDS));
            assertNull("Global metadata reached an untrusted frame", failure.get());
        } finally {
            getInstrumentation().runOnMainSync(() -> {
                DevTools.setCurrent(null);
                DevTools.setMeta("", "");
                if (ref.get() != null) ref.get().destroy();
            });
        }
    }
}
