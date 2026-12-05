package com.mica.browser.plugin;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 插件 @match 的 glob 匹配规则。 */
public class PluginMatchTest {

    @Test
    public void 全通配() {
        assertTrue(PluginManifest.glob("*", "任意内容"));
        assertTrue(PluginManifest.glob("*://*/*", "https://a.example/x"));
        // WebView 给出的 URL 一定带路径（裸域名也会补成 "/"）
        assertTrue(PluginManifest.glob("*://*/*", "http://a.example/"));
    }

    @Test
    public void 精确匹配() {
        assertTrue(PluginManifest.glob("https://a.example/x", "https://a.example/x"));
        assertFalse(PluginManifest.glob("https://a.example/x", "https://a.example/y"));
    }

    @Test
    public void 路径通配() {
        assertTrue(PluginManifest.glob("https://a.example/*", "https://a.example/deep/path"));
        assertFalse(PluginManifest.glob("https://a.example/*", "https://b.example/x"));
    }

    @Test
    public void 子域通配() {
        assertTrue(PluginManifest.glob("https://*.example.com/*", "https://m.example.com/p"));
        assertFalse(PluginManifest.glob("https://*.example.com/*", "https://example.com/p"));
    }

    @Test
    public void 空模式不匹配() {
        assertFalse(PluginManifest.glob("", "https://a.example"));
        assertFalse(PluginManifest.glob(null, "https://a.example"));
    }

    @Test
    public void 非_http_页面不注入() {
        PluginManifest m = new PluginManifest();
        m.matches.add("*://*/*");
        assertTrue(m.matches("https://a.example/"));
        assertFalse("about:blank 不该注入", m.matches("about:blank"));
        assertFalse("file 协议不该注入", m.matches("file:///sdcard/a.html"));
        assertFalse(m.matches(""));
        assertFalse(m.matches(null));
    }
}
