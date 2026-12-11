package com.mica.browser.plugin;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import static org.junit.Assert.*;

public class PluginStorageKeyTest {
    @Test public void legacyCollisionIsSeparated() {
        assertEquals("plg_" + "a" + "_" + "b_c", "plg_" + "a_b" + "_" + "c");
        assertNotEquals(PluginStorageKey.encode("a", "b_c"),
                PluginStorageKey.encode("a_b", "c"));
    }

    @Test public void emptyUnicodeAndDelimitersRemainDistinct() {
        String[] fields = {"", "a", "_", ":", "a_b", "b_c", "plg:v2:",
                "中文", "\u00e9", "e\u0301", "\ud83d\ude00", "\ud800", "\ud801", "?", "\u0000"};
        Set<String> encoded = new HashSet<>();
        for (String pid : fields) {
            for (String key : fields) {
                String result = PluginStorageKey.encode(pid, key);
                assertTrue("Duplicate pair: " + pid + "/" + key, encoded.add(result));
                assertTrue(result.matches("plg:v2:[0-9a-f]*:[0-9a-f]*"));
                assertEquals(result, PluginStorageKey.encode(pid, key));
                assertFalse(result.startsWith("plg_"));
            }
        }
        assertEquals(fields.length * fields.length, encoded.size());
    }

    @Test public void writesAndOverwritesCannotCrossPluginBoundary() {
        Map<String, String> values = new HashMap<>();
        values.put(PluginStorageKey.encode("a", "b_c"), "first");
        values.put(PluginStorageKey.encode("a_b", "c"), "second");
        values.put(PluginStorageKey.encode("a", "b_c"), "updated");
        assertEquals("updated", values.get(PluginStorageKey.encode("a", "b_c")));
        assertEquals("second", values.get(PluginStorageKey.encode("a_b", "c")));
        assertNull(values.get(PluginStorageKey.encode("a_b", "b_c")));
        assertNull(values.get(PluginStorageKey.encode("a", "c")));
    }

    @Test public void ambiguousLegacyValuesAreNeitherReadNorOverwritten() {
        Map<String, String> values = new HashMap<>();
        values.put("plg_a_b_c", "legacy-owner-unknown");
        assertEquals("", values.getOrDefault(PluginStorageKey.encode("a", "b_c"), ""));
        assertEquals("", values.getOrDefault(PluginStorageKey.encode("a_b", "c"), ""));
        values.put(PluginStorageKey.encode("a", "b_c"), "new-first");
        assertEquals("", values.getOrDefault(PluginStorageKey.encode("a_b", "c"), ""));
        assertEquals("legacy-owner-unknown", values.get("plg_a_b_c"));
    }

    @Test public void nullInputsAreRejectedRatherThanAliased() {
        assertThrows(NullPointerException.class, () -> PluginStorageKey.encode(null, "key"));
        assertThrows(NullPointerException.class, () -> PluginStorageKey.encode("id", null));
    }

    @Test public void bridgeTokensUseCryptographicallySecureRandomness() throws Exception {
        Path base = Path.of("src/main/java/com/mica/browser/plugin");
        if (!Files.exists(base)) base = Path.of("app/src/main/java/com/mica/browser/plugin");
        String bridge = new String(Files.readAllBytes(base.resolve("PluginBridge.java")), StandardCharsets.UTF_8);
        String source = new String(Files.readAllBytes(base.resolve("PluginDocumentTokens.java")), StandardCharsets.UTF_8);
        assertTrue(bridge.contains("private final PluginDocumentTokens tokens = new PluginDocumentTokens()"));
        assertTrue(bridge.contains("return tokens.issue(pluginId"));
        assertTrue(source.contains("private final SecureRandom random = new SecureRandom()"));
        assertTrue(source.contains("byte[] bytes = new byte[32]"));
        assertTrue(source.contains("random.nextBytes(bytes)"));
        assertFalse(source.contains("new java.util.Random("));
        assertFalse(source.contains("new Random("));
        assertFalse(source.contains("Math.random("));
        assertFalse(source.contains("random.setSeed("));
        assertFalse(bridge.contains("new Random("));
        assertFalse(bridge.contains("Math.random("));
    }

    @Test public void bridgeUsesVersionedKeyForBothReadAndWriteWithoutFallback() throws Exception {
        Path base = Path.of("src/main/java/com/mica/browser/plugin");
        if (!Files.exists(base)) base = Path.of("app/src/main/java/com/mica/browser/plugin");
        String source = new String(Files.readAllBytes(base.resolve("PluginBridge.java")), StandardCharsets.UTF_8);
        assertTrue(source.contains("Prefs.setStr(activity, PluginStorageKey.encode(pid, key), value == null ? \"\" : value)"));
        assertTrue(source.contains("? Prefs.getStr(activity, PluginStorageKey.encode(pid, key), \"\") : \"\""));
        assertFalse(source.contains("KEY_PREFIX"));
        assertFalse(source.contains("\"plg_\""));
        assertTrue(source.contains("if (key == null) return;"));
        assertTrue(source.contains("if (key == null) return \"\";"));
        assertTrue(source.contains("tokens.use(token, null, pid ->"));
        assertTrue(source.contains("tokens.use(token, \"\", pid -> requireStore(pid, \"load\")"));
        assertTrue(source.contains("if (requireStore(pid, \"store\"))"));
        String tokens = new String(Files.readAllBytes(base.resolve("PluginDocumentTokens.java")), StandardCharsets.UTF_8);
        assertTrue(tokens.contains("String pluginId = token == null ? null : tokens.get(token)"));
        assertTrue(tokens.contains("return pluginId == null ? denied : operation.run(pluginId)"));
    }
}
