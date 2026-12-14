package com.mica.browser.web;

import org.junit.Test;
import static org.junit.Assert.*;

public class CleanLinkTest {
    @Test public void keepsRawValuesDuplicatesAndFragments() {
        String original = "https://example.org/p%2Fq?UTM_Source=x&lang=zh&q=a+b&q=%2b&fbclid=5&flag&x=#?gclid=2";
        String result = "https://example.org/p%2Fq?lang=zh&q=a+b&q=%2b&flag&x=#?gclid=2";
        assertEquals(result, CleanLink.clean(original));
        assertEquals(result, CleanLink.clean(result));
    }

    @Test public void removesOnlyKnownKeysAndNoDanglingQuestionMark() {
        assertEquals("http://a.test/#top", CleanLink.clean("http://a.test/?%75tm_medium=a&gclid=b#top"));
        assertEquals("https://a.test/?ref=x&source=x&utm_custom=z&id=1",
                CleanLink.clean("https://a.test/?ref=x&source=x&utm_custom=z&ttclid=xx&id=1"));
    }

    @Test public void leavesSignedMalformedAndNonWebLinksAlone() {
        assertNull(CleanLink.clean(null));
        for (String url : new String[]{"https://a.test/?gclid=1&X-Amz-Signature=abc",
                "https://a.test/?s%69g=z&utm_campaign=1", "https://a.test/?utm_id=x&token=abc",
                "https://a.test/?utm_source=1;x=keep", "file:///a?gclid=x", "about:blank?gclid=x",
                "https://a.test/#link?fbclid=x", "https://a.test/%zz?fbclid=1",
                "https://user@a.test/?gclid=1", "//a.test/?gclid=1", "https://a.test/?url=https%3A%2F%2Fx%3Fgclid%3D3"}) {
            assertEquals(url, CleanLink.clean(url));
        }
    }
}
