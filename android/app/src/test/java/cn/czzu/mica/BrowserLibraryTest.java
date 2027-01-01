package cn.czzu.mica;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class BrowserLibraryTest {
    @Test public void moveAndFailureCodesPreserveWholeBatch() {
        JsonArray urls = new JsonArray(); urls.add("https://old.example/");
        List<Map<String,Object>> moved = BrowserLibrary.moveByUrls(existing,urls," Work ");
        assertEquals("Work",moved.get(0).get("folder")); assertFalse(old.containsKey("folder"));
        assertFalse(BrowserLibrary.moveByUrls(moved,urls,"").get(0).containsKey("folder"));
        urls.add("https://missing.example/");
        assertEquals(ActionErrors.Code.STALE_DOCUMENT,ActionErrors.classify(assertThrows(IllegalArgumentException.class,
            () -> BrowserLibrary.moveByUrls(existing,urls,"Work"))));
        assertEquals(1,existing.size());
    }
    @Test public void failedBookmarkPersistenceRestoresPreviousPreferenceAndReportsOriginalCode() {
        java.util.ArrayList<String> writes = new java.util.ArrayList<>();
        ActionErrors.Failure failure = assertThrows(ActionErrors.Failure.class,() -> BrowserLibrary.persist("old","new",value -> {
            writes.add(value); if (value.equals("new")) throw new SecurityException("PRIVATE path"); return true;
        }));
        assertEquals(ActionErrors.Code.PERMISSION_DENIED,failure.code); assertEquals(List.of("new","old"),writes);
        assertEquals(ActionErrors.Code.ROLLBACK_FAILED,assertThrows(ActionErrors.Failure.class,
            () -> BrowserLibrary.persist("old","new",value -> false)).code);
        assertEquals(ActionErrors.Code.SAVE_FAILED,assertThrows(ActionErrors.Failure.class,
            () -> BrowserLibrary.persist("old","new",value -> value.equals("old"))).code);
    }
    private final Map<String,Object> old = BrowserLibrary.record("https://old.example/","旧收藏",123L,"");
    private final List<Map<String,Object>> existing = List.of(old);
    private JsonObject row(String url) {
        JsonObject row = new JsonObject();
        row.addProperty("url",url); row.addProperty("title","  中文标题  ");
        row.addProperty("folder","  学习  "); row.addProperty("time",456);
        return row;
    }
    private JsonArray array(JsonObject... rows) {
        JsonArray out = new JsonArray();
        for (JsonObject row : rows) out.add(row);
        return out;
    }
    @Test public void optionalFolderDoesNotRewriteLegacyBookmarks() {
        assertFalse(old.containsKey("folder"));
        assertEquals("",BrowserLibrary.restoredFolder(new JsonObject()));
        JsonObject update = row((String)old.get("url"));
        Map<String,Object> edited = BrowserLibrary.edit(existing,update).get(0);
        assertEquals(123L,edited.get("time")); assertEquals("学习",edited.get("folder"));
        assertEquals("中文标题",edited.get("title")); assertEquals("旧收藏",old.get("title"));
        update.addProperty("folder", "");
        assertFalse(BrowserLibrary.edit(List.of(edited),update).get(0).containsKey("folder"));
        update.addProperty("title", "");
        assertThrows(IllegalArgumentException.class, () -> BrowserLibrary.edit(existing,update));
    }
    @Test public void portableBackupOnlyContainsBookmarksAndKeepsFolderAndTime() {
        JsonObject addition = row("https://new.example/notes?x=1&b=2");
        addition.addProperty("ignored",true);
        List<Map<String,Object>> next = BrowserLibrary.merge(existing,array(addition));
        JsonObject document = JsonParser.parseString(new String(BrowserLibrary.backup(next),StandardCharsets.UTF_8)).getAsJsonObject();
        assertEquals("mica-bookmarks-v1",document.get("format").getAsString());
        assertEquals(2,document.size()); assertFalse(next.get(1).containsKey("ignored"));
        assertEquals(next,BrowserLibrary.merge(List.of(),document.get("bookmarks")));
        assertEquals("学习",BrowserLibrary.restoredFolder(document.getAsJsonArray("bookmarks").get(1).getAsJsonObject()));
    }
    @Test public void invalidOrDuplicateRecordsRejectTheEntireBatch() {
        JsonObject good = row("https://new.example/");
        for (String url : List.of("file:///path","javascript:void(0)","https://user@site.example/","https://appassets.androidplatform.net/","https://old.example","https://NEW.example/","https://a.example/\\b")) {
            assertThrows(IllegalArgumentException.class, () -> BrowserLibrary.merge(existing,array(good,row(url))));
        }
        good.addProperty("folder", "x".repeat(41));
        assertThrows(IllegalArgumentException.class, () -> BrowserLibrary.merge(existing,array(good)));
        assertEquals("",BrowserLibrary.restoredFolder(good));
        assertEquals(1,existing.size());
    }
    @Test public void importCapacityAndSizeAreEnforced() {
        JsonArray large = new JsonArray();
        for (int i=0;i<2000;i++) large.add(row("https://test.example/"+i));
        assertThrows(IllegalArgumentException.class, () -> BrowserLibrary.merge(existing,large));
        Map<String,Object> longRow = BrowserLibrary.record("https://site.example/" + "x".repeat(6000),"Test",1L,"");
        assertThrows(IllegalArgumentException.class, () -> BrowserLibrary.backup(java.util.Collections.nCopies(400,longRow)));
    }
    @Test public void staleRevisionAndMalformedSelectionsCannotDeleteAnything() {
        JsonObject payload = new JsonObject(); payload.addProperty("revision",5);
        BrowserLibrary.checkRevision(payload,5);
        assertThrows(IllegalStateException.class, () -> BrowserLibrary.checkRevision(payload,6));
        payload.addProperty("revision","5");
        assertThrows(IllegalArgumentException.class, () -> BrowserLibrary.checkRevision(payload,5));
        for (String input : List.of("[0,0]","[-1]","[1]","[0.5]","[true]","[\"0\"]","[]","null"))
            assertThrows(IllegalArgumentException.class, () -> BrowserLibrary.removeRows(existing,JsonParser.parseString(input)));
        assertEquals(1,existing.size());
    }
    @Test public void bookmarkSelectionValidatesEveryUrlBeforeDeletingAcrossPages() {
        List<Map<String,Object>> rows = new java.util.ArrayList<>();
        for (int i=0;i<61;i++) rows.add(BrowserLibrary.record("https://site.example/#"+i,"Chapter",i+1,""));
        JsonArray selection = new JsonArray(); selection.add("https://site.example/#60"); selection.add("https://site.example/#0");
        assertEquals(rows.subList(1,60),BrowserLibrary.removeByUrls(rows,selection));
        for (String invalid : List.of("[]","null","[true]","[\"https://site.example/#0\",\"missing\"]","[\"https://site.example/#0\",\"https://site.example/#0\"]"))
            assertThrows(IllegalArgumentException.class, () -> BrowserLibrary.removeByUrls(rows,JsonParser.parseString(invalid)));
        assertEquals(61,rows.size());
    }
    @Test public void searchSelectionRejectsStaleOrInvalidIndicesWithoutPartialDeletion() {
        List<Map<String,Object>> rows = List.of(Map.of("text","a"),Map.of("text","b"),Map.of("text","c"));
        assertEquals(List.of(rows.get(1)),BrowserLibrary.removeQueries(rows,JsonParser.parseString("[2,0]")));
        assertEquals(BrowserLibrary.removeQuery(rows,JsonParser.parseString("1")),BrowserLibrary.removeQueries(rows,JsonParser.parseString("[1]")));
        for (String invalid : List.of("[]","null","[true]","[0,3]","[1,1]","[0,4294967296]"))
            assertThrows(IllegalArgumentException.class, () -> BrowserLibrary.removeQueries(rows,JsonParser.parseString(invalid)));
        assertEquals(3,rows.size());
    }
    @Test public void removeByOriginalIndexKeepsUnselectedHistoryInOrder() {
        Map<String,Object> a = BrowserLibrary.record("https://a.example/","A",111L,"");
        Map<String,Object> b = BrowserLibrary.record("https://b.example/","B",112L,"");
        List<Map<String,Object>> rows = List.of(a,old,b);
        assertEquals(List.of(old),BrowserLibrary.removeRows(rows,JsonParser.parseString("[2,0]")));
        assertEquals(List.of(a,b),BrowserLibrary.removeRows(rows,JsonParser.parseString("[1]")));
        assertEquals(3,rows.size());
    }
}
