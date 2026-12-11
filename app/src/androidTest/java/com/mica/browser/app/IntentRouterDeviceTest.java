package com.mica.browser.app;

import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.test.InstrumentationTestCase;

/** Real framework Intent regression tests; never resolves or launches external activities. */
@SuppressWarnings("deprecation")
public final class IntentRouterDeviceTest extends InstrumentationTestCase {
    public void testSanitizationDropsEveryUntrustedRoutingField() {
        Intent parsed = new Intent("android.intent.action.DELETE", Uri.parse("tel:123"));
        parsed.setComponent(new ComponentName("attacker.app", "attacker.app.PrivateActivity"));
        Intent selector = new Intent("android.intent.action.SEND", Uri.parse("content://private/item"));
        selector.setComponent(new ComponentName("attacker.selector", "attacker.selector.Target"));
        parsed.setSelector(selector);
        parsed.addCategory(Intent.CATEGORY_LAUNCHER);
        parsed.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        parsed.putExtra("payload", "untrusted");
        parsed.putExtra("browser_fallback_url", "https://example.com/fallback");
        parsed.setClipData(ClipData.newRawUri("untrusted", Uri.parse("content://private/item")));

        Intent safe = IntentRouter.sanitizedIntent(parsed);
        assertNotNull(safe);
        assertNotSame(parsed, safe);
        assertEquals(Intent.ACTION_VIEW, safe.getAction());
        assertEquals(Uri.parse("tel:123"), safe.getData());
        assertNull(safe.getComponent());
        assertNull(safe.getSelector());
        assertNull(safe.getPackage());
        assertNull(safe.getClipData());
        assertNull(safe.getExtras());
        assertNull(safe.getType());
        assertEquals(0, safe.getFlags());
        assertEquals(1, safe.getCategories().size());
        assertTrue(safe.hasCategory(Intent.CATEGORY_BROWSABLE));
        assertEquals("android.intent.action.DELETE", parsed.getAction());
        assertNotNull(parsed.getSelector());
    }

    public void testPackageAndMimeTypeAreNotCopied() {
        Intent parsed = new Intent(Intent.ACTION_SEND);
        parsed.setDataAndType(Uri.parse("mailto:a@example.com"), "text/private");
        parsed.setPackage("attacker.app");
        Intent safe = IntentRouter.sanitizedIntent(parsed);
        assertNotNull(safe);
        assertNull(safe.getPackage());
        assertNull(safe.getType());
        assertEquals(Intent.ACTION_VIEW, safe.getAction());
    }

    public void testParsedIntentUriCannotSelectPrivateActivityOrAction() throws Exception {
        Intent parsed = Intent.parseUri("intent://details?id=test#Intent;scheme=market;"
                + "action=android.intent.action.DELETE;component=attacker.app/.Private;"
                + "launchFlags=0x10000003;S.payload=untrusted;"
                + "S.browser_fallback_url=https%3A%2F%2Fexample.com%2Ffallback;end",
                Intent.URI_INTENT_SCHEME);
        Intent safe = IntentRouter.sanitizedIntent(parsed);
        assertNotNull(safe);
        assertEquals("market", safe.getData().getScheme());
        assertEquals(Intent.ACTION_VIEW, safe.getAction());
        assertNull(safe.getComponent());
        assertNull(safe.getSelector());
        assertNull(safe.getExtras());
        assertEquals(0, safe.getFlags());
        assertEquals("https://example.com/fallback", IntentRouter.safeFallback(parsed));
    }

    public void testDisallowedDataNeverBuildsAnIntent() {
        assertNull(IntentRouter.sanitizedIntent(null));
        assertNull(IntentRouter.sanitizedIntent(new Intent(Intent.ACTION_VIEW)));
        for (String url : new String[]{"javascript:alert(1)", "content://private/item", "file:///private",
                "intent://recursive", "https://example.com/", "unknown://app", "alipayevil://app"}) {
            assertNull(url, IntentRouter.sanitizedIntent(new Intent(Intent.ACTION_VIEW, Uri.parse(url))));
        }
    }

    public void testFallbackIsWebOnlyAndNotPassedToExternalApplication() {
        assertNull(IntentRouter.safeFallback(null));
        Intent parsed = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=test"));
        for (String fallback : new String[]{"https://example.com/fallback", "http://example.com/"}) {
            parsed.putExtra("browser_fallback_url", fallback);
            assertEquals(fallback, IntentRouter.safeFallback(parsed));
            assertNull(IntentRouter.sanitizedIntent(parsed).getExtras());
        }
        for (String fallback : new String[]{"javascript:alert(1)", "intent://recursive", "file:///private",
                "content://private/item", "//example.com", "https:///missing-host",
                "https://user:pass@example.com", "https://example.com\n"}) {
            parsed.putExtra("browser_fallback_url", fallback);
            assertNull(fallback, IntentRouter.safeFallback(parsed));
        }
    }

    public void testExternalNavigationRequiresBothMainFrameAndGesture() {
        for (String url : new String[]{"tel:123", "intent://x#Intent;scheme=market;end"}) {
            assertTrue(ExternalIntentPolicy.mayDispatch(url, true, true));
            assertFalse(ExternalIntentPolicy.mayDispatch(url, false, true));
            assertFalse(ExternalIntentPolicy.mayDispatch(url, true, false));
            assertFalse(ExternalIntentPolicy.mayDispatch(url, false, false));
        }
        assertTrue(ExternalIntentPolicy.isWebUrl("https://example.com/"));
        assertFalse(ExternalIntentPolicy.mayDispatch("https://example.com/", true, true));
    }
}
