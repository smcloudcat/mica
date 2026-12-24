package cn.czzu.mica;

import org.junit.Test;
import static org.junit.Assert.*;

public class SearchTemplateTest {
    private static void rejects(String value) {
        try { SafeHttp.searchTemplate(value); fail("accepted: " + value); }
        catch (IllegalArgumentException expected) {}
    }

    @Test public void acceptsHttpTemplatesWithOnePlaceholder() {
        assertEquals("https://search.mica.example/find?q=%s&lang=zh",
            SafeHttp.searchTemplate("  https://search.mica.example/find?q=%s&lang=zh  "));
        assertEquals("http://localhost:8080/s?q=%s", SafeHttp.searchTemplate("http://localhost:8080/s?q=%s"));
        assertEquals("https://search.mica.example/%s", SafeHttp.searchTemplate("https://search.mica.example/%s"));
        assertEquals("https://search.mica.example/?q=%s", SafeHttp.searchTemplate("https://search.mica.example/?q=%s"));
    }

    @Test public void rejectsMalformedUnsafeOrHostPlaceholders() {
        for (String value : new String[]{
            null, "", "   ", "https://search.mica.example/?q=plain", "https://search.mica.example/?q=%s&r=%s",
            "https://%s.example/", "https://user:pass@search.example/?q=%s",
            "javascript:alert(%s)", "file:///tmp/%s", "ftp://search.example/?q=%s", "not a url %s",
            "https://search.mica.example/?q=%s\n&a=1", "https://search.mica.example/?q=a\nb%s",
            "https://search.mica.example/?q=" + "x".repeat(2050)
        }) rejects(value);
    }

    @Test public void customSearchRequiresASavedTemplateBeforeEncoding() {
        for (String template : new String[]{null, "", "   ", "https://%s.example/", "javascript:%s"}) {
            try { SafeHttp.searchUrl("query", "custom", template); fail("accepted template: " + template); }
            catch (IllegalArgumentException expected) {}
        }
    }

    @Test public void navigationStillNormalizesPlainUrlsAndHome() {
        assertEquals("mica://newtab", SafeHttp.normalize("mica://newtab", "bing"));
        assertEquals("https://example.com/", SafeHttp.normalize("example.com", "bing"));
        assertEquals("https://example.com/", SafeHttp.normalize("https://example.com", "custom"));
        try { SafeHttp.normalize("javascript:alert(1)", "bing"); fail("script scheme accepted"); }
        catch (IllegalArgumentException expected) {}
    }
}
