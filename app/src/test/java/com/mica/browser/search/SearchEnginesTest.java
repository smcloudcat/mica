package com.mica.browser.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 地址栏输入 → URL 的归一化规则。 */
public class SearchEnginesTest {

    @Test
    public void 裸域名补全为_https() {
        assertEquals("https://example.com", SearchEngines.toUrl("example.com", "bing"));
        assertEquals("https://example.com/a?b=1",
                SearchEngines.toUrl("example.com/a?b=1", "bing"));
    }

    @Test
    public void 已带协议的地址原样返回() {
        assertEquals("https://a.example/x", SearchEngines.toUrl("https://a.example/x", "bing"));
        assertEquals("http://a.example/x", SearchEngines.toUrl("http://a.example/x", "bing"));
        assertEquals("mica://home", SearchEngines.toUrl("mica://home", "bing"));
    }

    @Test
    public void 关键词走搜索引擎并编码() {
        String u = SearchEngines.toUrl("hello world", "bing");
        assertTrue(u, u.startsWith("https://www.bing.com/search?q="));
        assertEquals("https://www.bing.com/search?q=hello+world", u);
    }

    @Test
    public void 中文关键词被编码() {
        String u = SearchEngines.toUrl("贤合庄", "baidu");
        assertTrue(u, u.startsWith("https://www.baidu.com/s?wd="));
        assertFalse("不应包含原始中文", u.contains("贤"));
    }

    @Test
    public void 空输入得到空串() {
        assertEquals("", SearchEngines.toUrl(null, "bing"));
        assertEquals("", SearchEngines.toUrl("   ", "bing"));
    }

    @Test
    public void 网址识别() {
        assertTrue(SearchEngines.looksLikeUrl("example.com"));
        assertTrue(SearchEngines.looksLikeUrl("example.com/path"));
        assertTrue(SearchEngines.looksLikeUrl("192.168.1.1:8080"));
        assertTrue(SearchEngines.looksLikeUrl("localhost:3000"));
        assertTrue(SearchEngines.looksLikeUrl("file:///sdcard/a.html"));
        assertTrue(SearchEngines.looksLikeUrl("ftp://a.example/x"));

        assertFalse(SearchEngines.looksLikeUrl("hello world"));
        assertFalse(SearchEngines.looksLikeUrl("你好"));
        assertFalse(SearchEngines.looksLikeUrl(""));
        assertFalse(SearchEngines.looksLikeUrl(null));
    }

    @Test
    public void 地址美化去掉协议与_www() {
        assertEquals("example.com", SearchEngines.pretty("https://www.example.com/"));
        assertEquals("a.example/x", SearchEngines.pretty("http://a.example/x"));
        assertEquals("", SearchEngines.pretty(null));
    }

    @Test
    public void 取主机与来源() {
        assertEquals("a.example", SearchEngines.host("https://a.example:8443/x?y=1"));
        assertEquals("https://a.example:8443", SearchEngines.origin("https://a.example:8443/x?y=1"));
        assertEquals("https://a.example", SearchEngines.origin("https://a.example/x"));
        assertEquals("", SearchEngines.host("不是网址"));
    }

    @Test
    public void 未知引擎回退到默认() {
        assertEquals(SearchEngines.ALL.get(0).id, SearchEngines.byId("不存在的引擎").id);
    }
}
