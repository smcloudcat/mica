package cn.czzu.mica;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class SessionStateTest {
    private static final Gson JSON = new Gson();
    private static final String FIRST = "ba68e6b1-aa68-48c0-965c-8ab151b34d9c";
    private static final String SECOND = "e37291d7-1361-4ef8-8d83-a8a21f9d3128";
    private static final String THIRD = "b603eaed-2946-457d-a8b8-4300915df522";
    private static JsonObject tab(String id, String url, String title) {
        JsonObject tab = new JsonObject(); tab.addProperty("id",id); tab.addProperty("url",url); tab.addProperty("title",title); return tab;
    }
    private static String v2(String activeId, JsonArray tabs) {
        JsonObject root = new JsonObject(); root.addProperty("schemaVersion",2); root.addProperty("activeId",activeId); root.add("tabs",tabs); return JSON.toJson(root);
    }
    private static SessionState.State decodeTabs(String activeId, JsonObject... values) {
        JsonArray tabs = new JsonArray(); for (JsonObject value : values) tabs.add(value); return SessionState.decode(v2(activeId,tabs));
    }

    @Test public void v2RoundTripPreservesHomeIdsActiveAndDuplicateUrlsInOrder() {
        List<SessionState.Entry> tabs = List.of(new SessionState.Entry(FIRST,"https://example.com/a","First"),
            new SessionState.Entry(SECOND,SessionState.HOME,"新标签页"),new SessionState.Entry(THIRD,"https://example.com/a","Second copy"));
        String raw = SessionState.encode(tabs,SECOND);
        JsonObject stored = JSON.fromJson(raw,JsonObject.class);
        assertEquals(2,stored.get("schemaVersion").getAsInt());
        SessionState.State state = SessionState.decode(raw);
        assertEquals(SECOND,state.activeId); assertEquals(3,state.tabs.size());
        for (int i = 0; i < tabs.size(); i++) {
            assertEquals(tabs.get(i).id,state.tabs.get(i).id); assertEquals(tabs.get(i).url,state.tabs.get(i).url); assertEquals(tabs.get(i).title,state.tabs.get(i).title);
        }
        assertEquals(raw,SessionState.encode(state.tabs,state.activeId));
    }
    @Test public void optionalPinIsStrictStableAndKeepsSelectedId() {
        JsonObject home = tab(FIRST,SessionState.HOME,"New"); home.addProperty("pinned","true");
        JsonObject pinned = tab(SECOND,"https://example.com/","Pinned"); pinned.addProperty("pinned",true);
        JsonObject number = tab(THIRD,"https://example.com/","Number"); number.addProperty("pinned",1);
        JsonObject another = tab(UUID.randomUUID().toString(),SessionState.HOME,"Pinned home"); another.addProperty("pinned",true);
        SessionState.State state = decodeTabs(FIRST,home,pinned,number,another);
        assertEquals(FIRST,state.activeId);
        assertEquals(SECOND,state.tabs.get(0).id); assertTrue(state.tabs.get(0).pinned);
        assertEquals(SessionState.HOME,state.tabs.get(1).url); assertTrue(state.tabs.get(1).pinned);
        assertEquals(FIRST,state.tabs.get(2).id); assertFalse(state.tabs.get(2).pinned);
        assertEquals(THIRD,state.tabs.get(3).id); assertFalse(state.tabs.get(3).pinned);
        String raw = SessionState.encode(List.of(state.tabs.get(2),state.tabs.get(0),state.tabs.get(3),state.tabs.get(1)),FIRST);
        JsonObject saved = JSON.fromJson(raw,JsonObject.class);
        assertEquals(2,saved.get("schemaVersion").getAsInt());
        assertTrue(saved.getAsJsonArray("tabs").get(0).getAsJsonObject().get("pinned").getAsBoolean());
        assertFalse(saved.getAsJsonArray("tabs").get(2).getAsJsonObject().has("pinned"));
        assertEquals(raw,SessionState.encode(state.tabs,FIRST));
        assertEquals(FIRST,SessionState.decode(raw).activeId);
        assertFalse(SessionState.decode("[{\"url\":\"https://a.example/\",\"pinned\":true}]").tabs.get(0).pinned);
        assertTrue(SessionState.decode(SessionState.encode(List.of(new SessionState.Entry(FIRST,"https://private.example/","Private",true,true)),FIRST)).tabs.isEmpty());
    }
    @Test public void legacyMigratesHttpOnlyWithoutInventingHomeOrOldIdentity() {
        JsonArray tabs = new JsonArray();
        tabs.add(tab(FIRST,"https://example.com/a","First copy")); tabs.add(tab(SECOND,"https://example.com/a","Second copy"));
        tabs.add(tab(THIRD,SessionState.HOME,"Was never stored")); tabs.add(tab(FIRST,"file:///private/file","no"));
        SessionState.State state = SessionState.decode(JSON.toJson(tabs));
        assertEquals(2,state.tabs.size()); assertEquals(state.tabs.get(0).id,state.activeId);
        assertTrue(SessionState.validId(state.tabs.get(0).id)); assertTrue(SessionState.validId(state.tabs.get(1).id));
        assertNotEquals(FIRST,state.tabs.get(0).id); assertNotEquals(SECOND,state.tabs.get(1).id);
        assertNotEquals(state.tabs.get(0).id,state.tabs.get(1).id);
        assertEquals("First copy",state.tabs.get(0).title); assertEquals("Second copy",state.tabs.get(1).title);
        assertEquals(state.tabs.get(0).url,state.tabs.get(1).url);
        SessionState.State migrated = SessionState.decode(SessionState.encode(state.tabs,state.activeId));
        assertEquals(state.activeId,migrated.activeId); assertEquals(state.tabs.get(1).id,migrated.tabs.get(1).id);
    }
    @Test public void legacyWithoutTabsDoesNotSynthesizeHomeOrActive() {
        SessionState.State state = SessionState.decode("[]"); assertTrue(state.tabs.isEmpty()); assertEquals("",state.activeId);
    }
    @Test public void malformedTopLevelAndUnknownSchemaFailClosed() {
        for (String raw : new String[]{null,"","null","true","12","\"tabs\"","{}","[] trailing","[] []","[", "{/*comment*/}",
            "{schemaVersion:2,tabs:[]}","{\"schemaVersion\":1,\"tabs\":[]}","{\"schemaVersion\":3,\"tabs\":[]}",
            "{\"schemaVersion\":\"2\",\"tabs\":[]}","{\"schemaVersion\":2.5,\"tabs\":[]}","{\"schemaVersion\":2,\"tabs\":{}}",
            " ".repeat(3 * 1024 * 1024 + 1)}) {
            SessionState.State state = SessionState.decode(raw); assertTrue(String.valueOf(raw),state.tabs.isEmpty()); assertEquals("",state.activeId);
        }
    }
    @Test public void skipsBadIdsTypesAndDuplicateIdsButDoesNotDeduplicateUrl() {
        JsonArray tabs = new JsonArray(); tabs.add(false); tabs.add("no"); tabs.add(new JsonObject());
        for (String id : new String[]{"", "1-1-4-8-1", FIRST.toUpperCase(java.util.Locale.ROOT),FIRST.replace("-48c0-","-18c0-"),FIRST.replace("-965c-","-765c-")}) tabs.add(tab(id,"https://example.com/","bad"));
        JsonObject wrongUrl = tab(THIRD,"https://example.com/","bad"); wrongUrl.addProperty("url",42); tabs.add(wrongUrl);
        tabs.add(tab(FIRST,"https://example.com/","First")); tabs.add(tab(FIRST,"https://other.example/","Duplicate id"));
        tabs.add(tab(SECOND,"https://example.com/","Second"));
        SessionState.State state = SessionState.decode(v2(SECOND,tabs));
        assertEquals(2,state.tabs.size()); assertEquals(SECOND,state.activeId);
        assertEquals("First",state.tabs.get(0).title); assertEquals("Second",state.tabs.get(1).title);
        assertEquals(state.tabs.get(0).url,state.tabs.get(1).url);
    }
    @Test public void missingOrRejectedActiveFallsBackOnlyToAnAcceptedTab() {
        SessionState.State state = decodeTabs(THIRD,tab(FIRST,"javascript:alert(1)","bad"),tab(SECOND,SessionState.HOME,"ignored"));
        assertEquals(1,state.tabs.size()); assertEquals(SECOND,state.activeId); assertEquals("新标签页",state.tabs.get(0).title);
        assertEquals("",decodeTabs(FIRST,tab(FIRST,"https://appassets.androidplatform.net/assets/web/index.html","bad")).activeId);
    }
    @Test public void urlValidationRejectsPrivilegedSchemesAndMalformedAddresses() {
        for (String url : new String[]{null,"","file:///etc/passwd","content://media/test","javascript:alert(1)","about:blank","mica://other","ftp://example.com/",
            "https://appassets.androidplatform.net/assets/web/index.html","http://APPASSETS.ANDROIDPLATFORM.NET.:80/","https://sub.appassets.androidplatform.net/",
            "https://user@example.com/","https://@example.com/","https:///missing-host","https://example.com/a b"," https://example.com/","https://example.com/ ",
            "https://example.com/a\nb","https://example.com/\u0000","https://example.com\\@other.example/","https://example.com:65536/"}) assertFalse(String.valueOf(url),SessionState.webUrl(url));
        assertTrue(SessionState.validUrl(SessionState.HOME)); assertFalse(SessionState.webUrl(SessionState.HOME));
    }
    @Test public void ordinaryPrivateAndLocalBrowsingUrlsAreNotFilteredAsSubscriptions() {
        for (String url : new String[]{"http://192.168.1.1/","https://10.0.0.1:8443/admin","http://172.16.0.1/","http://localhost/","http://127.0.0.1/",
            "http://[::1]/","http://[fc00::1]/","http://router/","http://printer.local/","https://EXAMPLE.COM:443/a?x=1#part"}) {
            assertTrue(url,SessionState.webUrl(url));
            SessionState.State state = decodeTabs(FIRST,tab(FIRST,url,"Local")); assertEquals(url,state.tabs.get(0).url);
        }
    }
    @Test public void urlAndTitleBoundsAreExactAndTitlesRemoveControls() {
        String prefix = "https://example.com/", exact = prefix + "x".repeat(SessionState.URL_LIMIT - prefix.length());
        assertTrue(SessionState.webUrl(exact)); assertFalse(SessionState.webUrl(exact + "x"));
        SessionState.State state = decodeTabs(FIRST,tab(FIRST,exact,"t".repeat(161)));
        assertEquals(160,state.tabs.get(0).title.length()); assertEquals(exact,state.tabs.get(0).url);
        assertEquals("a b c",SessionState.cleanTitle("a\u0000b\u0085c","https://example.com/"));
        assertEquals("example.com",SessionState.cleanTitle(" \n", "https://example.com/path"));
        assertEquals(159,SessionState.cleanTitle("x".repeat(159) + "\ud83d\ude00","https://example.com/").length());
        JsonObject wrongTitle = tab(SECOND,"https://example.org/","unused"); wrongTitle.addProperty("title",false);
        assertEquals("example.org",decodeTabs(SECOND,wrongTitle).tabs.get(0).title);
    }
    @Test public void supportsFortyTabsIncludingHomesAndTruncatesLaterEntries() {
        List<SessionState.Entry> source = new ArrayList<>(); JsonArray raw = new JsonArray(); Set<String> expected = new HashSet<>();
        for (int i = 0; i < 43; i++) {
            String id = UUID.randomUUID().toString(), url = i % 2 == 0 ? SessionState.HOME : "https://example.com/" + i;
            source.add(new SessionState.Entry(id,url,"Tab " + i)); raw.add(tab(id,url,"Tab " + i)); if (i < 40) expected.add(id);
        }
        SessionState.State state = SessionState.decode(v2(source.get(39).id,raw));
        assertEquals(40,state.tabs.size()); assertEquals(source.get(39).id,state.activeId);
        assertEquals(40,new HashSet<>(state.tabs.stream().map(tab -> tab.id).collect(java.util.stream.Collectors.toList())).size());
        for (int i = 0; i < 40; i++) { assertEquals(source.get(i).id,state.tabs.get(i).id); assertEquals(source.get(i).url,state.tabs.get(i).url); assertTrue(expected.contains(state.tabs.get(i).id)); }
        SessionState.State encoded = SessionState.decode(SessionState.encode(source,source.get(42).id));
        assertEquals(40,encoded.tabs.size()); assertEquals(source.get(0).id,encoded.activeId);
    }
    @Test public void serializationAlsoSkipsInvalidEntriesAndReturnsImmutableState() {
        List<SessionState.Entry> source = new ArrayList<>(); source.add(null);
        source.add(new SessionState.Entry(FIRST,"file:///private/file","bad"));
        source.add(new SessionState.Entry(FIRST,"https://example.com/","One"));
        source.add(new SessionState.Entry(FIRST,"https://example.org/","duplicate"));
        source.add(new SessionState.Entry("not-an-id",SessionState.HOME,"bad"));
        source.add(new SessionState.Entry(SECOND,SessionState.HOME,"ignored"));
        SessionState.State state = SessionState.decode(SessionState.encode(source,SECOND));
        assertEquals(2,state.tabs.size()); assertEquals(SECOND,state.activeId); assertEquals("One",state.tabs.get(0).title);
        assertThrows(UnsupportedOperationException.class,() -> state.tabs.clear());
    }
}
