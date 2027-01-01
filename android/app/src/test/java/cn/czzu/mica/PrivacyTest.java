package cn.czzu.mica;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Random;
import java.util.Set;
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
    @Test public void domainNormalizationMatchesOriginalBoundariesAndGeneratedCorpus() {
        assertEquals("", AdBlock.domain(null));
        List<String> boundaries = List.of("", ".", "a", "a.", "A.Example.", "A.Example..", "a..example", "-a.example", "a-.example",
            "a.123", "a.1b", "a.b1", "a.b-1", "a.b--c", "a".repeat(63) + ".example", "a".repeat(64) + ".example",
            "a".repeat(63) + "." + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(61),
            "a".repeat(63) + "." + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(61) + ".");
        for (String host : boundaries) assertEquals(host, originalDomain(host), AdBlock.domain(host));
        for (int c = 0; c < 512; c++) for (String host : List.of((char)c + "a.example", "a" + (char)c + ".example", "a.example" + (char)c))
            assertEquals("character " + c, originalDomain(host), AdBlock.domain(host));
        Random random = new Random(20270101L);
        String alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.-:/ _\u00e9\u4e2d";
        for (int i = 0; i < 10000; i++) {
            StringBuilder host = new StringBuilder();
            for (int n = random.nextInt(270); n > 0; n--) host.append(alphabet.charAt(random.nextInt(alphabet.length())));
            String value = i % 2 == 0 ? "Host" + i + ".SuB-" + (i % 73) + ".Example" + (i % 3 == 0 ? "." : "") : host.toString();
            assertEquals(value, originalDomain(value), AdBlock.domain(value));
        }
    }
    @Test public void everyBuiltInRuleKeepsNormalizationDeduplicationAndBlocking() throws Exception {
        AdBlock filter = rules(); Set<String> expected = new LinkedHashSet<>();
        try (InputStreamReader reader = new InputStreamReader(getClass().getResourceAsStream("/ad-domains.json"), StandardCharsets.UTF_8)) {
            for (com.google.gson.JsonElement value : JsonParser.parseReader(reader).getAsJsonArray()) {
                String domain = originalDomain(value.getAsString()); expected.add(domain);
                assertEquals(domain, AdBlock.domain(value.getAsString()));
                assertFalse(domain.isEmpty()); assertTrue(domain, filter.blocks("", domain, false, ""));
            }
        }
        assertEquals(expected.size(), filter.snapshot().get("builtIn"));
        java.lang.reflect.Field field = AdBlock.class.getDeclaredField("builtIn"); field.setAccessible(true);
        assertEquals(expected, new LinkedHashSet<>((Collection<?>)field.get(filter)));
    }
    @Test public void ruleUpdatesShareImmutableBuiltinsButKeepCustomPoliciesIndependent() throws Exception {
        AdBlock first = rules(), second = first.updated(policy());
        java.lang.reflect.Field field = AdBlock.class.getDeclaredField("builtIn"); field.setAccessible(true);
        Object index = field.get(first); assertSame(index, field.get(second));
        assertThrows(UnsupportedOperationException.class, () -> ((Collection<?>)index).clear());
        JsonObject next = policy(); next.getAsJsonArray("custom").add("new.example");
        AdBlock third = second.updated(next); next.getAsJsonArray("custom").add("late.example");
        assertTrue(third.blocks("other.example", "new.example", false, ""));
        assertFalse(second.blocks("other.example", "new.example", false, ""));
        assertFalse(first.blocks("other.example", "ads.example", false, ""));
        assertFalse(third.blocks("other.example", "late.example", false, ""));
        assertTrue(second.blocks("other.example", "ads.example", false, ""));
        assertFalse(second.blocks("news.example", "doubleclick.net", false, ""));
        assertTrue(first.blocks("news.example", "doubleclick.net", false, ""));
        assertThrows(UnsupportedOperationException.class, () -> ((List<?>)second.snapshot().get("custom")).clear());
    }
    @Test public void normalizedBuiltinDuplicatesAndInvalidTypesKeepOriginalRules() {
        AdBlock filter = AdBlock.defaults(new java.io.StringReader("[\"ADS.Example.\",\"ads.example\",\"Other.Example\"]"));
        assertEquals(2, filter.snapshot().get("builtIn"));
        assertTrue(filter.blocks("site.example", "child.ads.example", false, ""));
        assertFalse(filter.blocks("site.example", "notads.example", false, ""));
        for (String invalid : List.of("null", "true", "12", "{}", "[null]", "[12]", "[false]", "[{}]", "[[]]", "[\"a.example\",\"\"]"))
            assertThrows(invalid, RuntimeException.class, () -> AdBlock.defaults(new java.io.StringReader(invalid)));
        JsonObject invalid = policy(); invalid.getAsJsonArray("allow").add("*.example");
        assertThrows(IllegalArgumentException.class, () -> filter.updated(invalid));
        assertTrue(filter.blocks("site.example", "ads.example", false, ""));
    }
    private static String originalDomain(String value) {
        if (value == null) return "";
        int length = value.length();
        if (length == 0 || length > 254) return "";
        StringBuilder host = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            char c = value.charAt(i);
            if (c >= 'A' && c <= 'Z') c = (char)(c + 32);
            else if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '-')) return "";
            host.append(c);
        }
        if (host.charAt(length - 1) == '.') host.setLength(length - 1);
        int hostLength = host.length();
        if (hostLength == 0 || hostLength > 253) return "";
        int labels = 0, start = 0; boolean alpha = false, lastAlpha = false;
        for (int i = 0; i <= hostLength; i++) {
            if (i == hostLength || host.charAt(i) == '.') {
                int labelLength = i - start;
                if (labelLength < 1 || labelLength > 63) return "";
                if (host.charAt(start) == '-' || host.charAt(i - 1) == '-') return "";
                labels++; if (i == hostLength) lastAlpha = alpha;
                alpha = false; start = i + 1;
            } else { char c = host.charAt(i); if (c >= 'a' && c <= 'z') alpha = true; }
        }
        return labels >= 2 && lastAlpha ? host.toString() : "";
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
