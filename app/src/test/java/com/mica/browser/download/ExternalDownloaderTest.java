package com.mica.browser.download;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 外部下载器接管的纯逻辑测试。
 *
 * <p>只测不碰网络、不碰 Android 运行时的部分：URL 解析、回环判定、扩展名过滤、重复派发去重。
 * 真正的 HTTP 派发在设备上用 Felldl 实测。</p>
 */
public class ExternalDownloaderTest {

    // ---------------------------------------------------------------- 开关

    @Test
    public void disabledNeverTakesOver() {
        assertFalse(ExternalDownloader.shouldTakeOver("https://example.com/a.zip", false, ""));
    }

    @Test
    public void enabledTakesOverOrdinaryHttpAndHttps() {
        assertTrue(ExternalDownloader.shouldTakeOver("https://example.com/a.zip", true, ""));
        assertTrue(ExternalDownloader.shouldTakeOver("http://cdn.example.com/f.bin", true, ""));
    }

    // ---------------------------------------------------------------- 协议过滤

    @Test
    public void nonHttpSchemesAreIgnored() {
        assertFalse(ExternalDownloader.shouldTakeOver("ftp://example.com/a.zip", true, ""));
        assertFalse(ExternalDownloader.shouldTakeOver("file:///sdcard/a.zip", true, ""));
        assertFalse(ExternalDownloader.shouldTakeOver("mica://home", true, ""));
        assertFalse(ExternalDownloader.shouldTakeOver("javascript:void(0)", true, ""));
        assertFalse(ExternalDownloader.shouldTakeOver("data:text/plain,hi", true, ""));
    }

    @Test
    public void relativeOrGarbageUrlsAreIgnored() {
        assertFalse(ExternalDownloader.shouldTakeOver("", true, ""));
        assertFalse(ExternalDownloader.shouldTakeOver(null, true, ""));
        assertFalse(ExternalDownloader.shouldTakeOver("example.com/a.zip", true, ""));
        assertFalse(ExternalDownloader.shouldTakeOver("://nohost", true, ""));
        assertFalse(ExternalDownloader.shouldTakeOver("https://", true, ""));
    }

    @Test
    public void schemeMatchIsCaseInsensitive() {
        assertTrue(ExternalDownloader.shouldTakeOver("HTTPS://Example.COM/a.zip", true, ""));
    }

    // ---------------------------------------------------------------- 回环

    @Test
    public void loopbackHostsAreNeverTakenOver() {
        assertFalse(ExternalDownloader.shouldTakeOver("http://localhost:8080/f", true, ""));
        assertFalse(ExternalDownloader.shouldTakeOver("http://127.0.0.1:8899/ping", true, ""));
        assertFalse(ExternalDownloader.shouldTakeOver("http://127.1.2.3/f", true, ""));
        assertFalse(ExternalDownloader.shouldTakeOver("http://[::1]:8899/f", true, ""));
        assertFalse(ExternalDownloader.shouldTakeOver("http://0.0.0.0:80/f", true, ""));
        assertFalse(ExternalDownloader.shouldTakeOver("http://foo.localhost/f", true, ""));
    }

    @Test
    public void loopbackDetectionIsCaseAndDotInsensitive() {
        assertTrue(ExternalDownloader.isLoopbackHost("LOCALHOST"));
        assertTrue(ExternalDownloader.isLoopbackHost("localhost."));
        assertTrue(ExternalDownloader.isLoopbackHost("::1"));
        assertFalse(ExternalDownloader.isLoopbackHost("localhost.evil.com"));
        assertFalse(ExternalDownloader.isLoopbackHost("example.com"));
        assertFalse(ExternalDownloader.isLoopbackHost(""));
        assertFalse(ExternalDownloader.isLoopbackHost(null));
    }

    /** 名字里带 localhost 的公网域名不能被误判成回环，否则会把真实下载吞掉。 */
    @Test
    public void lookalikeHostIsNotLoopback() {
        assertTrue(ExternalDownloader.shouldTakeOver("https://localhost.evil.com/a.zip", true, ""));
        assertTrue(ExternalDownloader.shouldTakeOver("https://notlocalhost.com/a", true, ""));
    }

    // ---------------------------------------------------------------- 扩展名过滤

