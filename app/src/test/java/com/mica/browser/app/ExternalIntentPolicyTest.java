package com.mica.browser.app;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.Assert.*;

public class ExternalIntentPolicyTest {
    @Test public void externalDispatchRequiresMainFrameAndGesture() {
        for (String url : new String[]{"tel:123", "mailto:a@example.com", "weixin://x",
                "intent://x#Intent;scheme=market;end"}) {
            assertTrue(ExternalIntentPolicy.mayDispatch(url, true, true));
            assertFalse(ExternalIntentPolicy.mayDispatch(url, false, true));
            assertFalse(ExternalIntentPolicy.mayDispatch(url, true, false));
            assertFalse(ExternalIntentPolicy.mayDispatch(url, false, false));
        }
    }

    @Test public void allowlistIsExactAndCaseInsensitive() {
        assertTrue(ExternalIntentPolicy.isAllowedExternalData("TEL:123"));
        assertTrue(ExternalIntentPolicy.isAllowedExternalData("alipays://platformapi/startapp"));
        for (String url : new String[]{null, "", "tel", "telescam:123", "alipayevil://x",
                "javascript:alert(1)", "file:///secret", "content://provider/x", "data:text/html,x",
                "android-app://x", "mica://x", "unknown://x", " tel:123", "tel:123\n"}) {
            assertFalse(String.valueOf(url), ExternalIntentPolicy.mayDispatch(url, true, true));
            assertFalse(String.valueOf(url), ExternalIntentPolicy.isAllowedExternalData(url));
        }
    }

    @Test public void webNavigationDoesNotRequireGestureOrMainFrame() {
        for (String url : new String[]{"http://example.com", "https://example.com/p", "HTTPS://example.com"}) {
            assertTrue(ExternalIntentPolicy.isWebUrl(url));
            assertFalse(ExternalIntentPolicy.mayDispatch(url, true, true));
        }
    }

    @Test public void fallbackOnlyAcceptsAbsoluteWebUrlsWithoutCredentials() {
        assertEquals("https://example.com/p?q=a", ExternalIntentPolicy.safeFallback("https://example.com/p?q=a"));
        assertEquals("HTTP://example.com/", ExternalIntentPolicy.safeFallback("HTTP://example.com/"));
        for (String url : new String[]{null, "", "//example.com", "https:///missing-host", "https://",
                "https://user:pass@example.com", "https://example.com\\@evil.com", "https://example.com\n",
                "javascript:alert(1)", "file:///x", "content://x", "intent://x", "market://x", "https://x/a b"}) {
            assertNull(String.valueOf(url), ExternalIntentPolicy.safeFallback(url));
        }
    }

    @Test public void parsedIntentIsNeverLaunchedOrCopied() throws Exception {
        String router = source("app/IntentRouter.java");
        assertTrue(router.contains("new Intent(Intent.ACTION_VIEW, data)"));
        assertTrue(router.contains("safe.addCategory(Intent.CATEGORY_BROWSABLE)"));
        assertTrue(router.contains("activity.startActivity(safe)"));
        assertFalse(router.contains("startActivity(parsed)"));
        assertFalse(router.contains("new Intent(parsed)"));
        assertFalse(router.contains("safe.setComponent("));
        assertFalse(router.contains("safe.setSelector("));
        assertFalse(router.contains("safe.setAction("));
        assertFalse(router.contains("safe.putExtras("));
        assertFalse(router.contains("safe.setFlags("));
        assertTrue(router.contains("ExternalIntentPolicy.isAllowedExternalData(data.toString())"));
        assertTrue(router.contains("ExternalIntentPolicy.safeFallback("));
    }

    @Test public void webViewSuppliesVerifiedProvenanceAndLegacyFailsClosed() throws Exception {
        String factory = source("web/BrowserFactory.java");
        assertTrue(factory.contains("request.isForMainFrame(), request.hasGesture()"));
        assertTrue(factory.contains("handleUrl(url, tab, host, false, false)"));
        assertTrue(factory.contains("ExternalIntentPolicy.mayDispatch(url, mainFrame, userGesture)"));
    }

    private String source(String relative) throws Exception {
        Path base = Path.of("src/main/java/com/mica/browser");
        if (!Files.exists(base)) base = Path.of("app/src/main/java/com/mica/browser");
        return new String(Files.readAllBytes(base.resolve(relative)), StandardCharsets.UTF_8);
    }
}
