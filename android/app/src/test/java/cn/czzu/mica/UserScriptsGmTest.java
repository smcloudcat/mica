package cn.czzu.mica;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class UserScriptsGmTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static String runtime() {
        try (InputStream input = UserScriptsGmTest.class.getClassLoader().getResourceAsStream("userscript-runtime.js")) {
            assertNotNull("userscript-runtime.js test resource missing", input);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception error) { throw new AssertionError(error); }
    }
    private static String source(String metadata, String body) {
        return "// ==UserScript==\n// @name Test\n// @match https://example.com/*\n" + metadata + "// ==/UserScript==\n" + body;
    }
    private UserScripts store() { return new UserScripts(temporary.getRoot(), runtime()); }
    private File valuesFile() { return new File(temporary.getRoot(), "userscript-values.json"); }
    private String storedValues() throws Exception { return new String(Files.readAllBytes(valuesFile().toPath()), StandardCharsets.UTF_8); }

    @Test public void valuesPersistThroughPollAndRemoveClearsThem() throws Exception {
        UserScripts scripts = store();
        String id = (String) scripts.install(UserScripts.parse(source(
            "// @grant GM_getValue\n// @grant GM_setValue\n// @grant GM_registerMenuCommand\n", "window.ran=1;"))).get("id");
        scripts.setEnabled(id, true);
        Map<String,String> nonces = new LinkedHashMap<>();
        String program = scripts.injection("https://example.com/page", nonces);
        assertFalse(program.isEmpty());
        String nonce = nonces.get(id);
        assertTrue(UserScripts.validNonce(nonce));
        assertTrue(program.contains(nonce));
        assertTrue(program.contains("GM_registerMenuCommand"));
        String poll = UserScripts.pollProgram(nonces.values());
        assertTrue(poll.contains(nonce));
        assertTrue(UserScripts.invokeProgram(nonce, "c1").contains("f('invoke',\"c1\")"));
        assertThrows(IllegalArgumentException.class, () -> UserScripts.invokeProgram("bad", "c1"));
        assertThrows(IllegalArgumentException.class, () -> UserScripts.invokeProgram(nonce, "bad"));
        assertEquals("", UserScripts.pollProgram(List.of()));
        assertEquals("", UserScripts.pollProgram(List.of("bad")));

        String big = "x".repeat(200000);
        String tooBig = "y".repeat(300000);
        String payload = "{\"v\":[[\"keyAlpha\",{\"n\":1}],[\"keyBig\",\"" + big + "\"],[\"keyTooBig\",\"" + tooBig + "\"]],"
            + "\"d\":[\"missing\"],\"c\":[[\"c1\",\" 运行 \"]]}";
        UserScripts.PollResult result = scripts.applyPoll(id, payload);
        assertTrue(result.changed);
        assertTrue(result.commandsPresent);
        assertEquals(1, result.commands.size());
        assertEquals("c1", result.commands.get(0).get("id"));
        assertEquals("运行", result.commands.get(0).get("caption"));
        assertTrue(valuesFile().isFile());
        String saved = storedValues();
        assertTrue(saved.contains("keyAlpha"));
        assertTrue(saved.contains("keyBig"));
        assertFalse(saved.contains("keyTooBig"));
        String injected = scripts.injection("https://example.com/page", nonces);
        assertTrue(injected.contains("keyAlpha"));
        assertTrue(injected.contains("keyBig"));

        UserScripts.PollResult same = scripts.applyPoll(id, "{\"v\":[[\"keyAlpha\",{\"n\":1}]]}");
        assertFalse(same.changed);
        assertFalse(same.commandsPresent);

        for (String bad : new String[]{"", "[]", "{}", "{\"x\":1}", "{\"v\":\"a\"}", "{\"v\":[[\"\",1]]}",
            "{\"c\":[[\"x1\",\"a\"]]}", "{\"c\":[[\"c1\",\"\"]]}", "{\"c\":[[\"c1\",\"a\"],[\"c1\",\"b\"]]}"}) {
            UserScripts.PollResult ignored = scripts.applyPoll(id, bad);
            assertFalse(bad, ignored.changed || ignored.commandsPresent);
        }
        UserScripts.PollResult deleted = scripts.applyPoll(id, "{\"d\":[\"keyAlpha\"],\"c\":[]}");
        assertTrue(deleted.changed);
        assertTrue(deleted.commandsPresent);
        assertTrue(deleted.commands.isEmpty());
        assertFalse(scripts.injection("https://example.com/page", nonces).contains("keyAlpha"));
        assertTrue(store().injection("https://example.com/page", new LinkedHashMap<>()).contains("keyBig"));

        scripts.remove(id);
        assertFalse(storedValues().contains("keyBig"));
        assertTrue(store().snapshot().isEmpty());
    }

    @Test public void malformedValuesFileFailsClosedAndPreservesBytes() throws Exception {
        String id = "ba68e6b1-aa68-48c0-965c-8ab151b34d9c";
        for (String bad : new String[]{"not json", "{}", "[{\"id\":\"" + id + "\",\"values\":[[\"a\",1],[\"a\",2]]}]",
            "[{\"id\":\"bad\",\"values\":[]}]", "[{\"id\":\"" + id + "\",\"values\":[[\"\",1]]}]"}) {
            Files.write(valuesFile().toPath(), bad.getBytes(StandardCharsets.UTF_8));
            UserScripts scripts = store();
            assertTrue(bad, scripts.valuesFailed());
            scripts.install(UserScripts.parse(source("// @grant GM_setValue\n", "")));
            assertEquals(bad, storedValues());
        }
        try (java.io.RandomAccessFile large = new java.io.RandomAccessFile(valuesFile(), "rw")) {
            large.setLength(UserScripts.VALUES_LIMIT + 1L);
        }
        UserScripts scripts = store();
        assertTrue(scripts.valuesFailed());
        assertEquals(UserScripts.VALUES_LIMIT + 1L, valuesFile().length());
    }

    @Test public void startScriptsDeriveBoundedOriginRulesAndSkipOtherStages() throws Exception {
        UserScripts scripts = store();
        String startId = (String) scripts.install(UserScripts.parse(source(
            "// @match *://*.Example.com/path*\n// @run-at document-start\n// @grant GM_addStyle\n", "window.early=1;"))).get("id");
        String allId = (String) scripts.install(UserScripts.parse(source(
            "// @match *://*/*\n// @run-at document-start\n", "window.all=1;"))).get("id");
        String endId = (String) scripts.install(UserScripts.parse(source("// @run-at document-end\n", "window.late=1;"))).get("id");
        scripts.setEnabled(startId, true); scripts.setEnabled(allId, true); scripts.setEnabled(endId, true);
        assertEquals(Set.of("http://example.com", "http://*.example.com", "https://example.com", "https://*.example.com"),
            UserScripts.originRules(List.of("*://*.Example.com/path*")));
        assertEquals(Set.of("https://example.com"), UserScripts.originRules(List.of("https://example.com/*")));
        assertEquals(Set.of("http://example.com"), UserScripts.originRules(List.of("http://example.com/*")));
        assertEquals(Set.of("*"), UserScripts.originRules(List.of("*://*/*")));
        assertEquals(Set.of("*"), UserScripts.originRules(List.of("https://example.com/*", "*://*/*")));
        Map<String,String> nonces = new LinkedHashMap<>();
        List<UserScripts.StartScript> start = scripts.startScripts(nonces);
        assertEquals(2, start.size());
        UserScripts.StartScript first = start.stream().filter(item -> item.scriptId.equals(startId)).findFirst().orElseThrow();
        assertTrue(first.origins.contains("https://example.com"));
        assertTrue(first.origins.contains("https://*.example.com"));
        assertTrue(first.program.contains("\"stage\":\"start\""));
        assertTrue(first.program.contains("\"patterns\":"));
        assertTrue(first.program.contains("*://*.Example.com/path*"));
        assertTrue(first.program.contains(nonces.get(startId)));
        assertTrue(first.program.contains("GM_addStyle"));
        UserScripts.StartScript all = start.stream().filter(item -> item.scriptId.equals(allId)).findFirst().orElseThrow();
        assertEquals(Set.of("*"), all.origins);
        assertFalse(start.stream().anyMatch(item -> item.scriptId.equals(endId)));
        scripts.setEnabled(startId, false);
        Map<String,String> second = new LinkedHashMap<>();
        assertEquals(1, scripts.startScripts(second).size());
        assertFalse(scripts.startScripts(second).get(0).program.contains("window.early"));
    }

    @Test public void pollEnforcesKeyCountAndInvalidPayloadsDoNotOverwriteValues() throws Exception {
        UserScripts scripts = store();
        String id = (String) scripts.install(UserScripts.parse(source("// @grant GM_setValue\n", ""))).get("id");
        scripts.setEnabled(id, true);
        StringBuilder payload = new StringBuilder("{\"v\":[");
        for (int i = 0; i < 256; i++) {
            if (i > 0) payload.append(',');
            payload.append("[\"k").append(i).append("\",").append(i).append("]");
        }
        payload.append("]}");
        assertTrue(scripts.applyPoll(id, payload.toString()).changed);
        String overflow = "{\"v\":[[\"overflow\",1],[\"k0\",2]]}";
        assertTrue(scripts.applyPoll(id, overflow).changed);
        String injected = scripts.injection("https://example.com/", new LinkedHashMap<>());
        assertFalse(injected.contains("\"overflow\""));
        assertTrue(injected.contains("[\"k0\",2]"));
        String before = storedValues();
        assertFalse(scripts.applyPoll(id, "{\"v\":\"broken\"}").changed);
        assertEquals(before, storedValues());
    }
}