    @Test
    public void skippedExtensionsFallBackToSystem() {
        assertFalse(ExternalDownloader.shouldTakeOver("https://a.com/pic.JPG", true, "jpg"));
        assertFalse(ExternalDownloader.shouldTakeOver("https://a.com/doc.pdf", true, "jpg , png,PDF"));
        assertFalse(ExternalDownloader.shouldTakeOver("https://a.com/x.png", true, ".png"));
        // 中文逗号也要认
        assertFalse(ExternalDownloader.shouldTakeOver("https://a.com/x.png", true, "jpg，png"));
        assertTrue(ExternalDownloader.shouldTakeOver("https://a.com/x.zip", true, "jpg,png"));
    }

    @Test
    public void extensionMatchOnlyLooksAtPathNotQuery() {
        // 查询串里出现 ".jpg" 不代表这是图片文件
        assertTrue(ExternalDownloader.shouldTakeOver(
                "https://a.com/get?file=cover.jpg", true, "jpg"));
    }

    @Test
    public void splitExtsHandlesMessyInput() {
        assertEquals(java.util.Arrays.asList("jpg", "png"),
                ExternalDownloader.splitExts(" JPG , ,png,, "));
        assertEquals(0, ExternalDownloader.splitExts("   ").size());
        assertEquals(0, ExternalDownloader.splitExts(null).size());
        assertEquals(java.util.Arrays.asList("tar.gz"),
                ExternalDownloader.splitExts(".tar.gz"));
    }

    // ---------------------------------------------------------------- URL 解析

    @Test
    public void parseExtractsHostAndPath() {
        ExternalDownloader.Parsed p = ExternalDownloader.parse("https://cdn.example.com:8443/dir/a.zip?x=1#f");
        assertNotNull(p);
        assertEquals("cdn.example.com", p.host);
        assertEquals("/dir/a.zip", p.path);
    }

    @Test
    public void parseStripsUserInfo() {
        ExternalDownloader.Parsed p = ExternalDownloader.parse("https://user:pass@example.com/a.zip");
        assertNotNull(p);
        assertEquals("example.com", p.host);
    }

    @Test
    public void parseKeepsIpv6LiteralHost() {
        ExternalDownloader.Parsed p = ExternalDownloader.parse("http://[2001:db8::2]:8080/a.zip");
        assertNotNull(p);
        assertEquals("2001:db8::2", p.host);
    }

    @Test
    public void parseHandlesEmptyPath() {
        ExternalDownloader.Parsed p = ExternalDownloader.parse("https://example.com");
        assertNotNull(p);
        assertEquals("example.com", p.host);
        assertEquals("", p.path);
    }

    @Test
    public void parseRejectsMalformedInput() {
        assertNull(ExternalDownloader.parse(null));
        assertNull(ExternalDownloader.parse(""));
        assertNull(ExternalDownloader.parse("example.com/a"));
        assertNull(ExternalDownloader.parse("https://"));
        assertNull(ExternalDownloader.parse("https://[::1/a"));
    }

    // ---------------------------------------------------------------- 重复派发

    @Test
    public void suppressDuplicateDispatchWithinWindow() {
        String url = "https://example.com/dup-" + System.nanoTime() + ".zip";
        assertTrue(ExternalDownloader.claimDispatch(url, 1000L));
        // 窗口内重复回调应被吞掉
        assertFalse(ExternalDownloader.claimDispatch(url, 1500L));
        assertFalse(ExternalDownloader.claimDispatch(url, 3999L));
        // 过了窗口可以再来一次
        assertTrue(ExternalDownloader.claimDispatch(url, 4001L));
    }

    @Test
    public void differentUrlsAreIndependent() {
        assertTrue(ExternalDownloader.claimDispatch("https://a.com/1-" + System.nanoTime(), 0L));
        assertTrue(ExternalDownloader.claimDispatch("https://a.com/2-" + System.nanoTime(), 0L));
    }

    /** 接管失败后必须能立刻重试，否则用户点第二次会毫无反应。 */
    @Test
    public void forgetDispatchAllowsImmediateRetry() {
        String url = "https://example.com/retry-" + System.nanoTime() + ".zip";
        assertTrue(ExternalDownloader.claimDispatch(url, 500L));
        ExternalDownloader.forgetDispatch(url);
        assertTrue(ExternalDownloader.claimDispatch(url, 600L));
    }
}
