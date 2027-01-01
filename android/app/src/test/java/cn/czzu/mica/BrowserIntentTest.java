package cn.czzu.mica;

import org.junit.Test;
import static org.junit.Assert.*;

public class BrowserIntentTest {
    @Test public void acceptsOnlyViewWithOrdinaryWebUrls() {
        for (String url : new String[]{"https://example.com/a?b=1#c", "http://localhost:8080/", "http://192.168.1.1/"})
            assertEquals(url, BrowserIntent.webUrl("android.intent.action.VIEW", url));
        assertNull(BrowserIntent.webUrl("android.intent.action.MAIN", "https://example.com/"));
        assertNull(BrowserIntent.webUrl(null, "https://example.com/"));
    }

    @Test public void rejectsUntrustedSchemesCredentialsAssetsAndMalformedUrls() {
        for (String url : new String[]{null, "", "mica://newtab", "javascript:alert(1)", "file:///sdcard/private.html",
                "content://private", "intent://example.com", "https://user:pass@example.com/", "https://example.com/a\nb",
                "https://example.com/\\other", "https://example.com/a b", "https://example.com:65536/",
                "https://appassets.androidplatform.net/assets/web/index.html", "https://sub.appassets.androidplatform.net./",
                "https://example.com/" + "x".repeat(8192)})
            assertNull(BrowserIntent.webUrl("android.intent.action.VIEW", url));
    }
}
