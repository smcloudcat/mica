package cn.czzu.mica;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class PrivacyTest {
    private AdBlock rules() throws Exception {
        try (InputStreamReader reader = new InputStreamReader(getClass().getResourceAsStream("/ad-domains.json"), StandardCharsets.UTF_8)) {
            return AdBlock.defaults(reader);
        }
    }
    private JsonObject policy() {
        return JsonParser.parseString("{\"enabled\":true,\"custom\":[\"Ads.Example.\",\"ads.example\"],\"allow\":[\"News.Example\"]}").getAsJsonObject();
    }
    @Test public void blocksOnlyMatchingSubresources() throws Exception {
        AdBlock f = rules();
        assertTrue(f.blocks("site.example","Cdn.DOUBLECLICK.net.",false,""));
        assertFalse(f.blocks("site.example","notdoubleclick.net",false,""));
        assertFalse(f.blocks("site.example","doubleclick.net.example",false,""));
        assertFalse(f.blocks("site.example","doubleclick.net",true,""));
        assertTrue(f.blocks(null,"cpro.baidu.com",false,""));
    }
    @Test public void exceptionsApplyOnlyToExactTopLevelSites() throws Exception {
        AdBlock f = rules().updated(policy());
        assertEquals(List.of("ads.example"),f.snapshot().get("custom"));
        assertTrue(f.blocks("www.news.example","s.ads.example",false,""));
        assertFalse(f.blocks("news.example.","doubleclick.net",false,""));
        assertFalse(f.blocks("site.example","ads.example",false,"site.example"));
        assertTrue(f.blocks("other.example","ads.example",false,"site.example"));
        assertTrue(f.blocks("","ads.example",false,""));
        JsonObject off = policy(); off.addProperty("enabled",false);
        assertFalse(f.updated(off).blocks("site.example","ads.example",false,""));
        assertTrue(f.blocks("site.example","ads.example",false,""));
    }
    @Test public void invalidOrUnboundedInputCannotReplaceValidPolicy() throws Exception {
        AdBlock f = rules();
        for (String entry : List.of("", "com", "a..b", "a.test..", "a.test:443", "*.example.com", "a.test/a", "-a.test", "a-.test", "https://a.test", "1.2.3.4", "x.test\n", "a".repeat(64)+".com")) {
            JsonObject obj = policy(); obj.getAsJsonArray("custom").add(entry);
            assertThrows(IllegalArgumentException.class, () -> f.updated(obj));
        }
        JsonObject invalid = policy(); invalid.addProperty("enabled","false");
        assertThrows(IllegalArgumentException.class, () -> f.updated(invalid));
        JsonObject many = policy(); for (int i=0;i<256;i++) many.getAsJsonArray("allow").add("a.example");
        assertThrows(IllegalArgumentException.class, () -> f.updated(many));
    }
    @Test public void cleanupOnlyTargetsDedicatedProfileNames() {
        assertTrue(PrivateSession.owned("mica_private_" + "a".repeat(32)));
        for (String name : List.of("Default", "", "mica_private_work", "mica_private_" + "a".repeat(33), "normal_mica_private_" + "a".repeat(32)))
            assertFalse(PrivateSession.owned(name));
        assertFalse(PrivateSession.owned(null));
    }
    @Test public void privateDataNeverEntersSessionOrLegacyRestore() {
        String id = UUID.randomUUID().toString(), normal = UUID.randomUUID().toString();
        SessionState.Entry secret = new SessionState.Entry(id,"https://private.example/","Private",true);
        SessionState.Entry home = new SessionState.Entry(normal,SessionState.HOME,"New");
        String result = SessionState.encode(List.of(secret, home), id);
        assertFalse(result.contains(id)); assertFalse(result.contains("private.example"));
        assertEquals(normal,SessionState.decode(result).activeId);
        assertEquals(0,SessionState.decode(SessionState.encode(List.of(secret),id)).tabs.size());
        assertEquals(0,SessionState.decode("[{\"url\":\"https://private.example/\",\"isPrivate\":true}]").tabs.size());
    }
}
