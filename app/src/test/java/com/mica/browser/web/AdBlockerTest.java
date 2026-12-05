package com.mica.browser.web;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 广告域名拦截：只验证域名规则与非 http 放行，路径规则的误杀问题见 P2-3。 */
public class AdBlockerTest {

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
        assertTrue(AdBlocker.shouldBlock("https://a.b.criteo.net/x"));
    }

    @Test
    public void 相似域名不会被误拦() {
        // 后缀匹配必须按 . 边界，不能把 "notdoubleclick.net" 当成广告域
        assertFalse(AdBlocker.shouldBlock("https://notdoubleclick.net/x"));
        assertFalse(AdBlocker.shouldBlock("https://example.com/"));
        assertFalse(AdBlocker.shouldBlock("https://cdn.example.com/app.js"));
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
}
