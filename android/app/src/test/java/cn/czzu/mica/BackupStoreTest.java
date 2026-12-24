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
        assertEquals("https://mica.example/docs",plain.getAsJsonArray("bookmarks").get(0).getAsJsonObject().get("url").getAsString());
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
        assertEquals(1,merged.getAsJsonArray("bookmarks").size());
        assertEquals(0,merged.getAsJsonObject("added").get("bookmarks").getAsInt());
        assertEquals(1,merged.getAsJsonObject("skipped").get("bookmarks").getAsInt());
        assertTrue(merged.get("settingsRestored").getAsBoolean());
    }

    @Test public void encryptsContainerReadableByNode() throws Exception {
        String plain = "{\"format\":\"mica-backup-v2\",\"exported\":1798113600000,\"bookmarks\":[],\"history\":[],\"searchQueries\":[],\"credentials\":[],\"scripts\":[],\"settings\":{},\"startSettings\":null}";
        String container = BackupCrypto.encrypt(plain,"backup-passphrase");
        assertEquals(plain,BackupCrypto.decrypt(container,"backup-passphrase"));
        byte[] bytes = container.getBytes(StandardCharsets.UTF_8);
        assertTrue(bytes.length > 100 && bytes.length < 8192);
    }
}
