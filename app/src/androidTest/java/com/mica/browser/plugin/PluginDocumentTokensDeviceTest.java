package com.mica.browser.plugin;

import android.test.InstrumentationTestCase;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** In-memory HTML only: no network, installed plugins, user preferences or credentials. */
@SuppressWarnings("deprecation")
public final class PluginDocumentTokensDeviceTest extends InstrumentationTestCase {
    public void testWebViewNavigationRotatesTokensButFinishKeepsCurrentToken() throws Exception {
        AtomicReference<WebView> web = new AtomicReference<>();
        AtomicReference<PluginBridge> bridge = new AtomicReference<>();
        AtomicReference<String> startedToken = new AtomicReference<>();
        AtomicReference<String> finishedToken = new AtomicReference<>();
        AtomicReference<CountDownLatch> finished = new AtomicReference<>(new CountDownLatch(1));
        getInstrumentation().runOnMainSync(() -> {
            WebView view = new WebView(getInstrumentation().getTargetContext());
            web.set(view);
            PluginBridge value = new PluginBridge(null);
            bridge.set(value);
            value.attach(view);
            view.setWebViewClient(new WebViewClient() {
                @Override public void onPageStarted(WebView w, String url, android.graphics.Bitmap icon) {
                    // Same boundary used by BrowserFactory, without its data/UI services.
                    PluginBridge.navigated(w, url);
                    startedToken.set(value.tokenFor("synthetic"));
                }
                @Override public void onPageFinished(WebView w, String url) {
                    finishedToken.set(value.tokenFor("synthetic"));
                    finished.get().countDown();
                }
            });
            view.loadDataWithBaseURL("https://one.invalid/", "<html>one</html>",
                    "text/html", "UTF-8", null);
        });
        try {
            assertTrue("First local document did not finish", finished.get().await(8, TimeUnit.SECONDS));
            String old = finishedToken.get();
            assertNotNull(old);
            assertFalse(old.isEmpty());
            assertEquals(startedToken.get(), old);
            finished.set(new CountDownLatch(1));
            getInstrumentation().runOnMainSync(() -> web.get().loadDataWithBaseURL(
                    "https://two.invalid/", "<html>two</html>", "text/html", "UTF-8", null));
            assertTrue("Second local document did not finish", finished.get().await(8, TimeUnit.SECONDS));
            assertFalse(old.equals(finishedToken.get()));
            assertEquals(startedToken.get(), finishedToken.get());
            // A stale token exits before any permission lookup or preferences access (activity is null).
            bridge.get().storeFor(old, "synthetic-key", "must-not-write");
            assertEquals("", bridge.get().loadFor(old, "synthetic-key"));
            getInstrumentation().runOnMainSync(() -> {
                assertEquals(-1L, bridge.get().document("https://one.invalid/"));
                PluginBridge.revoke(web.get());
                assertEquals("", bridge.get().tokenFor("synthetic"));
            });
        } finally {
            getInstrumentation().runOnMainSync(() -> {
                PluginBridge.revoke(web.get());
                web.get().destroy();
            });
        }
    }
}
