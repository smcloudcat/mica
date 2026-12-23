package cn.czzu.mica;

import cn.czzu.mica.MainActivity.Tab;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class PageToolsTest {
    private static final String URL = "https://news.example.com/section?q=test#top";
    private final MainActivity.ViewportState frame = new MainActivity.ViewportState();
    private final Tab tab = new Tab();
    private JsonObject binding(String url) {
        tab.url = url; tab.documentRevision = 2; tab.loaded = true;
        JsonObject request = new JsonObject();
        request.addProperty("tabId",tab.id); request.addProperty("expectedUrl",url);
        request.addProperty("viewportRevision",frame.revision); request.addProperty("documentRevision",tab.documentRevision);
        return request;
    }
    @Test public void commandsRequireMatchingNativeDocumentWebViewAndActiveFrame() {
        JsonObject request = binding(URL);
        assertTrue(PageTools.matchesPage(tab,frame,URL,request));
        for (String key : List.of("viewportRevision","documentRevision","expectedUrl","tabId")) {
            JsonObject bad = request.deepCopy(); bad.remove(key); assertFalse(PageTools.matchesPage(tab,frame,URL,bad));
            bad.addProperty(key,0.5); assertFalse(PageTools.matchesPage(tab,frame,URL,bad));
            bad.addProperty(key,"2"); assertFalse(PageTools.matchesPage(tab,frame,URL,bad));
        }
        assertFalse(PageTools.matchesPage(tab,frame,null,request));
        assertFalse(PageTools.matchesPage(tab,frame,URL + "other",request));
        tab.loading = true; assertFalse(PageTools.matchesPage(tab,frame,URL,request)); tab.loading = false;
        tab.error = "error"; assertFalse(PageTools.matchesPage(tab,frame,URL,request)); tab.error = "";
        tab.documentRevision++; assertFalse(PageTools.matchesPage(tab,frame,URL,request));
        request.addProperty("documentRevision",tab.documentRevision);
        assertTrue(PageTools.matchesPage(tab,frame,URL,request));
        frame.invalidate(); frame.invalidate(); assertFalse(PageTools.matchesPage(tab,frame,URL,request));
        for (String url : List.of(SessionState.HOME,"file:///private/","javascript:void(0)","https://user@example.com/","https://appassets.androidplatform.net/"))
            assertFalse(PageTools.matchesPage(tab,frame,url,binding(url)));
    }
    @Test public void copyingOrSharingUsesOnlyTheValidatedRegularPage() {
        JsonObject request = binding(URL); request.addProperty("url","https://other.example/");
        assertTrue(PageTools.matchesPage(tab,frame,URL,request)); assertEquals(URL,PageTools.shareableLink(tab));
        tab.isPrivate = true; assertTrue(PageTools.matchesPage(tab,frame,URL,request));
        assertThrows(IllegalStateException.class,() -> PageTools.shareableLink(tab));
    }
    @Test public void desktopAgentKeepsTheEngineMajorButNotMobileDeviceData() {
        String ua = PageTools.desktopAgent("Mozilla/5.0 (Linux; Android 15; Pixel) Chrome/130.0.0.0 Mobile Safari/537.36");
        assertFalse(ua.contains("Mobile")); assertFalse(ua.contains("Android")); assertFalse(ua.contains("Pixel"));
        assertTrue(ua.contains("Chrome/130.")); assertTrue(ua.contains("x86_64"));
    }
    @Test public void zoomKeysAreExactHostsAndNeverMixPrivacyGroups() {
        PageTools.SiteZoom zoom = new PageTools.SiteZoom();
        zoom.set(URL,false,new JsonPrimitive(130));
        assertEquals(130,zoom.get("http://NEWS.EXAMPLE.COM:8888/other",false));
        assertEquals(100,zoom.get("https://example.com/",false)); assertEquals(100,zoom.get("https://api.news.example.com/",false));
        assertEquals(100,zoom.get(URL,true));
        zoom.set(URL,true,new JsonPrimitive(70)); zoom.set("https://private.example/",true,new JsonPrimitive(80));
        assertEquals(70,zoom.get(URL,true)); assertEquals(130,zoom.get(URL,false));
        assertEquals("{\"news.example.com\":130}",zoom.encode());
        zoom.clearPrivate(); assertEquals(100,zoom.get(URL,true)); assertEquals(130,zoom.get(URL,false));
        zoom.set(URL,false,new JsonPrimitive(100)); assertEquals("{}",zoom.encode());
    }
    @Test public void zoomValuesAreStrictAndMalformedPreferencesAreIgnored() {
        PageTools.SiteZoom zoom = new PageTools.SiteZoom();
        zoom.restore("{\"news.example.com\":50,\"bad.example\":\"200\",\"name/x\":150,\"ok.example\":200,\"appassets.androidplatform.net\":180}");
        assertEquals(50,zoom.get(URL,false)); assertEquals(200,zoom.get("https://ok.example/",false));
        assertEquals(2,JsonParser.parseString(zoom.encode()).getAsJsonObject().size());
        for (String raw : List.of("false","null","49","55","201","210","100.5","1234567890123456789","\"100\"","[]","{}"))
            assertThrows(IllegalArgumentException.class,() -> zoom.set(URL,false,JsonParser.parseString(raw)));
        assertThrows(IllegalArgumentException.class,() -> zoom.set(SessionState.HOME,false,new JsonPrimitive(130)));
        assertEquals(50,zoom.get(URL,false));
    }
    @Test public void zoomCapacityKeepsTheMostRecentlySetAcrossRestart() {
        PageTools.SiteZoom zoom = new PageTools.SiteZoom();
        for (int i = 0; i < PageTools.SiteZoom.LIMIT; i++) zoom.set("https://s" + i + ".example/",false,new JsonPrimitive(110));
        zoom.set("https://s0.example/",false,new JsonPrimitive(120));
        PageTools.SiteZoom restored = new PageTools.SiteZoom(); restored.restore(zoom.encode());
        restored.set(URL,false,new JsonPrimitive(80));
        assertEquals(PageTools.SiteZoom.LIMIT,JsonParser.parseString(restored.encode()).getAsJsonObject().size());
        assertEquals(120,restored.get("https://s0.example/",false)); assertEquals(100,restored.get("https://s1.example/",false));
        assertEquals(80,restored.get(URL,false));
    }

    private final List<String> events = new ArrayList<>();
    private final PageFind find = new PageFind() {
        @Override void start(String query) { events.add("start:" + query); }
        @Override void advance(boolean forward) { events.add(forward ? "next" : "previous"); }
        @Override void result(String token, int active, int total) { events.add(token + ":" + active + "/" + total); }
    };
    private JsonObject query(String token, String query, String direction) {
        JsonObject data = new JsonObject(); data.addProperty("token",token); data.addProperty("query",query); data.addProperty("direction",direction);
        return data;
    }
    @Test public void overlappingNativeSearchesAreSerializedAndObsoleteCountsDiscarded() {
        find.submit(query("a","first","start")); find.received(0,1,false);
        find.submit(query("b","second","start")); find.submit(query("c-3","final","start"));
        find.submit(query("c-3","final","next")); find.submit(query("c-3","final","previous"));
        assertEquals(List.of("start:first"),events);
        find.received(0,7,true); assertEquals(List.of("start:first","start:final"),events);
        find.received(0,4,true); find.received(1,4,true); find.received(0,4,true);
        assertEquals(List.of("start:first","start:final","c-3:1/4","next","c-3:2/4","previous","c-3:1/4"),events);
        assertFalse(find.matches("a")); assertTrue(find.matches("c-3"));
        find.submit(query("d","last","start")); find.cancel(); find.received(0,3,true);
        assertFalse(find.matches("d")); assertEquals("start:last",events.get(events.size()-1));
    }
    @Test public void findRejectsInvalidOrStaleRequestsAndRepresentsZeroResults() {
        for (String token : List.of("","a b","x_y","x/","x".repeat(65)))
            assertThrows(IllegalArgumentException.class,() -> find.submit(query(token,"q","start")));
        for (String q : List.of("","a".repeat(201))) assertThrows(IllegalArgumentException.class,() -> find.submit(query("t",q,"start")));
        assertThrows(IllegalArgumentException.class,() -> find.submit(query("t","q","prev")));
        String id = "z".repeat(64), q = "x".repeat(200);
        find.submit(query(id,q,"start")); find.received(-1,0,true);
        assertThrows(IllegalStateException.class,() -> find.submit(query("stale",q,"next")));
        assertThrows(IllegalStateException.class,() -> find.submit(query(id,"changed","next")));
        find.submit(query(id,q,"next"));
        assertEquals(List.of("start:" + q,id + ":0/0",id + ":0/0"),events);
    }
}
