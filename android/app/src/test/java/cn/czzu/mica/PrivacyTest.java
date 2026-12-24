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
    @Test public void builtInRulesLoadBeyondTheCustomLimit() throws Exception {
        AdBlock f = rules();
        int builtIn = (Integer) f.snapshot().get("builtIn");
        assertTrue(builtIn > 10000);
        assertTrue(f.blocks("site.example","googlesyndication.com",false,""));
        assertTrue(f.blocks("site.example","gdt.qq.com",false,""));
        assertTrue(f.blocks("site.example","pos.baidu.com",false,""));
        assertTrue(f.blocks("site.example","googletagmanager.com",false,""));
        JsonObject many = policy();
        for (int i = 0; i < 257; i++) many.getAsJsonArray("custom").add("a" + i + ".example");
        assertThrows(IllegalArgumentException.class, () -> f.updated(many));
    }
    @Test public void invalidBuiltInRulesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> AdBlock.defaults(new java.io.StringReader("[\"ok.example\",\"*.bad.example\"]")));
        assertThrows(IllegalArgumentException.class, () -> AdBlock.defaults(new java.io.StringReader("{\"a\":1}")));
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
    @Test public void lateViewportIsIgnoredEvenAfterReturningToTheSameNormalTab() {
        MainActivity.ViewportState state = new MainActivity.ViewportState();
        JsonObject bounds = new JsonObject();
        bounds.addProperty("tabId", "normal");
        assertFalse(state.matches(bounds, "normal"));
        bounds.addProperty("viewportRevision", state.revision);
        assertTrue(state.matches(bounds, "normal"));
        assertFalse(state.matches(bounds, "other"));
        state.invalidate(); // enter private
        state.invalidate(); // return to normal, before the UI saw the private snapshot
        assertFalse(state.matches(bounds, "normal"));
        bounds.addProperty("viewportRevision", Long.toString(state.revision));
        assertFalse(state.matches(bounds, "normal"));
        bounds.addProperty("viewportRevision", state.revision);
        assertTrue(state.matches(bounds, "normal"));
    }
    @Test public void protectionWaitsForAcknowledgementAndTheMatchingNormalFrame() {
        MainActivity.ViewportState state = new MainActivity.ViewportState();
        assertFalse(state.acknowledge(true, false));
        state.protectedWindow = true;
        state.invalidate();
        assertFalse(state.acknowledge(true, true));
        assertFalse(state.acknowledge(false, false));
        assertFalse(state.canReveal(state.revision, true, false));
        assertTrue(state.acknowledge(true, false));
        assertFalse(state.acknowledge(true, false));
        long first = state.revision;
        assertFalse(state.canReveal(first, false, false));
        assertFalse(state.canReveal(first, true, true));
        state.invalidate(); // reopen and close a different private group
        state.invalidate();
        assertFalse(state.canReveal(first, true, false));
        assertTrue(state.acknowledge(true, false));
        assertFalse(state.canReveal(first, true, false));
        assertTrue(state.canReveal(state.revision, true, false));
        state.protectedWindow = false;
        assertFalse(state.canReveal(state.revision, true, false));
    }
    @Test public void backgroundingInvalidatesPendingVisualCallbacksUntilResume() {
        MainActivity.ViewportState state = new MainActivity.ViewportState();
        state.protectedWindow = true;
        assertTrue(state.acknowledge(true, false));
        long previous = state.revision;
        state.invalidate();
        assertFalse(state.acknowledge(false, false));
        state.invalidate();
        assertFalse(state.canReveal(previous, true, false));
        assertFalse(state.canReveal(state.revision, true, false));
        assertTrue(state.acknowledge(true, false));
        assertTrue(state.canReveal(state.revision, true, false));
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
