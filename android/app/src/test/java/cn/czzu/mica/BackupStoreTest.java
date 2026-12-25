package cn.czzu.mica;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public class BackupStoreTest {
    private static final String NODE_CONTAINER = "{\"format\":\"mica-encrypted-backup-v1\",\"kdf\":\"PBKDF2-HMAC-SHA256\",\"iterations\":120000,\"salt\":\"Lb9UwrdhnIVfK4S0nzLytA==\",\"iv\":\"uCV5iEuqVtxbCCD/\",\"data\":\"1o2wJ5lQhdULF3nI4Ox5OxIcCk5e7yTUi8CqXl6f2tDLzMeSCDK44TgLLTIYC/jZxaItOnCe9805Vm5KZ/Br8/gC7FTvy3xzaKdauytU1IjUzIoQPfF2abzbdIlnQhbgqEnvOEpC3hK5q40Kmv4qoz/SxuyVm3ZU5qLY8xCU7ynXrJm1DKWNR9xwyouS9A2Oz5lenDVGt5PjmnZf+bIIkY1VAh8+1KfL4JhpEPDN7WfFbN7kb7RWj5rql8x5fEoU23NH94+0AgO6z8RVZRaMXWMYz3vCIGR5AX2JbTDuXjPIE2idMKL2zptjBcy84wJ8I567oXBwy4Lq7EWK4zQzfN76DxqpeG12UrAxGT5mpJcLk0DBA1zNlf5Zi6preyE8YtqIbTVed9OdqveybTHtUZmwUJ0z00XgDQmNqdgiteIP7nsVJh8AMtp1/6aNp72QPTPuRd7SOtgkVkaeKPfJklhlCTLAAe6ZBsQm6l/jX7Mvs0ttbMdw8ZybRTidg70wTY22bZNzBFAAwwbVR6eRKS/JSLy9RJVJbtTJzrsEfSf75AFK5g/Rm82xwbLR\"}";

    @Test public void decryptsNodeEncryptedContainerAndValidatesPassphrase() throws Exception {
        String plain = BackupCrypto.decrypt(NODE_CONTAINER,"backup-passphrase");
        assertTrue(plain.contains("Pass-123"));
        assertTrue(plain.contains("https://mica.example/docs"));
        JsonObject preview = BackupStore.parseBackup(NODE_CONTAINER,"backup-passphrase");
        assertTrue(preview.get("encrypted").getAsBoolean());
        assertEquals(1,preview.getAsJsonObject("counts").get("bookmarks").getAsInt());
        assertEquals(1,preview.getAsJsonObject("counts").get("credentials").getAsInt());
        assertEquals(1,preview.getAsJsonObject("data").getAsJsonArray("credentials").size());
        try { BackupStore.parseBackup(NODE_CONTAINER,"wrong-passphrase"); fail("wrong passphrase accepted"); }
        catch (IllegalArgumentException expected) {}
    }

    @Test public void plainBackupRejectsCredentialsAndMergeDeduplicates() {
        JsonObject doc = new JsonObject();
        doc.addProperty("format","mica-backup-v2"); doc.addProperty("exported",1798113600000L);
        JsonArray marks = new JsonArray();
        JsonObject row = new JsonObject(); row.addProperty("title","Docs"); row.addProperty("url","https://mica.example/docs#top"); row.addProperty("time",1798113600000L);
        marks.add(row); doc.add("bookmarks",marks);
        JsonObject settings = new JsonObject(); settings.addProperty("theme","dark"); settings.addProperty("webDebugging",true);
        doc.add("settings",settings);
        JsonObject plain = BackupStore.buildBackup(doc,false);
        assertEquals("https://mica.example/docs#top",plain.getAsJsonArray("bookmarks").get(0).getAsJsonObject().get("url").getAsString());
        assertEquals(1,plain.getAsJsonObject("settings").size());
        JsonObject parsed = BackupStore.parseBackup(SafeHttp.JSON.toJson(plain),null);
        assertFalse(parsed.get("encrypted").getAsBoolean());
        JsonObject crafted = new JsonObject(); crafted.addProperty("format","mica-backup-v2");
        JsonArray fakeCreds = new JsonArray(); fakeCreds.add(SafeHttp.JSON.toJsonTree(java.util.Map.of("id","credential-0001","url","https://mica.example/login","username","me","password","Pass-123","updated",1798113600000L)));
        crafted.add("credentials",fakeCreds);
        try { BackupStore.parseBackup(SafeHttp.JSON.toJson(crafted),null); fail("plaintext credentials accepted"); }
        catch (IllegalArgumentException expected) {}

        JsonObject current = new JsonObject();
        JsonArray existing = new JsonArray(); existing.add(SafeHttp.JSON.toJsonTree(java.util.Map.of("title","Old","url","https://mica.example/docs","time",1798113500000L)));
        current.add("bookmarks",existing); current.add("history",new JsonArray()); current.add("searchQueries",new JsonArray());
        current.add("credentials",new JsonArray()); current.add("scripts",new JsonArray());
        JsonObject merged = BackupStore.mergeBackup(current,plain,null);
        assertEquals(2,merged.getAsJsonArray("bookmarks").size());
        assertEquals(1,merged.getAsJsonObject("added").get("bookmarks").getAsInt());
        assertEquals(0,merged.getAsJsonObject("skipped").get("bookmarks").getAsInt());
        JsonObject repeated = BackupStore.mergeBackup(merged,plain,null);
        assertEquals(0,repeated.getAsJsonObject("added").get("bookmarks").getAsInt());
        assertEquals(1,repeated.getAsJsonObject("skipped").get("bookmarks").getAsInt());
        assertTrue(merged.get("settingsRestored").getAsBoolean());
    }

    @Test public void selectionDefersUntilForegroundAndConsumesOnlyOnce() {
        BackupStore.Selection selection = new BackupStore.Selection();
        final int[] calls = {0};
        selection.defer(() -> calls[0]++);
        selection.defer(() -> calls[0] += 100);
        selection.resume(false);
        assertEquals(0,calls[0]);
        selection.resume(true);
        selection.resume(true);
        assertEquals(1,calls[0]);
        String token = selection.stash("first",1000L);
        assertEquals("first",selection.take(token,false,1001L));
        assertEquals("first",selection.take(token,true,1002L));
        try { selection.take(token,false,1003L); fail("consumed token reused"); } catch (IllegalStateException expected) {}
        String expiring = selection.stash("second",2000L);
        try { selection.take(expiring,false,2000L + BackupStore.PENDING_MS); fail("expired token accepted"); } catch (IllegalStateException expected) {}
    }

    @Test public void fiveThousandHistoryAndSelectiveSettingsStayConsistent() {
        JsonObject settings = new JsonObject(); settings.addProperty("theme","dark");
        JsonArray allow = new JsonArray(); allow.add("example.org"); allow.add("docs.example.org"); settings.add("sleepAllow",allow);
        JsonObject doc = new JsonObject(); doc.addProperty("format","mica-backup-v2"); doc.add("settings",settings);
        JsonArray history = new JsonArray();
        long base = 1798113600000L;
        for (int i=0;i<5000;i++) { JsonObject row = new JsonObject(); row.addProperty("url","https://example.org/page#"+i); row.addProperty("time",base-i); history.add(row); }
        doc.add("history",history);
        JsonObject parsed = BackupStore.parseBackup(SafeHttp.JSON.toJson(BackupStore.buildBackup(doc,false)),null);
        JsonObject data = parsed.getAsJsonObject("data");
        assertEquals(5000,data.getAsJsonArray("history").size());
        assertEquals("https://example.org/page#4999",data.getAsJsonArray("history").get(4999).getAsJsonObject().get("url").getAsString());
        assertEquals(5000,BrowserLibrary.MAX_HISTORY);
        assertTrue(BackupStore.normalizeSettings(settings).get("sleepAllow") instanceof java.util.List<?>);

        JsonObject current = new JsonObject();
        current.add("bookmarks",new JsonArray()); current.add("history",new JsonArray()); current.add("searchQueries",new JsonArray());
        JsonArray settingsOnly = new JsonArray(); settingsOnly.add("settings");
        JsonObject merged = BackupStore.mergeBackup(current,data,settingsOnly);
        assertFalse(merged.has("history") && merged.get("history").isJsonArray());
        assertFalse(merged.getAsJsonObject("added").has("history"));
        assertTrue(merged.get("settingsRestored").getAsBoolean());
        assertEquals("dark",merged.getAsJsonObject("settings").get("theme").getAsString());
        assertTrue(merged.getAsJsonObject("settings").get("sleepAllow").isJsonArray());
    }

    @Test public void encryptedContainerLimitChecksTheFinalWrapper() throws Exception {
        int plainLimit = BackupStore.MAX_PLAIN_BYTES;
        assertThrows(IllegalArgumentException.class, () -> BackupStore.checkSize(plainLimit + 1,false));
        assertThrows(IllegalArgumentException.class, () -> BackupStore.checkSize(BackupStore.MAX_BACKUP_BYTES + 1,true));
        try { BackupStore.checkSize(plainLimit,false); } catch (IllegalArgumentException e) { fail("boundary rejected"); }
        assertTrue((int)Math.ceil((plainLimit + 16) * 4.0 / 3.0) + 180 > BackupStore.MAX_BACKUP_BYTES);
    }

    @Test public void encryptsContainerReadableByNode() throws Exception {
        String plain = "{\"format\":\"mica-backup-v2\",\"exported\":1798113600000,\"bookmarks\":[],\"history\":[],\"searchQueries\":[],\"credentials\":[],\"scripts\":[],\"settings\":{},\"startSettings\":null}";
        String container = BackupCrypto.encrypt(plain,"backup-passphrase");
        assertEquals(plain,BackupCrypto.decrypt(container,"backup-passphrase"));
        byte[] bytes = container.getBytes(StandardCharsets.UTF_8);
        assertTrue(bytes.length > 100 && bytes.length < 8192);
    }
}
