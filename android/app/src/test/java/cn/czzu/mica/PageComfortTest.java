package cn.czzu.mica;

import cn.czzu.mica.MainActivity.Tab;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import okhttp3.HttpUrl;
import org.junit.Test;
import static org.junit.Assert.*;

public class PageComfortTest {
    private final Tab tab = new Tab();
    private final PageMotion motion = new PageMotion();

    @Test public void onlyLongInwardSwipesAtAnEdgeFireOnceOnRelease() {
        motion.begin(8,10,360,100);
        assertEquals(0,motion.swipe(90,12,200,false));
        assertEquals(PageMotion.BACK,motion.swipe(96,15,260,true));
        assertEquals(0,motion.swipe(98,15,270,true));
        motion.begin(340,100,360,300);
        assertEquals(PageMotion.FORWARD,motion.swipe(215,95,600,true));
        motion.begin(35,0,360,0);
        assertEquals(0,motion.swipe(180,0,100,true));
        motion.begin(340,0,360,0);
        assertEquals(0,motion.swipe(300,0,100,true));
        motion.begin(10,0,360,0);
        assertEquals(0,motion.swipe(130,0,651,true));
    }
    @Test public void cancellationVerticalMotionAndReversalDisqualifyTheEntireGesture() {
        motion.begin(8,10,360,0);
        motion.cancel(); // pointer down, horizontal pan, stale or occluded page
        assertEquals(0,motion.swipe(95,11,200,true));
        motion.begin(8,10,360,0);
        motion.swipe(12,28,50,false);
        assertEquals(0,motion.swipe(110,10,300,true));
        motion.begin(8,10,360,0);
        assertEquals(0,motion.swipe(90,50,100,true));
        motion.begin(358,10,360,0);
        motion.swipe(250,10,120,false);
        assertEquals(0,motion.swipe(280,10,200,true));
        motion.begin(20,10,360,0);
        motion.swipe(5,10,20,false);
        assertEquals(0,motion.swipe(130,10,110,true));
    }
    @Test public void barsAccumulateInOneDirectionAndAlwaysRevealAtTopOrReset() {
        assertFalse(motion.scroll(30,0)); assertFalse(motion.hidden());
        assertFalse(motion.scroll(28,30)); assertFalse(motion.scroll(86,28));
        assertTrue(motion.scroll(90,86)); assertTrue(motion.hidden());
        assertFalse(motion.scroll(190,90)); assertFalse(motion.scroll(188,190));
        assertTrue(motion.scroll(172,188)); assertFalse(motion.hidden());
        assertTrue(motion.scroll(290,172)); assertTrue(motion.hidden());
        assertTrue(motion.scroll(0,5)); assertFalse(motion.hidden());
        assertFalse(motion.scroll(50,0)); assertFalse(motion.reveal());
        assertFalse(motion.scroll(65,50)); assertTrue(motion.scroll(130,65));
        assertTrue(motion.reveal()); assertFalse(motion.reveal());
    }
    @Test public void wallpaperRequiresTheSameOrdinaryHomeAndDocument() {
        assertTrue(PageTools.wallpaperHome(tab,tab.id,0));
        assertFalse(PageTools.wallpaperHome(null,tab.id,0));
        assertFalse(PageTools.wallpaperHome(tab,"",0));
        assertFalse(PageTools.wallpaperHome(tab,"other",0));
        tab.isPrivate = true; assertFalse(PageTools.wallpaperHome(tab,tab.id,0));
        tab.isPrivate = false; tab.url = "https://news.example.com/";
        assertFalse(PageTools.wallpaperHome(tab,tab.id,0));
        tab.url = SessionState.HOME; tab.documentRevision++;
        assertFalse(PageTools.wallpaperHome(tab,tab.id,0));
    }
    @Test public void imagesHaveIndependentFormatPixelAndSideLimits() {
        assertTrue(PageImages.allowed("image/jpeg",false,8000,8000));
        assertFalse(PageImages.allowed("image/png",false,8001,8000));
        assertFalse(PageImages.allowed("image/jpeg",false,1,20000));
        assertFalse(PageImages.allowed("image/webp",true,100,100));
        assertFalse(PageImages.allowed("image/svg+xml",false,100,100));
        assertFalse(PageImages.allowed(null,false,100,100));
        assertFalse(PageImages.allowed("image/png",false,0,100));
        assertEquals(1,PageImages.fit(1,16000,640));
        assertEquals(1200,PageImages.fit(3000,4000,1600));
        assertEquals(32,PageImages.fit(32,32,40));
    }
    @Test public void clearUsesTheRegistrableDomainAndProtectsChromeAndPrivateData() {
        // Actual Android asset-backed PSL resolution is checked in MicaInstrumentation's smoke test.
        assertEquals("example.co.uk",PageTools.verifiedDomain("blog.news.example.co.uk","example.co.uk"));
        assertEquals("owner.github.io",PageTools.verifiedDomain("sub.owner.github.io","owner.github.io"));
        assertEquals("example.org",PageTools.verifiedDomain("example.org","example.org"));
        for (String host : List.of("appassets.androidplatform.net","other.androidplatform.net","androidplatform.net"))
            assertThrows(host,IllegalStateException.class,() -> PageTools.verifiedDomain(host,"androidplatform.net"));
        for (String host : List.of("co.uk","127.0.0.1","localhost"))
            assertThrows(host,IllegalStateException.class,() -> PageTools.verifiedDomain(host,null));
        for (String host : List.of("notexample.org","example.org.","other.org"))
            assertThrows(host,IllegalStateException.class,() -> PageTools.verifiedDomain(host,"example.org"));
        assertThrows(IllegalStateException.class,() -> PageTools.verifiedDomain("example.org","org"));
        tab.url = "https://example.org/"; tab.isPrivate = true;
        assertThrows(IllegalStateException.class,() -> PageTools.clearDomain(tab));
        tab.isPrivate = false;
        for (String url : List.of("https://appassets.androidplatform.net/","http://sub.appassets.androidplatform.net./",SessionState.HOME)) {
            tab.url = url;
            assertThrows(url,IllegalStateException.class,() -> PageTools.clearDomain(tab));
        }
    }
    @Test public void translationOnlySendsTheExactPreviewAsOneEncodedQueryParameter() {
        String source = "https://www.example.com/a%23b/a%2Fb&s=%3F%26";
        tab.url = source + "?token=secret#private";
        for (String target : List.of("zh-CN","zh-TW","en","ja")) {
            HttpUrl result = SafeHttp.url(PageTools.translation(tab,target,source),true);
            assertEquals("translate.google.com",result.host()); assertEquals("/translate",result.encodedPath());
            assertEquals(3,result.querySize()); assertEquals("auto",result.queryParameter("sl"));
            assertEquals(target,result.queryParameter("tl")); assertEquals(source,result.queryParameter("u"));
            assertFalse(result.toString().contains("secret")); assertFalse(result.toString().contains("private"));
        }
        for (String wrong : List.of(source + "/",source + "?token=secret",tab.url,"https://outside.example.org/",source.replace("%2F","/")))
            assertThrows(IllegalArgumentException.class,() -> PageTools.translation(tab,"en",wrong));
        assertThrows(IllegalArgumentException.class,() -> PageTools.translation(tab,"en&u=other",source));
        tab.url = "https://www.example.com#section";
        assertTrue(PageTools.translation(tab,"en","https://www.example.com").contains("sl=auto"));
        tab.isPrivate = true;
        assertThrows(IllegalStateException.class,() -> PageTools.translation(tab,"en","https://www.example.com"));
    }
    @Test public void translationRejectsReservedSitesIpLiteralsAndUnboundedPayloads() {
        for (String url : List.of(SessionState.HOME,"http://news.example.com/","https://u:p@www.example.com/",
                "https://appassets.androidplatform.net/","https://evil.appassets.androidplatform.net./",
                "https://local.example.com./","https://single/","https://localhost/","https://127.1/",
                "https://[::1]/","https://8.8.8.8/","https://0x7f.0x0.0x0.0x1/","https://domain.com/" + "a".repeat(1600))) {
            tab.url = url; assertThrows(url,RuntimeException.class,() -> PageTools.translation(tab,"ja",url));
        }
        for (String suffix : List.of("localhost","local","internal","lan","home","test","example","invalid","localdomain",
                "onion","arpa","corp","private","intranet","alt")) {
            tab.url = "https://server." + suffix + "/";
            assertThrows(suffix,RuntimeException.class,() -> PageTools.translation(tab,"en",tab.url));
        }
    }
    private static String article(String title, List<String> paragraphs) {
        return SafeHttp.JSON.toJson(Map.of("title",title,"paragraphs",paragraphs,"truncated",false));
    }
    @Test public void readerAllowsUnicodeAndStrictlyBoundsTitleBodyAndParagraphs() {
        String title = "文".repeat(240);
        List<String> paragraphs = Collections.nCopies(800,"章".repeat(125));
        Map<String,Object> result = PageTools.article(article(title,paragraphs));
        assertEquals(title,result.get("title")); assertEquals(paragraphs,result.get("paragraphs"));
        assertEquals(false,result.get("truncated"));
        assertNull(PageTools.article(article(title + "字",paragraphs)));
        assertNull(PageTools.article(article(title,Collections.nCopies(801,"a"))));
        assertNull(PageTools.article(article(title,List.of("a","b".repeat(100000)))));
        assertNull(PageTools.article(article(title,List.of("  "))));
        assertNull(PageTools.article(article(title,List.of())));
        assertNull(PageTools.article("{".repeat(620001)));
    }
    @Test public void readerNeverForwardsArbitraryOrCoercedValuesFromTheWebPage() {
        String valid = "{\"paragraphs\":[\"正文\"],\"title\":\"标题\",\"truncated\":true}";
        assertNotNull(PageTools.article(valid)); assertNull(PageTools.article(null));
        for (String raw : List.of("null","undefined","[1]","{}",SafeHttp.JSON.toJson(valid),valid + valid,
                valid.replace("true","\"true\""),valid.replace("\"标题\"","false"),valid.replace("\"正文\"","4"),
                valid.replace("\"正文\"","{}"),valid.replace("true}","true,\"raw\":1}"),
                valid.replace("true}","true,\"truncated\":true}"),valid.replace(",\"truncated\":true","")))
            assertNull(raw,PageTools.article(raw));
    }
}
