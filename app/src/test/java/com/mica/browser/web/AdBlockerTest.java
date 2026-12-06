package com.mica.browser.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

/** 拦截链路：规则合成 + 站点白名单。规则语法本身见 {@link AdRulesTest}。 */
public class AdBlockerTest {

    @Before
    public void setUp() {
        AdBlocker.setRulesForTest(
                "||doubleclick.net^\n" +
                        "||pagead2.googlesyndication.com^\n" +
                        "||hm.baidu.com^\n" +
                        "||google-analytics.com^\n" +
                        "@@||google-analytics.com/ok/*\n" +
                        "##.adsbygoogle\n");
        AdBlocker.setAllowCacheForTest("");
    }

    @Test
    public void 常见广告域名被拦() {
        assertTrue(AdBlocker.shouldBlock("https://doubleclick.net/pixel"));
        assertTrue(AdBlocker.shouldBlock("https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js"));
        assertTrue(AdBlocker.shouldBlock("https://hm.baidu.com/hm.js?abc"));
        assertTrue(AdBlocker.shouldBlock("https://www.google-analytics.com/collect"));
    }

    @Test
    public void 子域同样命中() {
        assertTrue(AdBlocker.shouldBlock("https://ad.doubleclick.net/x"));
        assertTrue(AdBlocker.shouldBlock("https://a.b.hm.baidu.com/x"));
    }

    @Test
    public void 相似域名不会被误拦() {
        assertFalse(AdBlocker.shouldBlock("https://notdoubleclick.net/x"));
        assertFalse(AdBlocker.shouldBlock("https://example.com/"));
        assertFalse(AdBlocker.shouldBlock("https://cdn.example.com/app.js"));
    }

    @Test
    public void 例外规则放行() {
        assertTrue(AdBlocker.shouldBlock("https://google-analytics.com/x.js"));
        assertFalse(AdBlocker.shouldBlock("https://google-analytics.com/ok/x.js"));
    }

    @Test
    public void 站点白名单放行整站() {
        AdBlocker.setAllowCacheForTest("example.com");
        assertFalse(AdBlocker.shouldBlock("https://doubleclick.net/a.js", "www.example.com"));
        // 白名单只对页面生效，其他页面的资源照样拦
        assertTrue(AdBlocker.shouldBlock("https://doubleclick.net/a.js", "other.com"));
    }

    @Test
    public void 白名单匹配子域() {
        AdBlocker.setAllowCacheForTest("example.com");
        assertTrue(AdBlocker.isAllowedHost("a.b.example.com"));
        assertFalse(AdBlocker.isAllowedHost("notexample.com"));
        assertFalse(AdBlocker.isAllowedHost("example.com.evil.cn"));
    }

    @Test
    public void 非_http_协议放行() {
        assertFalse(AdBlocker.shouldBlock("about:blank"));
        assertFalse(AdBlocker.shouldBlock("file:///sdcard/a.html"));
        assertFalse(AdBlocker.shouldBlock("data:text/html,hi"));
        assertFalse(AdBlocker.shouldBlock("mica://home"));
    }

    @Test
    public void 空值安全() {
        assertFalse(AdBlocker.shouldBlock(null));
        assertFalse(AdBlocker.shouldBlock(""));
    }

    @Test
    public void 端口不影响判断() {
        assertTrue(AdBlocker.shouldBlock("https://doubleclick.net:8443/x"));
    }

    @Test
    public void 正常路径不被误杀() {
        // 上一版用 contains("/ads/") 会把 /downloads/ 干掉，这里回归验证
        assertFalse(AdBlocker.shouldBlock("https://shop.example.com/downloads/app.apk"));
        assertFalse(AdBlocker.shouldBlock("https://example.com/trackback/post"));
    }

    @Test
    public void 元素隐藏_CSS_按页面生成() {
        String css = AdBlocker.hideCss("https://example.com/x");
        assertTrue(css.contains(".adsbygoogle"));
    }

    @Test
    public void 白名单站点连元素隐藏也放行() {
        AdBlocker.setAllowCacheForTest("example.com");
        assertEquals("", AdBlocker.hideCss("https://example.com/x"));
        // 其他站点照旧注入
        assertTrue(AdBlocker.hideCss("https://other.com/x").contains(".adsbygoogle"));
    }
}
