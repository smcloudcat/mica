package com.mica.browser.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 传输安全策略：混合内容判定、明文升级、提示文案。 */
public class SiteSecurityTest {

    private static String warningFor(String url, int blocked) {
        return SiteSecurity.warningFor(url, blocked, com.mica.browser.i18n.TestStrings.ZH);
    }

    // ---------------------------------------------------------------- 混合内容

    @Test
    public void https站点默认拦截混合内容() {
        assertEquals(SiteSecurity.MODE_BLOCK,
                SiteSecurity.mixedMode("https://a.com/p", false));
    }

    @Test
    public void https站点放行后降级为兼容模式() {
        assertEquals(SiteSecurity.MODE_ALLOW,
                SiteSecurity.mixedMode("https://a.com/p", true));
    }

    @Test
    public void http页面的_允许_不改变策略() {
        // http 页面本身没有「混合」概念，不应该因为放行就切到兼容模式
        assertEquals(SiteSecurity.MODE_BLOCK,
                SiteSecurity.mixedMode("http://a.com/p", true));
    }

    @Test
    public void https页面的http子资源默认被拦() {
        assertTrue(SiteSecurity.shouldBlock(
                "https://a.com/p", "http://cdn.com/x.js", false, false));
    }

    @Test
    public void 放行后不再拦() {
        assertFalse(SiteSecurity.shouldBlock(
                "https://a.com/p", "http://cdn.com/x.js", true, false));
    }

    @Test
    public void 主文档不算混合内容() {
        // 主文档的 http 跳转由导航与明文提示负责，不该在这里被静默拦掉
        assertFalse(SiteSecurity.shouldBlock(
                "https://a.com/p", "http://a.com/next", false, true));
    }

    @Test
    public void http页面里的http请求不算混合() {
        assertFalse(SiteSecurity.shouldBlock(
                "http://a.com/p", "http://cdn.com/x.js", false, false));
    }

    @Test
    public void https子资源永远不拦() {
        assertFalse(SiteSecurity.shouldBlock(
                "https://a.com/p", "https://cdn.com/x.js", false, false));
    }

    @Test
    public void 大小写混写的scheme也能识别() {
        assertTrue(SiteSecurity.shouldBlock(
                "HTTPS://a.com/p", "HTTP://cdn.com/x.js", false, false));
    }

    // ---------------------------------------------------------------- 明文升级

    @Test
    public void 普通http地址升级到https() {
        assertEquals("https://a.com/p?q=1",
                SiteSecurity.upgradeToHttps("http://a.com/p?q=1"));
    }

    @Test
    public void 升级时去掉默认端口80() {
        assertEquals("https://a.com/p", SiteSecurity.upgradeToHttps("http://a.com:80/p"));
    }

    @Test
    public void 非默认端口保留() {
        assertEquals("https://a.com:8080/p", SiteSecurity.upgradeToHttps("http://a.com:8080/p"));
    }

    @Test
    public void 已经是https则原样返回() {
        assertEquals("https://a.com/p", SiteSecurity.upgradeToHttps("https://a.com/p"));
    }

    @Test
    public void 非http地址不升级() {
        assertEquals("about:blank", SiteSecurity.upgradeToHttps("about:blank"));
        assertNull(SiteSecurity.upgradeToHttps(null));
    }

    @Test
    public void 只有主机的地址也能升级() {
        assertEquals("https://a.com", SiteSecurity.upgradeToHttps("http://a.com"));
    }

    // ---------------------------------------------------------------- 提示文案

    @Test
    public void http页面提示未加密() {
        assertEquals("此页面未加密", warningFor("http://a.com", 0));
    }

    @Test
    public void 有拦截时提示条数() {
        assertEquals("已拦截 3 项不安全内容",
                warningFor("https://a.com", 3));
    }

    @Test
    public void 干净的https页面不提示() {
        assertNull(warningFor("https://a.com", 0));
    }

    @Test
    public void english_warnings_preserve_security_state_and_count() {
        assertEquals("This page is not encrypted", SiteSecurity.warningFor("http://a.com", 0,
                com.mica.browser.i18n.TestStrings.EN));
        assertEquals("Blocked 3 insecure items", SiteSecurity.warningFor("https://a.com", 3,
                com.mica.browser.i18n.TestStrings.EN));
        assertNull(SiteSecurity.warningFor("https://a.com", 0,
                com.mica.browser.i18n.TestStrings.EN));
    }

    // ---------------------------------------------------------------- 主机解析

    @Test
    public void 主机名统一小写并去端口() {
        assertEquals("a.com", SiteSecurity.hostOf("HTTPS://A.com:8443/p"));
    }
}
