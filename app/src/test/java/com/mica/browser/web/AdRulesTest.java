package com.mica.browser.web;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** ABP 规则子集：解析与匹配。 */
public class AdRulesTest {

    private static AdRules of(String... lines) {
        AdRules r = AdRules.empty();
        for (String l : lines) r.add(l);
        return r;
    }

    @Test
    public void 主机锚定命中域名与子域() {
        AdRules r = of("||doubleclick.net^");
        assertTrue(r.blocked("https://doubleclick.net/ad.js"));
        assertTrue(r.blocked("https://ad.doubleclick.net/x"));
        assertTrue(r.blocked("http://a.b.doubleclick.net:8443/x"));
    }

    @Test
    public void 主机锚定不误伤相似域名() {
        AdRules r = of("||doubleclick.net^");
        assertFalse(r.blocked("https://notdoubleclick.net/x"));
        assertFalse(r.blocked("https://doubleclick.net.evil.com/x"));
        assertFalse(r.blocked("https://example.com/?u=doubleclick.net"));
    }

    @Test
    public void 路径规则不再误杀正常路径() {
        // 旧实现用裸子串 contains("banner/")，站点自己的 banner 图也被干掉
        AdRules old = of("banner/");
        assertTrue(old.blocked("https://mysite.com/banner/hero.jpg"));

        // 带主机锚定后，只打广告域上的 banner
        AdRules anchored = of("||ads.example.com/banner/*");
        assertTrue(anchored.blocked("https://ads.example.com/banner/1.png"));
        assertFalse(anchored.blocked("https://mysite.com/banner/hero.jpg"));
        assertFalse(anchored.blocked("https://shop.example.com/downloads/x.js"));
    }

    @Test
    public void 分隔符_插入符_只在边界命中() {
        AdRules r = of("||example.com^ads");
        assertTrue(r.blocked("https://example.com/ads/1.png"));
        assertFalse(r.blocked("https://example.com/myads/1.png"));
    }

    @Test
    public void 例外规则优先放行() {
        AdRules r = of("||tracker.com^", "@@||tracker.com/allow/*");
        assertTrue(r.blocked("https://tracker.com/spy.js"));
        assertFalse(r.blocked("https://tracker.com/allow/ok.js"));
    }

    @Test
    public void 首尾锚定生效() {
        AdRules r = of("|https://cdn.example.com/x.js", "swf|");
        assertTrue(r.blocked("https://cdn.example.com/x.js?v=1"));
        assertFalse(r.blocked("https://other.com/?u=https://cdn.example.com/x.js"));
        assertTrue(r.blocked("https://a.com/player.swf"));
        assertFalse(r.blocked("https://a.com/player.swf.html"));
    }

    @Test
    public void 通配符可跨越路径() {
        AdRules r = of("||example.com/ad*popup");
        assertTrue(r.blocked("https://example.com/ad/x/popup.js"));
        assertFalse(r.blocked("https://example.com/ad/x/y.js"));
    }

    @Test
    public void 带修饰符的规则整条跳过() {
        // $third-party 这类修饰符决定「什么时候才拦」，我们的匹配没有上下文，
        // 丢掉修饰符会把「仅第三方」变成「所有请求」，直接误杀站点自身资源
        AdRules r = of("||example.com/x.js$third-party,script");
        assertEquals(0, r.blockCount());
        assertEquals(1, r.skippedCount());
        assertFalse(r.blocked("https://example.com/x.js"));
    }

    @Test
    public void 注释与头部不产生规则() {
        AdRules r = AdRules.empty();
        r.parse("! 注释\n[Adblock Plus 2.0]\n\n   \n||a.com^\n");
        assertEquals(1, r.blockCount());
        assertEquals(0, r.allowCount());
    }

    @Test
    public void 不支持的正则规则被跳过() {
        AdRules r = of("/banner[0-9]+\\.gif/", "||real.com^");
        assertEquals(1, r.blockCount());
        assertEquals(1, r.skippedCount());
    }

    @Test
    public void 元素隐藏按域名与父域生效() {
        AdRules r = of("example.com##.ad-box", "news.example.com##.ad-inline", "##.adsbygoogle");
        String a = r.hideCss("https://example.com/p/1");
        assertTrue(a.contains(".ad-box"));
        assertTrue(a.contains(".adsbygoogle"));
        assertFalse(a.contains(".ad-inline"));

        String b = r.hideCss("https://news.example.com/x");
        assertTrue(b.contains(".ad-inline"));
        assertTrue(b.contains(".ad-box"));
        assertTrue(b.contains("display:none"));

        // 无关站点只拿到全局规则
        String c = r.hideCss("https://other.org/");
        assertEquals(".adsbygoogle{display:none !important}", c);
    }

    @Test
    public void 元素隐藏支持多选择器与多域名() {
        AdRules r = of("a.com,b.com##.x,.y");
        // 2 个域名 × 2 个选择器
        assertEquals(4, r.hideCount());
        String css = r.hideCss("https://b.com/p");
        assertTrue(css.contains(".x"));
        assertTrue(css.contains(".y"));
    }

    @Test
    public void 元素隐藏跳过排除型规则() {
        // ~example.com##.ad 表示「除 example.com 外都隐藏」，实现不支持，宁可跳过
        AdRules r = of("~example.com##.ad");
        assertEquals(0, r.hideCount());
        assertEquals(1, r.skippedCount());
    }

    @Test
    public void 非_http_与空值安全() {
        AdRules r = of("||a.com^");
        assertFalse(r.blocked(null));
        assertFalse(r.blocked(""));
    }

    @Test
    public void 主机名解析() {
        assertEquals("example.com", AdRules.hostOf("https://example.com/a/b?c#d"));
        assertEquals("example.com", AdRules.hostOf("http://user:pw@example.com:8080/x"));
        assertEquals("example.com", AdRules.hostOf("HTTPS://EXAMPLE.COM/"));
        assertNull(AdRules.hostOf("about:blank"));
        assertNull(AdRules.hostOf(null));
    }
}
